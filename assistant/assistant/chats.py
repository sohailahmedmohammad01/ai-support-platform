"""Saves chats, and makes sure only one request at a time works on each of them."""
import asyncio
import hashlib
import os
from contextlib import asynccontextmanager

import psycopg
from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver
from psycopg.rows import dict_row
from psycopg_pool import AsyncConnectionPool

PATIENCE = 30  # Seconds to wait for another request on the same chat.


class Busy(Exception):
    """Another request still works on this chat."""


class Chats:
    """In PostgreSQL, so every copy of the assistant can continue every chat."""

    def __init__(self, pool: AsyncConnectionPool, locks: AsyncConnectionPool):
        self.saver = AsyncPostgresSaver(pool)
        self.locks = locks

    @asynccontextmanager
    async def only_one(self, key: str):
        # PostgreSQL frees the lock by itself if this copy crashes, because its connection ends.
        number = int.from_bytes(hashlib.sha256(key.encode()).digest()[:8], signed=True)
        async with self.locks.connection() as connection:
            async def ask(sql: str) -> bool:
                return (await (await connection.execute(sql, (number,))).fetchone())[0]

            for _ in range(int(PATIENCE * 4)):
                if await ask("SELECT pg_try_advisory_lock(%s)"):
                    break
                await asyncio.sleep(0.25)
            else:
                raise Busy
            try:
                yield
            finally:
                await ask("SELECT pg_advisory_unlock(%s)")


@asynccontextmanager
async def open_chats():
    url = os.environ["CHATS_DB"]
    async with await psycopg.AsyncConnection.connect(url, autocommit=True) as connection:
        # Two copies that start together must not create the same tables at the same time.
        await connection.execute("SELECT pg_advisory_lock(7301)")
        await connection.execute("CREATE SCHEMA IF NOT EXISTS assistant")
        options = {"autocommit": True, "options": "-c search_path=assistant"}
        async with (
            AsyncConnectionPool(url, max_size=20, open=False,
                                kwargs={**options, "prepare_threshold": 0, "row_factory": dict_row}) as pool,
            AsyncConnectionPool(url, max_size=20, open=False, kwargs=options) as locks,
        ):
            chats = Chats(pool, locks)
            await chats.saver.setup()
            await connection.execute("SELECT pg_advisory_unlock(7301)")
            yield chats
