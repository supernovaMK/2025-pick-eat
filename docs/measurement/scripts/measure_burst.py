"""
갱신 신호가 몰릴 때(버스트) 클라이언트가 실제로 받는 이벤트 수를 센다.

N명이 한 방을 구독한 상태에서 갱신 신호를 M번 몰아치고,
관찰 시간 동안 각 클라이언트가 받은 PICKEAT_UPDATED 수를 집계한다.

클라이언트가 받은 이벤트 1건 = 재조회 요청 1건이므로,
'클라이언트당 수신 이벤트 수'가 곧 백엔드 조회 부하의 배수다.
"""
import argparse
import asyncio
import time

CONNECTED = b"event:CONNECTED"
UPDATED = b"event:PICKEAT_UPDATED"


async def client(host, port, room, connected_evt, counts, idx, stop_evt):
    reader, writer = await asyncio.open_connection(host, port)
    writer.write(
        f"GET /sse/pickeat/{room} HTTP/1.1\r\nHost: {host}\r\nAccept: text/event-stream\r\n\r\n".encode()
    )
    await writer.drain()
    try:
        while not stop_evt.is_set():
            try:
                line = await asyncio.wait_for(reader.readline(), timeout=0.5)
            except asyncio.TimeoutError:
                continue  # 조용한 구간일 뿐이므로 계속 기다린다
            if not line:
                break
            if line.startswith(CONNECTED):
                connected_evt[idx].set()
            elif line.startswith(UPDATED):
                counts[idx] += 1
    except asyncio.CancelledError:
        pass
    except Exception:
        pass
    finally:
        writer.close()


async def burst_publish(host, port, channel, room, times_, interval=0.0):
    reader, writer = await asyncio.open_connection(host, port)
    one = f"PUBLISH {channel} {room}\r\n".encode()
    if interval > 0:
        for _ in range(times_):
            writer.write(one)
            await writer.drain()
            await asyncio.sleep(interval)
    else:
        writer.write(one * times_)
        await writer.drain()
    # 응답 라인을 모두 소비
    for _ in range(times_):
        try:
            await asyncio.wait_for(reader.readline(), timeout=5)
        except asyncio.TimeoutError:
            break
    writer.close()


async def main():
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, required=True)
    p.add_argument("--clients", type=int, default=10)
    p.add_argument("--burst", type=int, default=100)
    p.add_argument("--observe", type=float, default=3.0)
    p.add_argument("--interval", type=float, default=0.0)
    p.add_argument("--room", default="BURSTROOM")
    p.add_argument("--redis-port", type=int, default=6380)
    p.add_argument("--channel", default="pickeat:updated")
    p.add_argument("--label", default="")
    a = p.parse_args()

    n = a.clients
    counts = [0] * n
    connected_evt = [asyncio.Event() for _ in range(n)]
    stop_evt = asyncio.Event()

    tasks = [
        asyncio.create_task(client(a.host, a.port, a.room, connected_evt, counts, i, stop_evt))
        for i in range(n)
    ]
    await asyncio.wait_for(asyncio.gather(*(e.wait() for e in connected_evt)), timeout=60)
    await asyncio.sleep(0.5)

    t0 = time.perf_counter()
    await burst_publish(a.host, a.redis_port, a.channel, a.room, a.burst, a.interval)
    publish_done = time.perf_counter() - t0

    await asyncio.sleep(a.observe)
    stop_evt.set()
    for t in tasks:
        t.cancel()
    await asyncio.gather(*tasks, return_exceptions=True)

    total = sum(counts)
    per_client = total / n if n else 0
    print(f"\n=== {a.label} ===")
    print(f"  구독자 {n}명 / 발행 {a.burst}회 (발행 소요 {publish_done * 1000:.0f}ms) / 관찰 {a.observe}s")
    print(f"  클라이언트당 수신 이벤트 : {per_client:8.2f} 건   (발행 대비 {per_client / a.burst * 100:.1f}%)")
    print(f"  전체 수신 이벤트 합계    : {total:8d} 건")
    print(f"  => 유발되는 재조회 요청  : {total:8d} 건")


asyncio.run(main())
