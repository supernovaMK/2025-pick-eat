"""
느린 소비자가 섞였을 때의 팬아웃 지연 측정.

구조:
  1. '먹통 클라이언트'를 먼저 연결한다. 수신 버퍼를 작게 잡고 절대 읽지 않는다.
     -> 서버의 emitter.send() 가 이 클라이언트에서 블록된다.
  2. 정상 클라이언트 N개를 뒤에 연결한다.
  3. 먹통 클라이언트의 수신 버퍼를 채우기 위해 갱신 신호를 여러 번 보낸다.
  4. 마지막으로 한 번 더 보내고, 정상 클라이언트들이 받기까지 걸린 시간을 측정한다.

순차 전송이면 먼저 등록된 먹통 클라이언트에서 막혀 뒤의 정상 클라이언트가 대기한다.
병렬 전송이면 먹통 클라이언트의 스레드만 막히고 정상 클라이언트는 즉시 받는다.
"""
import argparse
import asyncio
import socket
import statistics
import time

CONNECTED = b"event:CONNECTED"
UPDATED = b"event:PICKEAT_UPDATED"


async def stalled_client(host, port, room, rcvbuf):
    """연결만 하고 절대 읽지 않는 클라이언트."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, rcvbuf)
    sock.setblocking(False)
    await asyncio.get_running_loop().sock_connect(sock, (host, port))
    req = f"GET /sse/pickeat/{room} HTTP/1.1\r\nHost: {host}\r\nAccept: text/event-stream\r\n\r\n"
    await asyncio.get_running_loop().sock_sendall(sock, req.encode())
    return sock  # 읽지 않고 붙잡아 둔다


async def healthy_client(host, port, room, connected_evt, results, idx, target_count):
    reader, writer = await asyncio.open_connection(host, port)
    writer.write(
        f"GET /sse/pickeat/{room} HTTP/1.1\r\nHost: {host}\r\nAccept: text/event-stream\r\n\r\n".encode()
    )
    await writer.drain()
    seen = 0
    try:
        while True:
            line = await reader.readline()
            if not line:
                break
            if line.startswith(CONNECTED):
                connected_evt[idx].set()
            elif line.startswith(UPDATED):
                seen += 1
                if seen == target_count:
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
    p.add_argument("--clients", type=int, default=50)
    p.add_argument("--stalled", type=int, default=1)
    p.add_argument("--rcvbuf", type=int, default=2048)
    p.add_argument("--fill", type=int, default=3000, help="먹통 클라이언트 버퍼를 채울 사전 발행 횟수")
    p.add_argument("--room", default="SLOWROOM")
    p.add_argument("--trigger", choices=["http", "redis"], required=True)
    p.add_argument("--redis-port", type=int, default=6380)
    p.add_argument("--channel", default="pickeat:updated")
    p.add_argument("--api-key", default="pickeatishappy")
    p.add_argument("--label", default="")
    args = p.parse_args()

    async def fire():
        if args.trigger == "http":
            await trigger_http(args.host, args.port, args.room, args.api_key)
        else:
            await trigger_redis(args.host, args.redis_port, args.channel, args.room)

    # 1. 먹통 클라이언트를 먼저 붙인다 (전송 루프에서 앞순번을 차지하도록)
    stalled_socks = [await stalled_client(args.host, args.port, args.room, args.rcvbuf)
                     for _ in range(args.stalled)]
    await asyncio.sleep(1.0)

    # 2. 정상 클라이언트
    n = args.clients
    results = [None] * n
    connected_evt = [asyncio.Event() for _ in range(n)]
    target = args.fill + 1
    tasks = [
        asyncio.create_task(
            healthy_client(args.host, args.port, args.room, connected_evt, results, i, target))
        for i in range(n)
    ]
    await asyncio.wait_for(asyncio.gather(*(e.wait() for e in connected_evt)), timeout=60)
    await asyncio.sleep(1.0)

    # 3. 먹통 클라이언트 버퍼 채우기
    for _ in range(args.fill):
        await fire()

    await asyncio.sleep(2.0)

    # 4. 마지막 한 방 측정
    t0 = time.perf_counter()
    await fire()
    try:
        await asyncio.wait_for(asyncio.gather(*tasks), timeout=30)
    except asyncio.TimeoutError:
        pass

    got = sorted(r - t0 for r in results if r is not None)
    ms = [x * 1000 for x in got]
    print(f"[{args.label}] 정상={n} 먹통={args.stalled} 사전발행={args.fill} 수신={len(ms)}/{n}")
    if not ms:
        print("  최종 신호를 아무도 못 받음 (전송이 먹통 클라이언트에서 막힘)")
    else:
        print(f"  최초 수신 : {ms[0]:8.2f} ms")
        print(f"  p50       : {statistics.median(ms):8.2f} ms")
        print(f"  최종 수신 : {ms[-1]:8.2f} ms")
    for s in stalled_socks:
        s.close()


asyncio.run(main())
