"""
SSE 팬아웃 지연 측정.

N개의 SSE 연결을 붙인 뒤 갱신 신호를 한 번 발생시키고,
각 클라이언트가 PICKEAT_UPDATED 를 받은 시각을 기록한다.

핵심 지표는 '스프레드'(마지막 수신 - 첫 수신)다.
트리거 방식(HTTP/Redis)이 서로 달라도 스프레드는 영향을 받지 않으므로,
순차 전송과 병렬 전송을 공정하게 비교할 수 있다.
"""
import argparse
import asyncio
import statistics
import time

CONNECTED = b"event:CONNECTED"
UPDATED = b"event:PICKEAT_UPDATED"


async def sse_client(host, port, room, connected_evt, results, idx):
    reader, writer = await asyncio.open_connection(host, port)
    writer.write(
        f"GET /sse/pickeat/{room} HTTP/1.1\r\nHost: {host}\r\nAccept: text/event-stream\r\n\r\n".encode()
    )
    await writer.drain()

    try:
        while True:
            line = await reader.readline()
            if not line:
                break
            if line.startswith(CONNECTED):
                connected_evt[idx].set()
            elif line.startswith(UPDATED):
                results[idx] = time.perf_counter()
                break
    finally:
        writer.close()


async def trigger_http(host, port, room, api_key):
    reader, writer = await asyncio.open_connection(host, port)
    writer.write(
        f"POST /internal/sse/pickeat/{room} HTTP/1.1\r\nHost: {host}\r\n"
        f"X-INTERNAL-API-KEY: {api_key}\r\nContent-Length: 0\r\n\r\n".encode()
    )
    await writer.drain()
    await reader.readline()
    writer.close()


async def trigger_redis(host, port, channel, room):
    reader, writer = await asyncio.open_connection(host, port)
    writer.write(f"PUBLISH {channel} {room}\r\n".encode())
    await writer.drain()
    await reader.readline()
    writer.close()


async def main():
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, required=True)
    p.add_argument("--clients", type=int, default=500)
    p.add_argument("--room", default="LOADROOM")
    p.add_argument("--trigger", choices=["http", "redis"], required=True)
    p.add_argument("--redis-port", type=int, default=6380)
    p.add_argument("--channel", default="pickeat:updated")
    p.add_argument("--api-key", default="pickeatishappy")
    p.add_argument("--label", default="")
    args = p.parse_args()

    n = args.clients
    results = [None] * n
    connected_evt = [asyncio.Event() for _ in range(n)]

    tasks = [
        asyncio.create_task(sse_client(args.host, args.port, args.room, connected_evt, results, i))
        for i in range(n)
    ]
    await asyncio.wait_for(asyncio.gather(*(e.wait() for e in connected_evt)), timeout=60)
    await asyncio.sleep(1.0)  # 연결 안정화

    t0 = time.perf_counter()
    if args.trigger == "http":
        await trigger_http(args.host, args.port, args.room, args.api_key)
    else:
        await trigger_redis(args.host, args.redis_port, args.channel, args.room)

    try:
        await asyncio.wait_for(asyncio.gather(*tasks), timeout=60)
    except asyncio.TimeoutError:
        pass

    got = sorted(r - t0 for r in results if r is not None)
    ms = [x * 1000 for x in got]
    print(f"[{args.label}] 클라이언트={n} 수신={len(ms)}")
    if not ms:
        print("  수신 없음")
        return
    print(f"  최초 수신 : {ms[0]:8.2f} ms")
    print(f"  p50       : {statistics.median(ms):8.2f} ms")
    print(f"  p99       : {ms[min(int(len(ms) * 0.99), len(ms) - 1)]:8.2f} ms")
    print(f"  최종 수신 : {ms[-1]:8.2f} ms   <- 팬아웃 완료 시점")
    print(f"  스프레드  : {ms[-1] - ms[0]:8.2f} ms   <- 핵심 지표")


asyncio.run(main())
