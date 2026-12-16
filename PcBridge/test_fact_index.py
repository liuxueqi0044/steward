"""Offline cross-check of the Android raw SQLite DDL and search, with real FTS5."""
from pathlib import Path
from statistics import median
from time import perf_counter_ns
import re
import sqlite3

import pytest


SOURCE = (Path(__file__).resolve().parent.parent / "StewardApp"
          / "app" / "src" / "main" / "java" / "dev" / "steward")
STORAGE = (SOURCE / "StorageV2.kt").read_text(encoding="utf-8")
RECALL = (SOURCE / "FactMemory.kt").read_text(encoding="utf-8")
QUERY = re.search(r'val sql = """(.*?)"""', RECALL, re.S)[1]


@pytest.fixture(params=("fts5", "fts4"))
def database(request):
    mode = request.param
    db = sqlite3.connect(":memory:")
    assert mode in {item[0] for item in db.execute("PRAGMA module_list")}
    insert = re.search(r'val insert = """(.*?)"""', STORAGE, re.S)[1]
    delete = re.search(r'val delete = "([^"]+)"', STORAGE)[1]
    db.execute("BEGIN")
    for multi, single in re.findall(r'db.execSQL\((?:"""(.*?)"""|"([^"\n]+)")\)', STORAGE, re.S):
        sql = (multi or single).replace("$insert", insert).replace("$delete", delete)
        if "VIRTUAL TABLE" in sql and mode not in sql:
            continue
        db.execute(sql)
    db.commit()
    ddl = db.execute("SELECT sql FROM sqlite_master WHERE name='memory_facts_fts'").fetchone()[0]
    assert "USING " + mode in ddl
    yield db, mode
    db.close()


def remember(db, entity, text, *, scope="global", expiry=10):
    db.execute("""INSERT INTO memory_facts(scope, entity, factKey, content, updatedAt, expiresAt)
        VALUES (?, ?, '饮品', ?, 1, ?)
        ON CONFLICT(scope, entity, factKey) DO UPDATE SET
            content=excluded.content, expiresAt=excluded.expiresAt""", (scope, entity, text, expiry))


def query_args(terms, now):
    sql = QUERY.replace("$values", ",".join(["(?,9)"] * len(terms))).replace("$allowed", "?,?,?")
    return sql, [*terms, "global", "app:com.im", "chat:com.im|甲", now]


def test_chinese_upsert_scope_and_ttl(database):
    db, mode = database
    remember(db, "甲", "日常偏好冰咖啡和果汁", expiry=4)
    first, = db.execute(*query_args(["咖啡"], 2))
    remember(db, "甲", "只要无糖乌龙茶", expiry=7)
    assert db.execute("SELECT count(*) FROM memory_facts").fetchone() == (1,)
    assert db.execute(*query_args(["咖啡"], 2)).fetchall() == []
    remember(db, "乙", "也喜欢无糖乌龙茶", scope="chat:com.im|乙")
    remember(db, "丙", "最爱乌龙茶", scope="app:com.other")
    second, = db.execute(*query_args(["乌龙", "龙茶"], 6))
    assert first[0] == second[0]
    assert second[4] == "只要无糖乌龙茶"
    assert db.execute(*query_args(["乌龙"], 7)).fetchall() == []
    assert db.execute("DELETE FROM memory_facts WHERE expiresAt<=7").rowcount == 1
    assert db.execute("SELECT count(*) FROM memory_facts_fts WHERE rowid=?", (second[0],)).fetchone() == (0,)
    print(mode, "update / precise scope / TTL passed")


def test_relevance_and_latency(database):
    db, mode = database
    for i in range(2000):
        remember(db, f"同事{i}", "爱喝热咖啡" if i % 100 == 0 else "完全无关的内容")
    remember(db, "匹配最多", "无糖冰咖啡和乌龙茶")
    sql, args = query_args(["无糖", "冰咖", "咖啡", "乌龙", "龙茶", '"OR"', '"NEAR"', "茶*"], 1)
    plan = list(db.execute("EXPLAIN QUERY PLAN " + sql, args))
    assert any("VIRTUAL TABLE INDEX" in item[-1] for item in plan)
    assert any("INTEGER PRIMARY KEY" in item[-1] for item in plan)
    rows = db.execute(sql, args).fetchall()
    assert len(rows) == 5 and rows[0][2] == "匹配最多"
    durations = []
    for _ in range(100):
        start = perf_counter_ns()
        db.execute(sql, args).fetchall()
        durations.append((perf_counter_ns() - start) / 1e6)
    print(f"SQLite {sqlite3.sqlite_version} {mode} 2001 facts / 8 terms / 100 warm queries, "
          f"median {median(durations):.3f} ms, p95 {sorted(durations)[94]:.3f} ms")
