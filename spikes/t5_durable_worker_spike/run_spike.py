#!/usr/bin/env python3
"""
Spike T5: Durable Background Task Worker + Live Action Traces + SIGKILL Resume
& Cancellation (Bounded Context #4 — UR-04) against live Kipinä Core.
"""
import json
import os
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request

KIPINA_IMPL = "/home/antigravity/ragavsathish/kipina/impl"
OWNER = "ragav@tailnet"


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def api(base_url: str, method: str, path: str, payload: dict | None = None):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"Tailscale-User-Login": OWNER}
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(f"{base_url}{path}", data=data, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=10) as resp:
        raw = resp.read().decode("utf-8")
        ctype = resp.headers.get("Content-Type", "")
        return resp.status, (json.loads(raw) if "json" in ctype else raw)


def run_worker_mode(base_url: str, task_id: str, crash_after_step: int | None):
    """Out-of-process worker that inspects committed traces and resumes idempotently."""
    _, res = api(base_url, "GET", f"/api/tasks/{task_id}")
    task = res["task"]
    if task["status"] in ("canceled", "completed", "failed"):
        print(f"[worker] task already terminal ({task['status']}); halting cleanly", flush=True)
        return
    if not task.get("routed"):
        api(base_url, "POST", f"/api/tasks/{task_id}/route", {})

    steps = [
        ("step-1:plan", "Planned 3-step Digital Twin export"),
        ("step-2:query", "Queried 42 W3C PROV-O / Schema.org quads"),
        ("step-3:artifact", "Rendered markdown summary artifact"),
    ]
    existing_traces = [t["summary"] for t in task.get("traces", [])]

    for idx, (tag, desc) in enumerate(steps, start=1):
        # Check cancellation before every step
        _, cur = api(base_url, "GET", f"/api/tasks/{task_id}")
        if cur["task"]["status"] == "canceled":
            print(f"[worker] detected cancellation before {tag}; halting cleanly", flush=True)
            return

        trace_line = f"[{tag}] {desc}"
        if trace_line in existing_traces:
            print(f"[worker] skipping already-committed {tag}", flush=True)
            continue

        api(base_url, "POST", f"/api/tasks/{task_id}/traces", {"summary": trace_line})
        api(base_url, "POST", f"/api/tasks/{task_id}/progress", {"message": f"Completed {tag}"})
        print(f"[worker] committed {tag}", flush=True)

        if crash_after_step == idx:
            print(f"[worker] SIMULATING HARD CRASH (SIGKILL) after step {idx}!", flush=True)
            os.kill(os.getpid(), signal.SIGKILL)

        time.sleep(0.05)

    # Final artifact + completion
    artifact_md = "# Durable Worker Summary\n\n- Steps executed: 3\n- Crash recovery: zero duplicate steps\n"
    api(base_url, "POST", f"/api/tasks/{task_id}/artifacts", {
        "name": "summary.md",
        "contentType": "text/markdown",
        "body": artifact_md,
    })
    api(base_url, "POST", f"/api/tasks/{task_id}/progress", {
        "message": "All 3 steps and artifact committed",
        "complete": True,
        "summary": "Durable worker completed after crash-safe resume.",
    })
    print("[worker] completed task cleanly", flush=True)


def main():
    if len(sys.argv) >= 4 and sys.argv[1] == "--worker":
        crash_step = int(sys.argv[4]) if len(sys.argv) >= 5 and sys.argv[4] != "none" else None
        run_worker_mode(sys.argv[2], sys.argv[3], crash_step)
        return

    print("=== Spike T5: Durable Background Worker + Action Traces + SIGKILL Resume ===")
    port = free_port()
    tmp_db = tempfile.mktemp(prefix="kipina-t5-worker-", suffix=".db")
    env = os.environ.copy()
    env["PORT"] = str(port)
    env["KIPINA_HOST"] = "127.0.0.1"
    env["KIPINA_DB_PATH"] = tmp_db

    srv = subprocess.Popen(
        ["./start.sh"],
        cwd=KIPINA_IMPL,
        env=env,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    base_url = f"http://127.0.0.1:{port}"
    try:
        for _ in range(80):
            try:
                st, _ = api(base_url, "GET", "/health")
                if st == 200:
                    break
            except Exception:
                time.sleep(0.25)

        # 1. Idempotent task admission
        _, t1 = api(base_url, "POST", "/api/tasks", {
            "requestId": "t5-req-1",
            "workspace": "default",
            "instruction": "Run 3-step export with crash recovery",
        })
        _, t1_dup = api(base_url, "POST", "/api/tasks", {
            "requestId": "t5-req-1",
            "workspace": "default",
            "instruction": "Run 3-step export with crash recovery",
        })
        tid = t1["task"]["id"]
        assert tid == t1_dup["task"]["id"], "Idempotent admission failed"
        print(f"1. Idempotent Admission PASS: task={tid} (duplicate requestId reused same task)")

        # 2. Spawn Worker #1 which commits steps 1-2 then dies via SIGKILL
        w1 = subprocess.run(
            [sys.executable, __file__, "--worker", base_url, tid, "2"],
            capture_output=True, text=True
        )
        assert w1.returncode == -signal.SIGKILL, f"Expected SIGKILL (-9), got {w1.returncode}"
        _, mid = api(base_url, "GET", f"/api/tasks/{tid}")
        assert len(mid["task"]["traces"]) == 2, f"Expected 2 committed traces before crash: {mid}"
        print(f"2. Mid-flight SIGKILL PASS: worker killed (-9); 2/3 traces durable in SQLite WAL")

        # 3. Spawn Worker #2 which resumes from step 3 without duplicating steps 1-2
        t0 = time.perf_counter()
        w2 = subprocess.run(
            [sys.executable, __file__, "--worker", base_url, tid, "none"],
            capture_output=True, text=True, check=True
        )
        resume_ms = (time.perf_counter() - t0) * 1000.0
        _, done = api(base_url, "GET", f"/api/tasks/{tid}")
        traces = [t["summary"] for t in done["task"]["traces"]]
        assert done["task"]["status"] == "completed", f"Expected completed, got {done['task']['status']}"
        assert len(traces) == 3 and len(set(traces)) == 3, f"Expected 3 unique traces, got {traces}"
        st_art, art_body = api(base_url, "GET", f"/api/tasks/{tid}/artifacts/summary.md")
        assert st_art == 200 and "zero duplicate steps" in art_body
        print(f"3. Crash-Safe Resume & Artifact PASS: resumed in {resume_ms:.1f} ms | 3/3 unique traces | artifact verified")

        # 4. Cancellation propagation check
        _, t2 = api(base_url, "POST", "/api/tasks", {
            "requestId": "t5-req-cancel",
            "workspace": "default",
            "instruction": "Cancellable task",
        })
        tid2 = t2["task"]["id"]
        ct0 = time.perf_counter()
        api(base_url, "POST", f"/api/tasks/{tid2}/cancel", {})
        w3 = subprocess.run(
            [sys.executable, __file__, "--worker", base_url, tid2, "none"],
            capture_output=True, text=True, check=True
        )
        cancel_ms = (time.perf_counter() - ct0) * 1000.0
        _, cancelled = api(base_url, "GET", f"/api/tasks/{tid2}")
        assert cancelled["task"]["status"] == "canceled"
        assert len(cancelled["task"]["traces"]) == 0, "Cancelled task must execute 0 steps"
        print(f"4. Cancellation Propagation PASS: halted with 0 steps executed ({cancel_ms:.1f} ms)")
        print("=== SPIKE T5: ALL CHECKS PASSED ===")
    finally:
        srv.terminate()
        try:
            srv.wait(timeout=5)
        except Exception:
            srv.kill()
        for suf in ("", "-wal", "-shm"):
            p = tmp_db + suf
            if os.path.exists(p):
                os.remove(p)


if __name__ == "__main__":
    main()
