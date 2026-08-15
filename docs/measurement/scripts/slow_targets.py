"""
알림 대상을 느리게 만드는 도구 두 개.

  mock-sse   : 구버전 백엔드가 호출하는 내부 HTTP API 를 흉내내되 지연 후 응답한다.
  redis-proxy: 신버전 백엔드가 붙는 Redis 앞에 놓여 응답을 지연시킨다.

두 버전 모두 '알림 대상이 D초 느리다'는 동일 조건으로 맞추기 위한 것이다.
"""
import argparse
import asyncio


async def mock_sse(port, delay):
    async def handle(reader, writer):
        try:
            while True:
                header = b""
                while b"\r\n\r\n" not in header:
                    chunk = await reader.read(4096)
                    if not chunk:
                        return
                    header += chunk
                await asyncio.sleep(delay)
                writer.write(b"HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: keep-alive\r\n\r\n")
                await writer.drain()
        except Exception:
            pass
        finally:
            writer.close()

    server = await asyncio.start_server(handle, "127.0.0.1", port)
    print(f"mock-sse 기동: port={port} delay={delay}s", flush=True)
    async with server:
        await server.serve_forever()


async def redis_proxy(port, upstream_port, delay):
    async def handle(client_reader, client_writer):
        try:
            up_reader, up_writer = await asyncio.open_connection("127.0.0.1", upstream_port)
        except Exception:
            client_writer.close()
            return

        async def pump(src, dst, delay_before):
            try:
                while True:
                    data = await src.read(4096)
                    if not data:
                        break
                    if delay_before:
                        await asyncio.sleep(delay_before)
                    dst.write(data)
                    await dst.drain()
            except Exception:
                pass
            finally:
                dst.close()

        await asyncio.gather(
            pump(client_reader, up_writer, delay),   # 요청 전달을 지연시킨다
            pump(up_reader, client_writer, 0),
        )

    server = await asyncio.start_server(handle, "127.0.0.1", port)
    print(f"redis-proxy 기동: port={port} -> {upstream_port} delay={delay}s", flush=True)
    async with server:
        await server.serve_forever()


p = argparse.ArgumentParser()
p.add_argument("mode", choices=["mock-sse", "redis-proxy"])
p.add_argument("--port", type=int, required=True)
p.add_argument("--upstream-port", type=int, default=6380)
p.add_argument("--delay", type=float, default=3.0)
a = p.parse_args()

if a.mode == "mock-sse":
    asyncio.run(mock_sse(a.port, a.delay))
else:
    asyncio.run(redis_proxy(a.port, a.upstream_port, a.delay))
