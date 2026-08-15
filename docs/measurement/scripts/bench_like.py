"""
좋아요 API 응답 시간 측정.

식당 id 를 겹치지 않게 배분해 (같은 식당을 두 번 좋아요하면 409 가 난다)
동시 요청을 날리고 응답 시간 분포를 낸다.

--probe-path 를 주면, 부하가 도는 동안 별도로 가벼운 조회 API 를 찔러
'알림 경로 지연이 서비스 전체로 번지는지'를 함께 관찰한다.
"""
import argparse
import asyncio
import statistics
import time


async def one_like(host, port, token, restaurant_id, results, errors):
    try:
        reader, writer = await asyncio.open_connection(host, port)
        req = (
            f"PATCH /api/v2/restaurants/{restaurant_id}/like HTTP/1.1\r\n"
            f"Host: {host}\r\nPickeat-Participant-Token: Bearer {token}\r\n"
            f"Content-Length: 0\r\nConnection: close\r\n\r\n"
        )
        t0 = time.perf_counter()
        writer.write(req.encode())
        await writer.drain()
        status_line = await reader.readline()
        elapsed = (time.perf_counter() - t0) * 1000
        while True:
            line = await reader.readline()
            if not line or line == b"\r\n":
                break
        writer.close()

        code = status_line.split()[1].decode() if len(status_line.split()) > 1 else "???"
        if code.startswith("2"):
            results.append(elapsed)
        else:
            errors.append(code)
    except Exception as e:
        errors.append(type(e).__name__)


async def probe(host, port, path, stop_evt, probe_results):
    while not stop_evt.is_set():
        try:
            reader, writer = await asyncio.open_connection(host, port)
            t0 = time.perf_counter()
            writer.write(
                f"GET {path} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n".encode())
            await writer.drain()
            await reader.readline()
            probe_results.append((time.perf_counter() - t0) * 1000)
            writer.close()
        except Exception:
            pass
        await asyncio.sleep(0.2)


def report(label, ms, errors, probe_ms, wall):
    print(f"\n=== {label} ===")
    print(f"  성공 {len(ms)}건 / 실패 {len(errors)}건 / 총 소요 {wall:.2f}s")
    if ms:
        s = sorted(ms)
        print(f"  좋아요 p50 : {statistics.median(s):9.1f} ms")
        print(f"  좋아요 p95 : {s[min(int(len(s) * 0.95), len(s) - 1)]:9.1f} ms")
        print(f"  좋아요 p99 : {s[min(int(len(s) * 0.99), len(s) - 1)]:9.1f} ms")
        print(f"  좋아요 max : {s[-1]:9.1f} ms")
        print(f"  처리량     : {len(ms) / wall:9.1f} req/s")
    if errors:
        uniq = {}
        for e in errors:
            uniq[e] = uniq.get(e, 0) + 1
        print(f"  실패 내역  : {uniq}")
    if probe_ms:
        ps = sorted(probe_ms)
        print(f"  [동시 조회 API] {len(ps)}회  p50={statistics.median(ps):.1f}ms  max={ps[-1]:.1f}ms")


async def main():
    p = argparse.ArgumentParser()
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, required=True)
    p.add_argument("--token", required=True)
    p.add_argument("--start-id", type=int, required=True)
    p.add_argument("--count", type=int, default=20)
    p.add_argument("--concurrency", type=int, default=20)
    p.add_argument("--probe-path", default=None)
    p.add_argument("--label", default="")
    a = p.parse_args()

    results, errors, probe_results = [], [], []
    stop_evt = asyncio.Event()
    probe_task = None
    if a.probe_path:
        probe_task = asyncio.create_task(
            probe(a.host, a.port, a.probe_path, stop_evt, probe_results))
        await asyncio.sleep(0.5)
        probe_results.clear()

    sem = asyncio.Semaphore(a.concurrency)

    async def guarded(rid):
        async with sem:
            await one_like(a.host, a.port, a.token, rid, results, errors)

    t0 = time.perf_counter()
    await asyncio.gather(*(guarded(a.start_id + i) for i in range(a.count)))
    wall = time.perf_counter() - t0

    stop_evt.set()
    if probe_task:
        await asyncio.sleep(0.3)
        probe_task.cancel()

    report(a.label, results, errors, probe_results, wall)


asyncio.run(main())
