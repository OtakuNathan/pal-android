"""Only synthesizes the fixed fixture. No user text or microphone input."""
import asyncio
import sys
import time

import edge_tts

FIRST = "你好，这是一段语音播报测试。"
REST = "今天我们来比较两种语音合成方式，看看哪一种让人听起来更加自然。手机和电脑连接到同一个网络，配合起来工作。"


async def bench(reader, writer):
    replay = []
    for mode in ("full", "buffer", "fast", "split"):
        if await reader.readexactly(2 + len(mode)) != bytes([0, len(mode)]) + mode.encode():
            raise ValueError("unexpected mode")
        start = time.monotonic()

        async def synth(text, rate):
            pending = b""
            async for msg in edge_tts.Communicate(text, "zh-CN-YunxiNeural", rate=rate).stream():
                if msg["type"] != "audio":
                    continue
                pending += msg["data"]
                size = len(pending) // 144 * 144
                if size:
                    send(b"".join(bytes([1]) + pending[i:i+144] for i in range(0, size, 144)))
                    await writer.drain()
                    pending = pending[size:]
            if pending:
                raise ValueError("partial MP3 frame")

        def send(data):
            if mode == "full":
                replay.append((time.monotonic() - start, data))
            writer.write(data)

        if mode == "buffer":
            for delay, data in replay:
                await asyncio.sleep(max(0, delay + start - time.monotonic()))
                send(data)
        else:
            if mode == "split":
                await synth(FIRST, "+0%")
                await asyncio.sleep(max(0, start + 1.5 - time.monotonic()))
                await synth(REST, "+0%")
            else:
                await synth(FIRST + REST, "+20%" if mode == "fast" else "+0%")
            send(bytes([0]))
        await writer.drain()
        print(mode, round((time.monotonic() - start) * 1000), flush=True)


async def main(host, peer):
    done = asyncio.get_running_loop().create_future()

    async def handle(reader, writer):
        if writer.get_extra_info("peername")[0] != peer or not server.is_serving():
            writer.close()
            return
        server.close()
        try:
            await bench(reader, writer)
            done.set_result(None)
        except Exception as error:
            done.set_exception(error)
        finally:
            writer.close()

    async with await asyncio.start_server(handle, host, 0) as server:
        print(server.sockets[0].getsockname()[1], flush=True)
        await asyncio.wait_for(done, 120)


if __name__ == "__main__":
    asyncio.run(main(*sys.argv[1:]))
