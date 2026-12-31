"""MySQL access (the same module as approval-inbox's): a small connection pool and one transaction per unit of work.
The runtime owns two databases, scm_ai_agent_registry_db and scm_ai_orchestration_db: one Database object each.

Connections are encrypted without certificate checks (the Java services' sslMode=REQUIRED), run in UTC, and return rows
as dicts. Every statement is parameterized; SQL text never contains caller data.
"""
from __future__ import annotations

import contextlib
import queue
import ssl
import threading
from typing import Any, Iterator

import pymysql
from pymysql.cursors import DictCursor

from .config import Settings


def _ssl_context() -> ssl.SSLContext:
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


class Database:
    def __init__(self, settings: Settings, name: str, user: str, password: str, size: int = 12):
        self._s = settings
        self.name = name
        self._user = user
        self._password = password
        self._pool: queue.LifoQueue[pymysql.connections.Connection] = queue.LifoQueue(maxsize=size)
        self._slots = threading.Semaphore(size)

    def _connect(self, database: str | None) -> pymysql.connections.Connection:
        # READ COMMITTED: after waiting for a lock, look again and see what the other one did; MySQL's default would show the old picture
        return pymysql.connect(host=self._s.db_host, port=self._s.db_port, user=self._user, password=self._password,
                               database=database, charset="utf8mb4", cursorclass=DictCursor, autocommit=False,
                               ssl=_ssl_context(), init_command="SET time_zone = '+00:00', SESSION transaction_isolation = 'READ-COMMITTED'",
                               connect_timeout=10, read_timeout=60, write_timeout=60)

    def create_database_if_missing(self) -> None:
        """Local profile only (the Java services' createDatabaseIfNotExist)."""
        conn = self._connect(None)
        try:
            with conn.cursor() as cur:
                cur.execute(f"CREATE DATABASE IF NOT EXISTS `{self.name}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci")
            conn.commit()
        finally:
            conn.close()

    def raw_connection(self) -> pymysql.connections.Connection:
        """A connection outside the pool (the migration runner owns and closes it)."""
        return self._connect(self.name)

    @contextlib.contextmanager
    def tx(self) -> Iterator[DictCursor]:
        """One transaction: commit on success, roll back on any error."""
        self._slots.acquire()
        conn = None
        try:
            try:
                conn = self._pool.get_nowait()
                try:
                    conn.ping(False)
                except pymysql.err.Error:          # dropped by the server (wait_timeout): open a new one
                    with contextlib.suppress(Exception):
                        conn.close()
                    conn = self._connect(self.name)
            except queue.Empty:
                conn = self._connect(self.name)
            cur = conn.cursor()
            try:
                yield cur
                conn.commit()
            except BaseException:
                with contextlib.suppress(Exception):
                    conn.rollback()
                raise
            finally:
                cur.close()
            self._pool.put_nowait(conn)
            conn = None
        finally:
            if conn is not None:
                with contextlib.suppress(Exception):
                    conn.close()
            self._slots.release()

    def one(self, sql: str, args: Any = None) -> dict | None:
        with self.tx() as cur:
            cur.execute(sql, args)
            return cur.fetchone()

    def all(self, sql: str, args: Any = None) -> list[dict]:
        with self.tx() as cur:
            cur.execute(sql, args)
            return list(cur.fetchall())

    def ping(self) -> bool:
        try:
            return self.one("SELECT 1 AS ok") == {"ok": 1}
        except Exception:
            return False

    def close(self) -> None:
        while True:
            try:
                self._pool.get_nowait().close()
            except queue.Empty:
                return
            except Exception:
                continue


def conflict(e: Exception) -> tuple[str, str] | None:
    """(code, text) when another request of the same moment was faster: it took the same key, or both waited for each other. Nothing was saved."""
    number = e.args[0] if isinstance(e, pymysql.err.MySQLError) and e.args else None
    if number == 1062:
        return "DATA_INTEGRITY_VIOLATION", "Another request saved the same record at this moment. Look again, then try again if it is still needed."
    if number in (1205, 1213):
        return "CONCURRENT_MODIFICATION", "Another request changed the same data at this moment. Nothing was saved: try again."
    return None
