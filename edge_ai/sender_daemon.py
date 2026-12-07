import asyncio
import logging
import signal

import jetson_sender as s

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)-7s %(message)s",
    datefmt="%H:%M:%S",
)


async def main():
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(sig, stop.set)

    s.log.info("전송 데몬 시작 → %s (스풀 %d건)", s.INGEST_URL, s.spool_depth())
    await s.sender_loop(stop)
    s.log.info("전송 데몬 종료 (스풀 %d건 남음)", s.spool_depth())


if __name__ == "__main__":
    asyncio.run(main())
