#!/usr/bin/env python3
"""Question: what does one INSERT leave when it fails or the server is killed (SIGKILL) during it?

Steps: (A) one block that fails; (B) several blocks, a failure in a later one; (C) SIGKILL during the write of one
large block; (D) SIGKILL right after the acknowledgement; (E) a materialized view that fails; (F) SIGKILL between the
commit of the source part and the commit of the view's target part.
Run from the repository root: python3 docs/drafts/20261130-1730-clickhouse-storage-design/01_insert_atomicity.py
"""
import threading, time
import chlab

SYNC = dict(async_insert=0)
r = chlab.Report("01 insert atomicity")
with chlab.server("atomicity", memory="16g") as s:
    r.note("server", s.version())
    r.note("default of async_insert / wait_for_async_insert", s.rows("SELECT name,value FROM system.settings WHERE name IN ('async_insert','wait_for_async_insert') ORDER BY name"))
    s.q("CREATE TABLE t(k UInt64, v String) ENGINE=MergeTree ORDER BY k")

    # A. One block: the exception is raised while the block is formed, nothing is written.
    try:
        s.q("INSERT INTO t SELECT number, toString(throwIf(number=99999)) FROM numbers(100000)", **SYNC)
    except chlab.HttpError as e:
        r.note("A: failure", f"HTTP {e.status} code {e.headers.get('X-ClickHouse-Exception-Code')}")
    r.check("A: rows after a failed single-block INSERT", 0, int(s.one("SELECT count() FROM t")))

    # B. Several blocks (forced by small block sizes): the blocks before the failing one stay.
    try:
        s.q("INSERT INTO t SELECT number, toString(throwIf(number=50500)) FROM numbers(100000)",
            max_block_size=1000, min_insert_block_size_rows=1000, min_insert_block_size_bytes=0, max_insert_threads=1, **SYNC)
    except chlab.HttpError as e:
        pass
    left = int(s.one("SELECT count() FROM t"))
    r.check("B: a failed multi-block INSERT leaves the earlier blocks (not atomic)", True, 0 < left < 100000)
    r.note("B: rows left, parts", (left, int(s.one("SELECT count() FROM system.parts WHERE table='t' AND active"))))
    s.q("TRUNCATE TABLE t")

    # B2. Rows of two partitions in one block: two parts. (Only the count of parts is shown; a failure between the
    #     two commits cannot be injected from outside.)
    s.q("CREATE TABLE p(k UInt64, v String) ENGINE=MergeTree PARTITION BY k%2 ORDER BY k")
    s.q("INSERT INTO p VALUES (1,'a'),(2,'b')", **SYNC)
    r.check("B2: one block over two partitions makes two parts", 2, int(s.one("SELECT count() FROM system.parts WHERE table='p' AND active")))

    # C. SIGKILL while one large block is being written: after the restart the table has none of its rows.
    s.q("CREATE TABLE big(k UInt64, v String) ENGINE=MergeTree ORDER BY k")
    N = 30_000_000
    def big():
        try:
            s.q(f"INSERT INTO big SELECT number, toString(cityHash64(number)) FROM numbers({N})",
                min_insert_block_size_rows=N * 2, min_insert_block_size_bytes=0, max_block_size=N * 2, max_insert_threads=1,
                max_memory_usage=0, timeout=300, **SYNC)
        except Exception as e:  # noqa: BLE001 - the connection dies with the server
            pass
    def temporary():
        return s.exec("du -sm /var/lib/clickhouse/store/*/*/tmp_insert_* 2>/dev/null | tr '\\n' ' '")
    th = threading.Thread(target=big); th.start()
    tmp = ""
    for _ in range(600):   # wait until the temporary part directory holds data, then kill
        time.sleep(0.02)
        tmp = temporary()
        if tmp and int(tmp.split()[0]) >= 20:
            break
    r.check("C: the server is killed while the temporary part directory is being written (at least 20 MiB in it)", True, bool(tmp) and int(tmp.split()[0]) >= 20)
    r.note("C: temporary part directory when the server is killed (MiB, path)", tmp)
    s.kill9(); th.join(); s.restart_after_kill()
    r.check("C: rows after SIGKILL during the write of a single-block INSERT", 0, int(s.one("SELECT count() FROM big")))
    r.check("C: parts of the table after the restart", [], s.rows("SELECT name, active FROM system.parts WHERE table='big'"))
    r.check("C: temporary part directories after the restart", "", temporary())

    # D. SIGKILL immediately after the acknowledgement: the block is there (a process crash keeps the page cache).
    s.q("INSERT INTO t SELECT number, 'x' FROM numbers(1000)", **SYNC)
    s.kill9(); s.restart_after_kill()
    r.check("D: rows after SIGKILL right after an acknowledged INSERT", 1000, int(s.one("SELECT count() FROM t")))
    r.note("D: fsync_after_insert, fsync_part_directory (defaults)", s.rows("SELECT name,value FROM system.merge_tree_settings WHERE name IN ('fsync_after_insert','fsync_part_directory')"))

    # E. A materialized view that throws: the statement fails, the source keeps the rows, the target has none.
    s.multi("""CREATE TABLE src(k UInt64, v String) ENGINE=MergeTree ORDER BY k;
               CREATE TABLE dst_ok(k UInt64, v String) ENGINE=MergeTree ORDER BY k;
               CREATE TABLE dst_bad(k UInt64, v String) ENGINE=MergeTree ORDER BY k;
               CREATE MATERIALIZED VIEW mv_ok TO dst_ok AS SELECT k, v FROM src;
               CREATE MATERIALIZED VIEW mv_bad TO dst_bad AS SELECT k, toString(throwIf(k=7)) AS v FROM src""")
    try:
        s.q("INSERT INTO src VALUES (7,'seven')", **SYNC)
        failed = False
    except chlab.HttpError as e:
        failed = True
    counts = [int(s.one(f"SELECT count() FROM {t}")) for t in ("src", "dst_ok", "dst_bad")]
    r.check("E: the INSERT whose view throws is reported as failed", True, failed)
    r.check("E: rows in [source, target of the good view, target of the failing view]: the source part is committed", [1, 1, 0], counts)

    # F. SIGKILL while a (slow) view is being written: source committed, target missing after the restart.
    s.multi("""CREATE TABLE j(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq;
               CREATE TABLE j_state(seq UInt64, v String) ENGINE=MergeTree ORDER BY seq;
               CREATE MATERIALIZED VIEW j_mv TO j_state AS SELECT seq, v FROM j WHERE sleepEachRow(1)=0""")
    def slow():
        try:
            s.q("INSERT INTO j VALUES (1,'a'),(2,'b'),(3,'c')", timeout=60, **SYNC)
        except Exception:  # noqa: BLE001
            pass
    th = threading.Thread(target=slow); th.start(); time.sleep(1.2)
    before = [int(s.one(f"SELECT count() FROM {t}")) for t in ("j", "j_state")]
    s.kill9(); th.join(); s.restart_after_kill()
    after = [int(s.one(f"SELECT count() FROM {t}")) for t in ("j", "j_state")]
    r.check("F: rows in [source, view target] 1.2 s into the INSERT (another connection already reads the source rows)", [3, 0], before)
    r.check("F: rows in [source, view target] after SIGKILL and restart", [3, 0], after)
r.done()
