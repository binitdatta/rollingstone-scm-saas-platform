"""LangGraph checkpoints in MySQL (scm_ai_orchestration_db), so a run survives restarts.

A run that waits for a person's decision can wait for hours; the process may restart meanwhile. LangGraph saves the
graph's state after every step through a checkpointer; this one keeps it in three tables, the way LangGraph's own
in-memory saver keeps it in dictionaries:

  graph_checkpoint   one row per checkpoint: the checkpoint without its channel values, its metadata, its parent
  graph_blob         channel values, one row per channel and version (a checkpoint names the version of each channel)
  graph_write        writes of tasks not yet folded into a checkpoint (pending writes; also the interrupt of a wait)

thread_id is the run's UUID; config["configurable"]["tenant_id"] names the tenant of every row. Values are serialized
by LangGraph's serializer (type + bytes). After each saved checkpoint the optional on_put hook runs in the same
transaction (the runtime indexes it in run_checkpoint with the worker's fence token).
"""
from __future__ import annotations

import asyncio
import hashlib
import random
from collections.abc import AsyncIterator, Iterator, Sequence
from typing import Any, Callable

from langchain_core.runnables import RunnableConfig
from langgraph.checkpoint.base import (WRITES_IDX_MAP, BaseCheckpointSaver, ChannelVersions, Checkpoint, CheckpointMetadata,
                                       CheckpointTuple, get_checkpoint_id, get_checkpoint_metadata, writes_sort_key)

from .db import Database


def _cfg(config: RunnableConfig) -> tuple[str, str, str | None]:
    c = config["configurable"]
    return str(c["thread_id"]), c.get("checkpoint_ns", "") or "", get_checkpoint_id(config)


class MySqlSaver(BaseCheckpointSaver[str]):
    def __init__(self, db: Database, on_put: Callable[[Any, RunnableConfig, str, bytes], None] | None = None, serde=None):
        super().__init__(serde=serde)
        self.db = db
        self.on_put = on_put

    # ------------------------------------------------------------------------------------------- versions
    def get_next_version(self, current: str | None, channel: None) -> str:
        if current is None:
            current_v = 0
        elif isinstance(current, int):
            current_v = current
        else:
            current_v = int(current.split(".")[0])
        return f"{current_v + 1:032}.{random.random():016}"

    # ------------------------------------------------------------------------------------------- read
    def get_tuple(self, config: RunnableConfig) -> CheckpointTuple | None:
        thread_id, ns, checkpoint_id = _cfg(config)
        with self.db.tx() as cur:
            if checkpoint_id:
                cur.execute("SELECT * FROM graph_checkpoint WHERE thread_id=%s AND checkpoint_ns=%s AND checkpoint_id=%s",
                            (thread_id, ns, checkpoint_id))
            else:
                cur.execute("SELECT * FROM graph_checkpoint WHERE thread_id=%s AND checkpoint_ns=%s ORDER BY checkpoint_id DESC LIMIT 1",
                            (thread_id, ns))
            row = cur.fetchone()
            if row is None:
                return None
            return self._tuple(cur, row)

    def _tuple(self, cur, row: dict) -> CheckpointTuple:
        thread_id, ns, cid = row["thread_id"], row["checkpoint_ns"], row["checkpoint_id"]
        checkpoint = self.serde.loads_typed((row["checkpoint_type"], bytes(row["checkpoint_data"])))
        versions: dict = checkpoint.get("channel_versions") or {}
        values: dict[str, Any] = {}
        if versions:
            pairs = list(versions.items())
            cur.execute("SELECT channel, value_type, value_data FROM graph_blob WHERE thread_id=%s AND checkpoint_ns=%s AND "
                        "(channel, channel_version) IN (" + ",".join(["(%s,%s)"] * len(pairs)) + ")",
                        (thread_id, ns, *[x for k, v in pairs for x in (k, str(v))]))
            for b in cur.fetchall():
                if b["value_type"] != "empty":
                    values[b["channel"]] = self.serde.loads_typed((b["value_type"], bytes(b["value_data"])))
        cur.execute("SELECT task_id, channel, value_type, value_data, task_path, write_idx FROM graph_write "
                    "WHERE thread_id=%s AND checkpoint_ns=%s AND checkpoint_id=%s", (thread_id, ns, cid))
        writes = sorted(cur.fetchall(), key=lambda w: writes_sort_key(w["task_path"], w["task_id"], w["write_idx"]))
        parent = row["parent_checkpoint_id"]
        return CheckpointTuple(
            config={"configurable": {"thread_id": thread_id, "checkpoint_ns": ns, "checkpoint_id": cid}},
            checkpoint={**checkpoint, "channel_values": values},
            metadata=self.serde.loads_typed((row["metadata_type"], bytes(row["metadata_data"]))),
            parent_config={"configurable": {"thread_id": thread_id, "checkpoint_ns": ns, "checkpoint_id": parent}} if parent else None,
            pending_writes=[(w["task_id"], w["channel"], self.serde.loads_typed((w["value_type"], bytes(w["value_data"])))) for w in writes],
        )

    def list(self, config: RunnableConfig | None, *, filter: dict[str, Any] | None = None, before: RunnableConfig | None = None,
             limit: int | None = None) -> Iterator[CheckpointTuple]:
        where, args = [], []
        if config is not None:
            thread_id, ns, cid = _cfg(config)
            where += ["thread_id=%s"]
            args += [thread_id]
            if "checkpoint_ns" in config["configurable"]:
                where += ["checkpoint_ns=%s"]
                args += [ns]
            if cid:
                where += ["checkpoint_id=%s"]
                args += [cid]
        if before is not None and get_checkpoint_id(before):
            where += ["checkpoint_id<%s"]
            args += [get_checkpoint_id(before)]
        sql = "SELECT * FROM graph_checkpoint" + (" WHERE " + " AND ".join(where) if where else "") + " ORDER BY checkpoint_id DESC"
        with self.db.tx() as cur:
            cur.execute(sql, args)
            rows = list(cur.fetchall())
            out = []
            for row in rows:
                t = self._tuple(cur, row)
                if filter and not all(t.metadata.get(k) == v for k, v in filter.items()):
                    continue
                out.append(t)
                if limit is not None and len(out) >= limit:
                    break
        yield from out

    # ------------------------------------------------------------------------------------------- write
    def put(self, config: RunnableConfig, checkpoint: Checkpoint, metadata: CheckpointMetadata,
            new_versions: ChannelVersions) -> RunnableConfig:
        thread_id, ns, parent = _cfg(config)
        tenant = config["configurable"]["tenant_id"]
        c = checkpoint.copy()
        values: dict[str, Any] = c.pop("channel_values")  # type: ignore[misc]
        ctype, cdata = self.serde.dumps_typed(c)
        mtype, mdata = self.serde.dumps_typed(get_checkpoint_metadata(config, metadata))
        with self.db.tx() as cur:
            for k, v in new_versions.items():
                vtype, vdata = self.serde.dumps_typed(values[k]) if k in values else ("empty", b"")
                cur.execute("INSERT IGNORE INTO graph_blob (tenant_id, thread_id, checkpoint_ns, channel, channel_version, value_type, value_data) "
                            "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant, thread_id, ns, k, str(v), vtype, vdata))
            cur.execute("INSERT INTO graph_checkpoint (tenant_id, thread_id, checkpoint_ns, checkpoint_id, parent_checkpoint_id, checkpoint_type, "
                        "checkpoint_data, metadata_type, metadata_data) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s) ON DUPLICATE KEY UPDATE "
                        "checkpoint_type=VALUES(checkpoint_type), checkpoint_data=VALUES(checkpoint_data), metadata_type=VALUES(metadata_type), "
                        "metadata_data=VALUES(metadata_data)",
                        (tenant, thread_id, ns, checkpoint["id"], parent, ctype, cdata, mtype, mdata))
            if self.on_put is not None and not ns:
                self.on_put(cur, config, checkpoint["id"], hashlib.sha256(cdata).digest())
        return {"configurable": {"thread_id": thread_id, "checkpoint_ns": ns, "checkpoint_id": checkpoint["id"]}}

    def put_writes(self, config: RunnableConfig, writes: Sequence[tuple[str, Any]], task_id: str, task_path: str = "") -> None:
        thread_id, ns, cid = _cfg(config)
        tenant = config["configurable"]["tenant_id"]
        with self.db.tx() as cur:
            for idx, (channel, value) in enumerate(writes):
                widx = WRITES_IDX_MAP.get(channel, idx)
                vtype, vdata = self.serde.dumps_typed(value)
                args = (tenant, thread_id, ns, cid, task_id, widx, channel, vtype, vdata, task_path)
                if widx >= 0:        # a regular write is kept as first written (a replayed task writes the same)
                    cur.execute("INSERT IGNORE INTO graph_write (tenant_id, thread_id, checkpoint_ns, checkpoint_id, task_id, write_idx, channel, "
                                "value_type, value_data, task_path) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)", args)
                else:                # special channels (error, interrupt, resume) are replaced
                    cur.execute("INSERT INTO graph_write (tenant_id, thread_id, checkpoint_ns, checkpoint_id, task_id, write_idx, channel, "
                                "value_type, value_data, task_path) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) ON DUPLICATE KEY UPDATE "
                                "channel=VALUES(channel), value_type=VALUES(value_type), value_data=VALUES(value_data), task_path=VALUES(task_path)",
                                args)

    def delete_thread(self, thread_id: str) -> None:
        with self.db.tx() as cur:
            for t in ("graph_write", "graph_blob", "graph_checkpoint"):
                cur.execute(f"DELETE FROM {t} WHERE thread_id=%s", (thread_id,))

    # ------------------------------------------------------------------------------------------- async (same, in a thread)
    async def aget_tuple(self, config: RunnableConfig) -> CheckpointTuple | None:
        return await asyncio.to_thread(self.get_tuple, config)

    async def alist(self, config: RunnableConfig | None, *, filter: dict[str, Any] | None = None, before: RunnableConfig | None = None,
                    limit: int | None = None) -> AsyncIterator[CheckpointTuple]:
        for t in await asyncio.to_thread(lambda: list(self.list(config, filter=filter, before=before, limit=limit))):
            yield t

    async def aput(self, config: RunnableConfig, checkpoint: Checkpoint, metadata: CheckpointMetadata,
                   new_versions: ChannelVersions) -> RunnableConfig:
        return await asyncio.to_thread(self.put, config, checkpoint, metadata, new_versions)

    async def aput_writes(self, config: RunnableConfig, writes: Sequence[tuple[str, Any]], task_id: str, task_path: str = "") -> None:
        await asyncio.to_thread(self.put_writes, config, writes, task_id, task_path)

    async def adelete_thread(self, thread_id: str) -> None:
        await asyncio.to_thread(self.delete_thread, thread_id)
