#!/usr/bin/env python3
"""
Executable Technical Spike T4: Sandboxed Multimodal Canvas Bridge (UR-03 / Slice 05).
Proves in real headless Chromium (Playwright) that:
1. A sandboxed iframe (`sandbox="allow-scripts"`, NO allow-same-origin) renders
   three understanding modalities: Diagram, Interactive Teacher Slides, and Editable Canvas.
2. Origin isolation holds: attempting to read `window.parent.document` inside the
   sandboxed iframe throws a DOM SecurityError.
3. Collaborative edits inside the sandbox emit typed `postMessage` events
   (`kipina.canvas.edit` / `kipina.canvas.promote`) to the host shell, which dispatches
   authenticated owner commands without exposing tokens to the sandbox.
"""
import json
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from playwright.sync_api import sync_playwright

SANDBOX_HTML = """<!DOCTYPE html>
<html>
<head><meta charset="utf-8"><style>
  body { font-family: system-ui, sans-serif; margin: 12px; background: #0f172a; color: #f8fafc; }
  button { padding: 6px 12px; margin-right: 6px; border-radius: 6px; border: 1px solid #334155; background: #1e293b; color: #f8fafc; cursor: pointer; }
  textarea { width: 100%; height: 64px; background: #1e293b; color: #f8fafc; border: 1px solid #475569; border-radius: 6px; padding: 6px; }
</style></head>
<body>
  <div id="mode-bar">
    <button id="btn-diagram" onclick="setMode('diagram')">Diagram</button>
    <button id="btn-slides" onclick="setMode('slides')">Slides</button>
    <button id="btn-canvas" onclick="setMode('canvas')">Editable Canvas</button>
  </div>
  <div id="stage" style="margin-top:10px;"></div>
  <div id="isolation-status"></div>
  <script>
    // Prove sandbox cannot access parent DOM/cookies
    let isolated = false;
    try {
      const _ = window.parent.document.cookie;
      isolated = false;
    } catch (e) {
      isolated = true;
    }
    document.getElementById('isolation-status').textContent = isolated ? 'SANDBOX_ISOLATED' : 'BREACH';
    window.parent.postMessage({ type: 'kipina.canvas.isolation', isolated }, '*');

    let slideIdx = 0;
    const slides = ['1. Big-Picture Event Storming', '2. Event Modeling Slices', '3. C4 Modular Monolith'];

    function setMode(m) {
      const stage = document.getElementById('stage');
      if (m === 'diagram') {
        stage.innerHTML = '<svg id="diagram-svg" width="320" height="60"><rect x="4" y="10" width="90" height="36" rx="6" fill="#1d4ed8"/><text x="14" y="33" fill="#fff" font-size="12">Events</text><rect x="120" y="10" width="90" height="36" rx="6" fill="#059669"/><text x="132" y="33" fill="#fff" font-size="12">C4 Core</text></svg>';
      } else if (m === 'slides') {
        stage.innerHTML = `<div id="slide-text">${slides[slideIdx]}</div><button id="next-slide" onclick="slideIdx=(slideIdx+1)%slides.length;setMode('slides')">Next slide</button>`;
      } else {
        stage.innerHTML = '<textarea id="canvas-editor">Bounded Context: Digital Twin</textarea><br/><button id="save-edit" onclick="saveEdit()">Save Edit</button><button id="promote-note" onclick="promote()">Promote Insight</button>';
      }
    }

    function saveEdit() {
      const content = document.getElementById('canvas-editor').value;
      window.parent.postMessage({ type: 'kipina.canvas.edit', canvasId: 'canvas-1', content }, '*');
    }
    function promote() {
      const content = document.getElementById('canvas-editor').value;
      window.parent.postMessage({ type: 'kipina.canvas.promote', canvasId: 'canvas-1', title: 'Canvas Insight', summary: content }, '*');
    }
    setMode('diagram');
  </script>
</body>
</html>"""

HOST_HTML = f"""<!DOCTYPE html>
<html>
<head><meta charset="utf-8"><title>Kipinä Host Shell (Spike T4)</title></head>
<body>
  <h1>Kipinä Host</h1>
  <iframe id="canvas-frame" sandbox="allow-scripts" srcdoc='{SANDBOX_HTML.replace("'", "&#39;")}' width="520" height="240"></iframe>
  <pre id="host-log"></pre>
  <script>
    window.__events = [];
    window.addEventListener('message', async (ev) => {{
      const msg = ev.data || {{}};
      window.__events.push(msg);
      if (msg.type === 'kipina.canvas.edit') {{
        const res = await fetch('/api/canvas/' + msg.canvasId + '/edits', {{
          method: 'POST',
          headers: {{ 'Content-Type': 'application/json', 'Authorization': 'Bearer owner-token' }},
          body: JSON.stringify({{ content: msg.content }})
        }});
        window.__lastEditResp = await res.json();
      }}
      if (msg.type === 'kipina.canvas.promote') {{
        const res = await fetch('/api/canvas/' + msg.canvasId + '/promote', {{
          method: 'POST',
          headers: {{ 'Content-Type': 'application/json', 'Authorization': 'Bearer owner-token' }},
          body: JSON.stringify({{ title: msg.title, summary: msg.summary }})
        }});
        window.__lastPromoteResp = await res.json();
      }}
      document.getElementById('host-log').textContent = JSON.stringify(window.__events);
    }});
  </script>
</body>
</html>"""

VERSIONS = [{"version": 1, "content": "Initial diagram"}]
PROMOTED = []


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        if self.path == "/":
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write(HOST_HTML.encode("utf-8"))
        else:
            self.send_response(404)
            self.end_headers()

    def do_POST(self):
        if self.headers.get("Authorization") != "Bearer owner-token":
            self.send_response(401)
            self.end_headers()
            return
        length = int(self.headers.get("Content-Length", "0"))
        payload = json.loads(self.rfile.read(length).decode("utf-8"))
        if self.path.endswith("/edits"):
            v = len(VERSIONS) + 1
            VERSIONS.append({"version": v, "content": payload["content"]})
            body = json.dumps({"ok": True, "version": v, "versions": VERSIONS}).encode("utf-8")
            self.send_response(201)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(body)
        elif self.path.endswith("/promote"):
            note = {"noteId": f"note-{len(PROMOTED)+1}", "status": "proposed", **payload}
            PROMOTED.append(note)
            body = json.dumps({"ok": True, **note}).encode("utf-8")
            self.send_response(201)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(body)


def main():
    srv = HTTPServer(("127.0.0.1", 0), Handler)
    port = srv.server_address[1]
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch()
            page = browser.new_page()
            page.goto(f"http://127.0.0.1:{port}/", wait_until="load")
            frame = page.frame_locator("#canvas-frame")

            # 1. Verify sandbox origin isolation
            assert frame.locator("#isolation-status").inner_text() == "SANDBOX_ISOLATED"
            print("  ok  Sandboxed iframe origin isolation verified (parent.document blocked)")

            # 2. Verify Diagram modality renders SVG
            assert frame.locator("#diagram-svg").count() == 1
            print("  ok  Diagram modality rendered SVG inside sandbox")

            # 3. Verify Interactive Teacher Slides advance
            frame.locator("#btn-slides").click()
            assert "1. Big-Picture Event Storming" in frame.locator("#slide-text").inner_text()
            frame.locator("#next-slide").click()
            assert "2. Event Modeling Slices" in frame.locator("#slide-text").inner_text()
            print("  ok  Interactive Teacher Slides stepped cleanly (slide 1 -> slide 2)")

            # 4. Verify Editable Canvas postMessage -> authenticated host API (version 2 + promote)
            frame.locator("#btn-canvas").click()
            frame.locator("#canvas-editor").fill("Bounded Context: Digital Twin + Human Attribution (UR-07)")
            frame.locator("#save-edit").click()
            page.wait_for_function("() => window.__lastEditResp && window.__lastEditResp.version === 2")
            edit_resp = page.evaluate("() => window.__lastEditResp")
            assert edit_resp["version"] == 2 and len(edit_resp["versions"]) == 2
            print("  ok  Collaborative canvas edit saved version 2 via authenticated postMessage bridge")

            frame.locator("#promote-note").click()
            page.wait_for_function("() => window.__lastPromoteResp && window.__lastPromoteResp.status === 'proposed'")
            promo_resp = page.evaluate("() => window.__lastPromoteResp")
            assert promo_resp["status"] == "proposed" and "UR-07" in promo_resp["summary"]
            print(f"  ok  Promoted canvas insight -> proposed {promo_resp['noteId']}")

            browser.close()
        print("=== SPIKE T4 PASSED ===")
    finally:
        srv.shutdown()


if __name__ == "__main__":
    main()
