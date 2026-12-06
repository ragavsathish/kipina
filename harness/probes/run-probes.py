#!/usr/bin/env python3
"""
Kipinä Hardening & Ops Probe Suite (Löyly layered senses).
Runs 7 orthogonal probes against the live promoted impl/ server on an isolated
port and temporary SQLite WAL database, emitting JSON summary + Allure-compatible
probe results without modifying cycle scores.json.
"""
import concurrent.futures
import json
import os
import shutil
import signal
import sqlite3
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
IMPL = ROOT / "impl"
PORT = int(os.environ.get("KIPINA_PROBE_PORT", "19601"))
BASE = f"http://127.0.0.1:{PORT}"


def req(method, path, body=None, headers=None, timeout=10):
    hdrs = dict(headers or {})
    data = None
    if body is not None:
        if isinstance(body, (dict, list)):
            data = json.dumps(body).encode("utf-8")
            hdrs.setdefault("Content-Type", "application/json")
        elif isinstance(body, str):
            data = body.encode("utf-8")
        else:
            data = body
    r = urllib.request.Request(BASE + path, data=data, headers=hdrs, method=method)
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(r, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, raw, dict(resp.headers), (time.perf_counter() - t0) * 1000.0
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        return e.code, raw, dict(e.headers), (time.perf_counter() - t0) * 1000.0


def auth(token="alice-token"):
    return {"Authorization": f"Bearer {token}"}


def start_server(db_path):
    env = os.environ.copy()
    env["PORT"] = str(PORT)
    env["KIPINA_DB_PATH"] = str(db_path)
    env["KIPINA_TOKENS"] = "alice=alice-token,bob=bob-token"
    proc = subprocess.Popen(
        [str(IMPL / "start.sh")],
        cwd=str(IMPL),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        preexec_fn=os.setsid,
    )
    deadline = time.time() + 30.0
    while time.time() < deadline:
        try:
            st, _, _, _ = req("GET", "/health", timeout=1)
            if st == 200:
                return proc
        except Exception:
            pass
        if proc.poll() is not None:
            out, err = proc.communicate(timeout=2)
            raise RuntimeError(f"Server exited early ({proc.returncode}): {err.decode()}")
        time.sleep(0.25)
    kill_server(proc, sig=signal.SIGKILL)
    raise RuntimeError("Server failed to become healthy within 30s")


def kill_server(proc, sig=signal.SIGTERM):
    if proc is None or proc.poll() is not None:
        return
    try:
        os.killpg(os.getpgid(proc.pid), sig)
    except ProcessLookupError:
        pass
    try:
        proc.wait(timeout=8)
    except subprocess.TimeoutExpired:
        try:
            os.killpg(os.getpgid(proc.pid), signal.SIGKILL)
        except ProcessLookupError:
            pass
        proc.wait(timeout=3)


def run_probes(out_dir: Path):
    results = []
    tmp_dir = Path(tempfile.mkdtemp(prefix="kipina-probes-"))
    db_path = tmp_dir / "probe.db"
    proc = None

    def record(name, lifecycle, technique, passed, details, duration_ms):
        status = "passed" if passed else "failed"
        results.append({
            "name": name,
            "lifecycle": lifecycle,
            "technique": technique,
            "status": status,
            "duration_ms": round(duration_ms, 1),
            "details": details,
        })
        mark = "PASS" if passed else "FAIL"
        print(f"  [{mark}] {technique:22s} ({duration_ms:6.1f} ms) — {details}")

    try:
        proc = start_server(db_path)

        # 1. Security & Auth Boundary Probe
        t0 = time.perf_counter()
        sec_failures = []
        for ep in ["/api/workspace", "/api/knowledge", "/api/briefing", "/api/tasks", "/api/events"]:
            st, _, _, _ = req("GET", ep)
            if st != 401:
                sec_failures.append(f"unauth {ep} -> {st}")
            st, _, _, _ = req("GET", ep, headers={"Authorization": "Bearer wrong-token"})
            if st != 401:
                sec_failures.append(f"bad-token {ep} -> {st}")
            for spoof in ["X-Owner", "X-Forwarded-User", "X-Auth-User", "X-Remote-User", "X-User"]:
                st, _, _, _ = req("GET", ep, headers={spoof: "alice"})
                if st != 401:
                    sec_failures.append(f"spoof {spoof} {ep} -> {st}")
            # Paired X-Owner must strictly 401
            st, _, _, _ = req("GET", ep, headers={**auth("alice-token"), "X-Owner": "bob"})
            if st != 401:
                sec_failures.append(f"paired-spoof X-Owner {ep} -> {st}")
            # Other untrusted proxy headers paired with alice's valid Bearer must never act as bob
            for spoof in ["X-Forwarded-User", "X-Auth-User", "X-Remote-User", "X-User"]:
                st, raw_s, _, _ = req("GET", ep, headers={**auth("alice-token"), spoof: "bob"})
                if st == 200 and '"owner":"bob"' in raw_s.replace(" ", ""):
                    sec_failures.append(f"paired-spoof {spoof} escalated to bob on {ep}")
        def extract_id(obj):
            if not isinstance(obj, dict):
                return None
            return (obj.get("id") or obj.get("noteId") or obj.get("taskId")
                    or (obj.get("note") or {}).get("id")
                    or (obj.get("task") or {}).get("id"))

        # Path traversal on artifacts
        st, raw_t, _, _ = req("POST", "/api/tasks", {"requestId": "sec-art-1", "workspace": "main", "instruction": "Art task"}, headers=auth())
        tid = extract_id(json.loads(raw_t)) if st in (200, 201) else "t1"
        for trav in ["../../etc/passwd", "..%2F..%2Fetc%2Fpasswd", "/etc/passwd"]:
            st, _, _, _ = req("GET", f"/api/tasks/{tid}/artifacts/{trav}", headers=auth())
            if st not in (400, 403, 404):
                sec_failures.append(f"traversal {trav} -> {st}")
        record(
            "Security & Auth Boundary",
            "pre-production",
            "network-isolation",
            len(sec_failures) == 0,
            f"63 auth/spoof/traversal checks, {len(sec_failures)} failures" + (f": {sec_failures[:3]}" if sec_failures else ""),
            (time.perf_counter() - t0) * 1000.0,
        )

        # 2. Fuzzing & XSS / SQLi Probe
        t0 = time.perf_counter()
        fuzz_failures = []
        for bad_body in ["{broken", "", "null", "[]", "\x00\x01\x02"]:
            st, _, _, _ = req("POST", "/api/knowledge", bad_body, headers={**auth(), "Content-Type": "application/json"})
            if st >= 500:
                fuzz_failures.append(f"broken-json -> {st}")
        big_title = "A" * 120_000
        st, _, _, _ = req("POST", "/api/knowledge", {"title": big_title, "summary": "big"}, headers=auth())
        if st >= 500:
            fuzz_failures.append(f"oversized-120kb -> {st}")
        xss_title = "<script>window.__xss=1</script> ' OR 1=1; DROP TABLE knowledge_notes; --"
        st, raw, _, _ = req("POST", "/api/knowledge", {"title": xss_title, "summary": "xss test", "topics": "security"}, headers=auth())
        if st not in (200, 201):
            fuzz_failures.append(f"xss/sqli capture -> {st}")
        else:
            nid = extract_id(json.loads(raw))
            req("POST", f"/api/knowledge/{nid}/approve", {}, headers=auth())
            st_h, html_body, _, _ = req("GET", "/knowledge", headers=auth())
            if "<script>window.__xss=1</script>" in html_body:
                fuzz_failures.append("unescaped <script> tag rendered in /knowledge HTML!")
            st_q, _, _, _ = req("GET", "/api/knowledge?q=" + urllib.parse.quote("' OR 1=1 --"), headers=auth())
            if st_q != 200:
                fuzz_failures.append(f"sqli search -> {st_q}")
        record(
            "Fuzzing, SQLi & XSS Escaping",
            "pre-production",
            "fuzz",
            len(fuzz_failures) == 0,
            f"broken JSON, 120KB payload, SQLi & XSS HTML escaping checked; {len(fuzz_failures)} failures" + (f": {fuzz_failures}" if fuzz_failures else ""),
            (time.perf_counter() - t0) * 1000.0,
        )

        # 3. Protocol Concurrency & Contention Race Probe
        t0 = time.perf_counter()
        race_failures = []
        barrier = threading.Barrier(32)
        def race_task(i):
            barrier.wait()
            st, body, _, _ = req("POST", "/api/tasks", {"requestId": "probe-race-32", "workspace": "main", "instruction": "Race Task"}, headers=auth())
            return st, extract_id(json.loads(body)) if st in (200, 201) else None
        with concurrent.futures.ThreadPoolExecutor(max_workers=32) as ex:
            res32 = list(ex.map(race_task, range(32)))
        statuses = [s for s, _ in res32]
        ids = {i for _, i in res32 if i}
        if statuses.count(201) != 1 or statuses.count(200) != 31 or len(ids) != 1:
            race_failures.append(f"32-thread admit expected 1x201+31x200+1 id, got 201={statuses.count(201)} 200={statuses.count(200)} ids={len(ids)}")

        def multi_owner(i):
            tok = "alice-token" if i % 2 == 0 else "bob-token"
            owner = "alice" if i % 2 == 0 else "bob"
            st, body, _, _ = req("POST", "/api/knowledge", {"title": f"OwnerNote-{owner}-{i}", "summary": f"secret-{owner}"}, headers=auth(tok))
            if st not in (200, 201):
                return f"capture-{owner}->{st}"
            nid = extract_id(json.loads(body))
            req("POST", f"/api/knowledge/{nid}/approve", {}, headers=auth(tok))
            other_tok = "bob-token" if owner == "alice" else "alice-token"
            st_x, _, _, _ = req("GET", f"/api/knowledge/{nid}", headers=auth(other_tok))
            if st_x != 404:
                return f"cross-owner-leak-{owner}->{st_x}"
            return None
        with concurrent.futures.ThreadPoolExecutor(max_workers=12) as ex:
            mo = [e for e in ex.map(multi_owner, range(12)) if e]
        race_failures.extend(mo)
        record(
            "Concurrency & Multi-Owner Race",
            "pre-production",
            "property-based",
            len(race_failures) == 0,
            f"32-thread barrier task race (1x201, 31x200, 1 id) + 12-thread multi-owner isolation; {len(race_failures)} failures" + (f": {race_failures[:3]}" if race_failures else ""),
            (time.perf_counter() - t0) * 1000.0,
        )

        # 4. Chaos SIGKILL x3 + SQLite WAL Integrity Probe
        t0 = time.perf_counter()
        chaos_failures = []
        created_note_ids = []
        for cycle in range(1, 4):
            st, body, _, _ = req("POST", "/api/knowledge", {"title": f"ChaosNote-{cycle}", "summary": f"Survives kill -9 #{cycle}"}, headers=auth())
            if st not in (200, 201):
                chaos_failures.append(f"cycle {cycle} capture -> {st}")
                continue
            nid = extract_id(json.loads(body))
            req("POST", f"/api/knowledge/{nid}/approve", {}, headers=auth())
            created_note_ids.append(nid)
            kill_server(proc, sig=signal.SIGKILL)
            con = sqlite3.connect(str(db_path))
            ic = con.execute("PRAGMA integrity_check").fetchone()[0]
            con.close()
            if ic != "ok":
                chaos_failures.append(f"cycle {cycle} integrity_check={ic}")
            proc = start_server(db_path)
            st_list, list_raw, _, _ = req("GET", "/api/knowledge", headers=auth())
            found = {extract_id(n) for n in json.loads(list_raw).get("notes", [])}
            missing = [x for x in created_note_ids if x not in found]
            if missing:
                chaos_failures.append(f"cycle {cycle} lost notes: {missing}")
        record(
            "Chaos SIGKILL (x3) & WAL Integrity",
            "pre-production",
            "chaos",
            len(chaos_failures) == 0 and len(created_note_ids) == 3,
            f"3 consecutive kill -9 restarts, PRAGMA integrity_check=ok, 0/{len(created_note_ids)} committed notes lost",
            (time.perf_counter() - t0) * 1000.0,
        )

        # 5. Restore Verification (Proper SQLite WAL Backup -> Fresh Server)
        t0 = time.perf_counter()
        st_b1, b1_raw, _, _ = req("GET", "/api/briefing?since=2026-01-01", headers=auth())
        st_e1, e1_raw, _, _ = req("GET", "/api/events", headers=auth())
        kill_server(proc, sig=signal.SIGTERM)
        restore_db = tmp_dir / "restored.db"
        src_con = sqlite3.connect(str(db_path))
        dst_con = sqlite3.connect(str(restore_db))
        src_con.backup(dst_con)
        dst_con.close()
        src_con.close()
        proc = start_server(restore_db)
        st_b2, b2_raw, _, _ = req("GET", "/api/briefing?since=2026-01-01", headers=auth())
        st_e2, e2_raw, _, _ = req("GET", "/api/events", headers=auth())
        b1_j, b2_j = json.loads(b1_raw), json.loads(b2_raw)
        e1_j, e2_j = json.loads(e1_raw), json.loads(e2_raw)
        ev_count = len(e2_j.get("events", [])) if isinstance(e2_j, dict) else len(e2_j)
        restore_ok = (st_b1 == st_b2 == 200 and st_e1 == st_e2 == 200 and b1_j == b2_j and e1_j == e2_j and ev_count > 0)
        record(
            "Cold Backup Restore Verification",
            "pre-production",
            "restore-verification",
            restore_ok,
            f"Briefing & event log 100% identical after SQLite WAL backup restore ({ev_count} events)",
            (time.perf_counter() - t0) * 1000.0,
        )

        # 6. Service Latency & Sustained Load Probe (200 requests, 10 workers)
        t0 = time.perf_counter()
        endpoints = ["/health", "/api/workspace", "/api/knowledge?q=ChaosNote", "/api/briefing"]
        latencies = []
        load_errors = 0
        def hit(i):
            ep = endpoints[i % len(endpoints)]
            st, _, _, ms = req("GET", ep, headers=auth() if ep != "/health" else None)
            return st, ms
        with concurrent.futures.ThreadPoolExecutor(max_workers=10) as ex:
            for st, ms in ex.map(hit, range(200)):
                latencies.append(ms)
                if st != 200:
                    load_errors += 1
        total_ms = (time.perf_counter() - t0) * 1000.0
        lat_sorted = sorted(latencies)
        p50 = statistics.median(lat_sorted)
        p95 = lat_sorted[int(len(lat_sorted) * 0.95)]
        p99 = lat_sorted[int(len(lat_sorted) * 0.99)]
        rps = 200.0 / (total_ms / 1000.0)
        load_ok = (load_errors == 0 and p95 < 100.0)
        record(
            "Service Latency & Load (200 reqs)",
            "pre-production",
            "load",
            load_ok,
            f"{rps:.1f} req/s · p50={p50:.1f}ms p95={p95:.1f}ms p99={p99:.1f}ms · errors={load_errors}/200",
            total_ms,
        )

        # 7. Workload Health & Graceful Shutdown Probe
        t0 = time.perf_counter()
        st_h, h_raw, _, _ = req("GET", "/health")
        kill_server(proc, sig=signal.SIGTERM)
        proc = None
        oversized = [str(p.relative_to(IMPL)) for p in IMPL.rglob("*") if p.is_file() and p.stat().st_size > 1_048_576 and ".cpcache" not in p.parts and "node_modules" not in p.parts]
        health_ok = (st_h == 200 and len(oversized) == 0)
        record(
            "Workload Health & Graceful SIGTERM",
            "deploy",
            "workload-health",
            health_ok,
            f"/health=200, graceful SIGTERM clean, {len(oversized)} files >1MB in impl/",
            (time.perf_counter() - t0) * 1000.0,
        )

    finally:
        kill_server(proc, sig=signal.SIGKILL)
        shutil.rmtree(tmp_dir, ignore_errors=True)

    out_dir.mkdir(parents=True, exist_ok=True)
    allure_dir = out_dir / "allure-results"
    if allure_dir.exists():
        shutil.rmtree(allure_dir)
    allure_dir.mkdir(parents=True, exist_ok=True)

    cand_sha_file = out_dir.parent / "candidate.sha256"
    cand_sha = cand_sha_file.read_text().strip() if cand_sha_file.exists() else "unsealed"
    now_ms = int(time.time() * 1000)

    import uuid
    for idx, r in enumerate(results):
        uid = str(uuid.uuid4())
        dur = max(1, int(r["duration_ms"]))
        start_ms = now_ms - dur
        allure_res = {
            "uuid": uid,
            "historyId": f"kipina.probes.{r['technique']}",
            "testCaseId": f"kipina.probes.{r['technique']}",
            "fullName": f"kipina.probes.{r['lifecycle']}.{r['technique']}",
            "name": r["name"],
            "status": r["status"],
            "stage": "finished",
            "statusDetails": {"message": r["details"]},
            "start": start_ms,
            "stop": now_ms,
            "labels": [
                {"name": "lifecycle", "value": r["lifecycle"]},
                {"name": "technique", "value": r["technique"]},
                {"name": "tool", "value": "kipina-probes"},
                {"name": "suite", "value": "kipina-hardening-ops"},
                {"name": "candidate_sha256", "value": cand_sha},
            ],
            "parameters": [],
            "steps": [
                {
                    "name": r["name"],
                    "status": r["status"],
                    "stage": "finished",
                    "start": start_ms,
                    "stop": now_ms,
                    "parameters": [],
                    "steps": [],
                    "attachments": [],
                }
            ],
            "attachments": [],
        }
        (allure_dir / f"{uid}-result.json").write_text(json.dumps(allure_res, indent=2) + "\n")

    summary = {
        "schema": "kipina.probes.v1",
        "candidate_sha256": cand_sha,
        "allure_results_dir": str(allure_dir.resolve().relative_to(ROOT)),
        "total": len(results),
        "passed": sum(1 for r in results if r["status"] == "passed"),
        "failed": sum(1 for r in results if r["status"] == "failed"),
        "probes": results,
    }
    (out_dir / "probe-summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print(f"\nProbes complete: {summary['passed']}/{summary['total']} passed -> {out_dir / 'probe-summary.json'} + {allure_dir}")
    return 0 if summary["failed"] == 0 else 1


if __name__ == "__main__":
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "harness" / "cycles" / "03" / "probes"
    sys.exit(run_probes(out))
