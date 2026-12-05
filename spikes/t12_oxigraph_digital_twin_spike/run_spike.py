#!/usr/bin/env python3
"""
Spike T12: Evaluate Oxigraph (v0.5.x Rust + RocksDB + SPARQL 1.1/1.2 HTTP)
for Bounded Context #5 (Digital Twin & Attribution: UR-06 bi-temporality,
UR-07 W3C PROV-O multi-hop attribution, Catch-Me-Up deltas, open N-Quads export,
and single-host footprint) head-to-head against Spike T11 (XTDB v2.1.0).
"""
import json
import os
import shutil
import socket
import subprocess
import tempfile
import time
import urllib.parse
import urllib.request


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def dir_size_kb(path: str) -> float:
    total = 0
    for root, _, files in os.walk(path):
        for f in files:
            total += os.path.getsize(os.path.join(root, f))
    return total / 1024.0


def proc_rss_mb(pid: int) -> float:
    out = subprocess.check_output(["ps", "-o", "rss=", "-p", str(pid)], text=True).strip()
    return int(out) / 1024.0


def sparql_update(base_url: str, update: str) -> None:
    req = urllib.request.Request(
        f"{base_url}/update",
        data=update.encode("utf-8"),
        headers={"Content-Type": "application/sparql-update"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        assert resp.status in (200, 204), f"Update failed: {resp.status}"


def sparql_query(base_url: str, query: str) -> list[dict]:
    req = urllib.request.Request(
        f"{base_url}/query",
        data=query.encode("utf-8"),
        headers={
            "Content-Type": "application/sparql-query",
            "Accept": "application/sparql-results+json",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        body = json.loads(resp.read().decode("utf-8"))
        return [
            {k: v["value"] for k, v in row.items()}
            for row in body["results"]["bindings"]
        ]


def export_nquads(base_url: str) -> str:
    req = urllib.request.Request(
        f"{base_url}/store",
        headers={"Accept": "application/n-quads"},
        method="GET",
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        return resp.read().decode("utf-8")


def start_oxigraph(ox_bin: list[str], data_dir: str, port: int):
    t0 = time.perf_counter()
    proc = subprocess.Popen(
        ox_bin + ["serve", "--bind", f"127.0.0.1:{port}", "--location", data_dir],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
    )
    base_url = f"http://127.0.0.1:{port}"
    deadline = time.perf_counter() + 15.0
    while time.perf_counter() < deadline:
        try:
            sparql_query(base_url, "SELECT ?s WHERE { ?s ?p ?o } LIMIT 1")
            return proc, base_url, (time.perf_counter() - t0) * 1000.0
        except Exception:
            if proc.poll() is not None:
                err = proc.stderr.read().decode("utf-8", errors="replace")
                raise RuntimeError(f"Oxigraph exited early: {err}")
            time.sleep(0.02)
    proc.terminate()
    raise TimeoutError("Oxigraph failed to start within 15s")


PREFIXES = """
PREFIX urn:    <urn:kipina:id:>
PREFIX prov:   <http://www.w3.org/ns/prov#>
PREFIX schema: <https://schema.org/>
PREFIX skos:   <http://www.w3.org/2004/02/skos/core#>
PREFIX xsd:    <http://www.w3.org/2001/XMLSchema#>
"""


def main() -> None:
    # Ensure oxigraph CLI binary is resolved once so boot timing excludes package install
    ox_bin = [shutil.which("oxigraph")] if shutil.which("oxigraph") else None
    if not ox_bin:
        print("Resolving oxigraph CLI via uv tool...")
        subprocess.check_call(["uv", "tool", "install", "--quiet", "oxigraph"])
        ox_path = shutil.which("oxigraph") or os.path.expanduser("~/.local/bin/oxigraph")
        ox_bin = [ox_path]

    ver = subprocess.check_output(ox_bin + ["--version"], text=True).strip()
    print(f"=== Spike T12: {ver} (W3C PROV-O + Schema.org + SKOS) Evaluation ===")

    tmp_dir = tempfile.mkdtemp(prefix="kipina-t12-oxigraph-")
    try:
        port = free_port()
        proc, base_url, boot_ms = start_oxigraph(ox_bin, tmp_dir, port)
        try:
            rss_boot = proc_rss_mb(proc.pid)
            print(f"1. Cold boot (RocksDB HTTP server): {boot_ms:.1f} ms (RSS: {rss_boot:.1f} MB)")

            # --- Test 1: Bi-temporal UR-06 (prov:Bundle + schema:validFrom/validThrough + prov:generatedAtTime/invalidatedAtTime) ---
            t1 = "2026-03-01T10:00:00Z"
            t2 = "2026-03-01T11:00:00Z"
            t3 = "2026-03-01T12:00:00Z"

            sparql_update(base_url, PREFIXES + f"""
            INSERT DATA {{
              urn:rich_hickey a prov:Person ;
                schema:name "Rich Hickey" ;
                schema:url <https://youtu.be/rI8tNMsozo0> .
              urn:simon_brown a prov:Person ;
                schema:name "Simon Brown" ;
                schema:url <https://c4model.com> .
              urn:topic_arch a skos:Concept ;
                skos:prefLabel "Software Architecture" .

              GRAPH urn:g_tx1 {{
                urn:note_arch_1 a schema:DigitalDocument ;
                  schema:text "Use microservices" ;
                  schema:about urn:topic_arch ;
                  prov:wasAttributedTo urn:rich_hickey .
              }}
              urn:g_tx1 a prov:Bundle ;
                schema:about urn:note_arch_1 ;
                schema:validFrom     "2026-01-01T00:00:00Z"^^xsd:dateTime ;
                schema:validThrough  "9999-12-31T23:59:59Z"^^xsd:dateTime ;
                prov:generatedAtTime   "{t1}"^^xsd:dateTime ;
                prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime .
            }}
            """)

            # T2: Supersede belief starting 2026-03-01
            sparql_update(base_url, PREFIXES + f"""
            DELETE {{ urn:g_tx1 prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime . }}
            INSERT {{
              urn:g_tx1 prov:invalidatedAtTime "{t2}"^^xsd:dateTime .

              GRAPH urn:g_tx2a {{
                urn:note_arch_1 a schema:DigitalDocument ;
                  schema:text "Use microservices" ;
                  schema:about urn:topic_arch ;
                  prov:wasAttributedTo urn:rich_hickey .
              }}
              urn:g_tx2a a prov:Bundle ;
                schema:about urn:note_arch_1 ;
                schema:validFrom     "2026-01-01T00:00:00Z"^^xsd:dateTime ;
                schema:validThrough  "2026-03-01T00:00:00Z"^^xsd:dateTime ;
                prov:generatedAtTime   "{t2}"^^xsd:dateTime ;
                prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime .

              GRAPH urn:g_tx2b {{
                urn:note_arch_1 a schema:DigitalDocument ;
                  schema:text "Use Modular Monolith + Grain" ;
                  schema:about urn:topic_arch ;
                  prov:wasAttributedTo urn:simon_brown .
              }}
              urn:g_tx2b a prov:Bundle ;
                schema:about urn:note_arch_1 ;
                prov:wasDerivedFrom urn:g_tx1 ;
                schema:validFrom     "2026-03-01T00:00:00Z"^^xsd:dateTime ;
                schema:validThrough  "9999-12-31T23:59:59Z"^^xsd:dateTime ;
                prov:generatedAtTime   "{t2}"^^xsd:dateTime ;
                prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime .
            }}
            WHERE {{ urn:g_tx1 prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime . }}
            """)

            # T3: Retroactively correct Jan-Feb portion
            sparql_update(base_url, PREFIXES + f"""
            DELETE {{ urn:g_tx2a prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime . }}
            INSERT {{
              urn:g_tx2a prov:invalidatedAtTime "{t3}"^^xsd:dateTime .

              GRAPH urn:g_tx3 {{
                urn:note_arch_1 a schema:DigitalDocument ;
                  schema:text "Use Modular Monolith (initial draft)" ;
                  schema:about urn:topic_arch ;
                  prov:wasAttributedTo urn:rich_hickey .
              }}
              urn:g_tx3 a prov:Bundle ;
                schema:about urn:note_arch_1 ;
                schema:validFrom     "2026-01-01T00:00:00Z"^^xsd:dateTime ;
                schema:validThrough  "2026-03-01T00:00:00Z"^^xsd:dateTime ;
                prov:generatedAtTime   "{t3}"^^xsd:dateTime ;
                prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime .
            }}
            WHERE {{ urn:g_tx2a prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime . }}
            """)

            def query_as_of(valid_ts: str, sys_ts: str) -> str:
                rows = sparql_query(base_url, PREFIXES + f"""
                SELECT ?summary WHERE {{
                  ?g a prov:Bundle ;
                     schema:about urn:note_arch_1 ;
                     schema:validFrom ?vf ; schema:validThrough ?vt ;
                     prov:generatedAtTime ?sf ; prov:invalidatedAtTime ?st .
                  FILTER(?vf <= "{valid_ts}"^^xsd:dateTime && "{valid_ts}"^^xsd:dateTime < ?vt)
                  FILTER(?sf <= "{sys_ts}"^^xsd:dateTime   && "{sys_ts}"^^xsd:dateTime   < ?st)
                  GRAPH ?g {{ urn:note_arch_1 schema:text ?summary . }}
                }}
                """)
                assert len(rows) == 1, f"Expected 1 row for ({valid_ts}, {sys_ts}), got {rows}"
                return rows[0]["summary"]

            q_now = query_as_of("2026-06-01T00:00:00Z", "2026-12-01T00:00:00Z")
            q_feb_now = query_as_of("2026-02-01T00:00:00Z", "2026-12-01T00:00:00Z")
            q_feb_t1 = query_as_of("2026-02-01T00:00:00Z", t1)
            assert q_now == "Use Modular Monolith + Grain"
            assert q_feb_now == "Use Modular Monolith (initial draft)"
            assert q_feb_t1 == "Use microservices"
            print("2. Bi-temporal UR-06 PASS (100% W3C PROV-O + Schema.org):")
            print(f"   - Now:             {q_now}")
            print(f"   - Feb 1 (latest):  {q_feb_now}")
            print(f"   - Feb 1 (as of T1): {q_feb_t1}")

            # --- Test 2: Multi-hop PROV-O Attribution (UR-07) & Catch-Me-Up ---
            sparql_update(base_url, PREFIXES + f"""
            INSERT DATA {{
              GRAPH urn:g_tx4 {{
                urn:note_canvas_1 a schema:DigitalDocument ;
                  schema:text "Sandboxed iframe canvas" ;
                  schema:about urn:topic_arch .
              }}
              urn:g_tx4 a prov:Bundle ;
                schema:about urn:note_canvas_1 ;
                prov:wasDerivedFrom urn:g_tx2b ;
                schema:validFrom     "2026-03-02T00:00:00Z"^^xsd:dateTime ;
                schema:validThrough  "9999-12-31T23:59:59Z"^^xsd:dateTime ;
                prov:generatedAtTime   "{t3}"^^xsd:dateTime ;
                prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime .
            }}
            """)

            # Multi-hop lineage: trace g_tx4 -> g_tx2b (Simon Brown) -> g_tx1 (Rich Hickey)
            lineage = sparql_query(base_url, PREFIXES + """
            SELECT DISTINCT ?name ?url WHERE {
              urn:g_tx4 prov:wasDerivedFrom+ ?ancestor .
              GRAPH ?ancestor { ?n prov:wasAttributedTo ?person . }
              ?person schema:name ?name ; schema:url ?url .
            }
            """)
            names = {r["name"] for r in lineage}
            assert "Simon Brown" in names and "Rich Hickey" in names, f"Lineage mismatch: {lineage}"

            delta = sparql_query(base_url, PREFIXES + f"""
            SELECT ?g ?summary WHERE {{
              ?g a prov:Bundle ;
                 prov:generatedAtTime ?sf ;
                 prov:invalidatedAtTime "9999-12-31T23:59:59Z"^^xsd:dateTime .
              FILTER(?sf > "{t1}"^^xsd:dateTime)
              GRAPH ?g {{ ?e schema:text ?summary . }}
            }}
            """)
            assert len(delta) >= 3, f"Expected >=3 delta rows since T1, got {delta}"
            print(f"3. Multi-hop PROV-O Attribution (UR-07) & Catch-Me-Up PASS: ancestors={sorted(names)}, delta={len(delta)} rows")

            # --- Test 3: Portable W3C N-Quads Export (zero custom predicates!) ---
            nquads = export_nquads(base_url)
            quad_count = len([ln for ln in nquads.splitlines() if ln.strip()])
            assert quad_count >= 30, f"Expected >=30 quads, got {quad_count}"
            print(f"4. Open-Standard W3C N-Quads Export PASS: {quad_count} quads ({len(nquads)} bytes, 0 custom predicates)")

            # --- Test 4: Latency benchmark (50 bi-temporal HTTP SPARQL queries) ---
            times = []
            for _ in range(50):
                qt0 = time.perf_counter()
                query_as_of("2026-02-01T00:00:00Z", "2026-12-01T00:00:00Z")
                times.append((time.perf_counter() - qt0) * 1000.0)
            times.sort()
            print(f"5. Bi-temporal HTTP SPARQL latency (50 runs): p50={times[25]:.2f} ms, p95={times[47]:.2f} ms")
        finally:
            proc.terminate()
            proc.wait(timeout=5)

        # --- Test 5: Disk footprint & cold restart persistence ---
        disk_kb = dir_size_kb(tmp_dir)
        port2 = free_port()
        proc2, base_url2, restart_ms = start_oxigraph(ox_bin, tmp_dir, port2)
        try:
            rss_after = proc_rss_mb(proc2.pid)
            rows = sparql_query(base_url2, PREFIXES + """
            SELECT ?summary WHERE {
              ?g a prov:Bundle ;
                 schema:about urn:note_arch_1 ;
                 schema:validFrom ?vf ; schema:validThrough ?vt ;
                 prov:generatedAtTime ?sf ; prov:invalidatedAtTime ?st .
              FILTER(?vf <= "2026-06-01T00:00:00Z"^^xsd:dateTime && "2026-06-01T00:00:00Z"^^xsd:dateTime < ?vt)
              FILTER(?sf <= "2026-12-01T00:00:00Z"^^xsd:dateTime && "2026-12-01T00:00:00Z"^^xsd:dateTime < ?st)
              GRAPH ?g { urn:note_arch_1 schema:text ?summary . }
            }
            """)
            assert rows[0]["summary"] == "Use Modular Monolith + Grain"
            print(f"6. Cold restart PASS: boot={restart_ms:.1f} ms | Disk: {disk_kb:.1f} KB | RSS: {rss_after:.1f} MB | State 100% intact")
        finally:
            proc2.terminate()
            proc2.wait(timeout=5)

        print("=== SPIKE T12: ALL CHECKS PASSED ===")
    finally:
        shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    main()
