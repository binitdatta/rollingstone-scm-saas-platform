"""Schema migrations with the Flyway conventions of the Java services, in Python (the same runner as approval-inbox's),
once per database: db/registry/ for scm_ai_agent_registry_db and db/orchestration/ for scm_ai_orchestration_db.

db/<db>/migration/V<n>__<description>.sql run once each, in version order; an applied file whose content changed stops the
start (like Flyway's validate). db/<db>/seed-dev/R__<description>.sql (local profile only) run again whenever their content
changes. History: table schema_migration_history. A MySQL named lock keeps two starting instances from racing.
"""
from __future__ import annotations

import hashlib
import logging
import re
import time
from dataclasses import dataclass
from pathlib import Path

from .db import Database

log = logging.getLogger(__name__)
DB_DIR = Path(__file__).resolve().parent / "db"
HISTORY = """CREATE TABLE IF NOT EXISTS schema_migration_history (
  installed_rank INT NOT NULL AUTO_INCREMENT,
  version VARCHAR(50) NULL,
  description VARCHAR(200) NOT NULL,
  type ENUM('VERSIONED','REPEATABLE') NOT NULL,
  script VARCHAR(500) NOT NULL,
  checksum CHAR(64) NOT NULL,
  installed_on DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  execution_time_ms INT NOT NULL,
  success BOOLEAN NOT NULL,
  PRIMARY KEY (installed_rank)
) ENGINE=InnoDB"""


@dataclass(frozen=True)
class Script:
    version: tuple[int, ...] | None
    version_text: str | None
    description: str
    path: Path

    @property
    def checksum(self) -> str:
        return hashlib.sha256(self.path.read_bytes()).hexdigest()


def split_statements(sql: str) -> list[str]:
    """Split a script on ';' outside quotes and comments. No DELIMITER support: none of the scripts need it."""
    out, buf, i, n = [], [], 0, len(sql)
    quote = None
    while i < n:
        c = sql[i]
        if quote:
            buf.append(c)
            if c == "\\" and quote != "`" and i + 1 < n:
                buf.append(sql[i + 1])
                i += 2
                continue
            if c == quote:
                quote = None
            i += 1
            continue
        if c == "-" and sql.startswith("--", i):
            j = sql.find("\n", i)
            i = n if j < 0 else j + 1
            buf.append("\n")
            continue
        if c == "/" and sql.startswith("/*", i):
            j = sql.find("*/", i + 2)
            i = n if j < 0 else j + 2
            continue
        if c in ("'", '"', "`"):
            quote = c
            buf.append(c)
        elif c == ";":
            stmt = "".join(buf).strip()
            if stmt:
                out.append(stmt)
            buf = []
        else:
            buf.append(c)
        i += 1
    tail = "".join(buf).strip()
    if tail:
        out.append(tail)
    return out


def discover(folder: Path, prefix: str) -> list[Script]:
    scripts = []
    for p in sorted(folder.glob(prefix + "*__*.sql")):
        m = re.fullmatch(r"(V|R)([0-9_.]*)__(.+)\.sql", p.name)
        if not m:
            continue
        kind, ver, desc = m.groups()
        version = tuple(int(x) for x in re.split(r"[._]", ver) if x) if kind == "V" else None
        scripts.append(Script(version, ver.replace("_", ".") if kind == "V" else None, desc.replace("_", " "), p))
    return sorted(scripts, key=lambda s: (s.version or (), s.path.name))


def migrate(db: Database, folder: str, include_dev_seed: bool) -> int:
    """Apply what is pending; returns the number of scripts run."""
    conn = db.raw_connection()
    applied = 0
    try:
        with conn.cursor() as cur:
            cur.execute("SELECT GET_LOCK(%s, 120) AS got", (db.name + ".migrate",))
            if cur.fetchone()["got"] != 1:
                raise RuntimeError(f"Another instance is migrating {db.name}")
            try:
                cur.execute(HISTORY)
                cur.execute("SELECT version, script, checksum, type, success FROM schema_migration_history ORDER BY installed_rank")
                history = list(cur.fetchall())
                failed = [h for h in history if not h["success"]]
                if failed:
                    raise RuntimeError(f"Migration {failed[0]['script']} failed earlier; repair the schema and its history row first")
                done = {h["version"]: h for h in history if h["type"] == "VERSIONED"}
                for s in discover(DB_DIR / folder / "migration", "V"):
                    h = done.get(s.version_text)
                    if h:
                        if h["checksum"] != s.checksum:
                            raise RuntimeError(f"Applied migration {s.path.name} was changed after it ran (checksum mismatch)")
                        continue
                    _run(cur, conn, s, "VERSIONED")
                    applied += 1
                if include_dev_seed:
                    latest = {}
                    for h in history:
                        if h["type"] == "REPEATABLE":
                            latest[h["script"]] = h["checksum"]
                    for s in discover(DB_DIR / folder / "seed-dev", "R"):
                        if latest.get(s.path.name) == s.checksum:
                            continue
                        _run(cur, conn, s, "REPEATABLE")
                        applied += 1
            finally:
                cur.execute("SELECT RELEASE_LOCK(%s)", (db.name + ".migrate",))
        conn.commit()
    finally:
        conn.close()
    return applied


def _run(cur, conn, s: Script, kind: str) -> None:
    started = time.monotonic()
    ok = False
    try:
        for stmt in split_statements(s.path.read_text(encoding="utf-8")):
            cur.execute(stmt)
        conn.commit()
        ok = True
        log.info("Migrated %s", s.path.name)
    finally:
        ms = int((time.monotonic() - started) * 1000)
        cur.execute("INSERT INTO schema_migration_history (version, description, type, script, checksum, execution_time_ms, success) "
                    "VALUES (%s, %s, %s, %s, %s, %s, %s)", (s.version_text, s.description, kind, s.path.name, s.checksum, ms, ok))
        conn.commit()
