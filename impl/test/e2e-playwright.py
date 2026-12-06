#!/usr/bin/env python3
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright

IMPL_DIR = Path(__file__).resolve().parent.parent
TOKENS_PATH = IMPL_DIR / "resources" / "tokens.json"


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def wait_health(url: str, timeout: float = 10.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(f"{url}/health", timeout=1.0) as r:
                if r.status == 200:
                    return json.loads(r.read().decode("utf-8"))
        except Exception:
            time.sleep(0.05)
    raise RuntimeError(f"Server {url} failed health check")


def allowed_token_hexes() -> set[str]:
    data = json.loads(TOKENS_PATH.read_text(encoding="utf-8"))
    hexes = set()
    for _k, v in data["color"].items():
        hexes.add(v["$value"]["hex"].upper())
    return hexes


def check_css_tokens_only(page, allowed_hexes: set[str], route: str):
    styles = page.evaluate(
        """() => Array.from(document.querySelectorAll('style')).map(s => s.textContent).join('\\n')"""
    )
    found_hexes = set(h.upper() for h in re.findall(r"#[0-9a-fA-F]{3,8}\b", styles))
    unknown = found_hexes - allowed_hexes
    assert not unknown, f"Route {route} contains non-token hex colors in CSS: {unknown}"
    assert "rgb(" not in styles.lower() and "rgba(" not in styles.lower(), (
        f"Route {route} contains raw rgb/rgba in CSS instead of tokens.json"
    )


def assert_zero_overflow(page, route: str, width: int):
    overflow = page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")
    assert overflow <= 0, f"Horizontal overflow {overflow}px on {route} at width {width}"


def main():
    tmp_dir = Path(tempfile.mkdtemp(prefix="kipina-e2e-"))
    db_path = tmp_dir / "e2e.db"
    port = free_port()
    base_url = f"http://127.0.0.1:{port}"
    env = {
        **os.environ,
        "PORT": str(port),
        "KIPINA_HOST": "127.0.0.1",
        "KIPINA_DB_PATH": str(db_path),
        "KIPINA_TOKENS": "alice=alice-token,bob=bob-token",
    }
    proc = subprocess.Popen(
        ["bash", str(IMPL_DIR / "start.sh")],
        cwd=str(IMPL_DIR),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )

    try:
        health = wait_health(base_url)
        assert health["ok"] is True

        allowed_hexes = allowed_token_hexes()
        declared_tools_by_route = {
            "/": {"startConversation", "submitTurn", "admitTask", "readWorkspace"},
            "/voice": {"startVoiceSession", "submitSpokenTurn", "stopVoiceSession"},
            "/knowledge": {
                "captureNote",
                "approveNote",
                "rejectNote",
                "searchKnowledge",
                "supersedeNote",
                "attributeNoteSource",
                "exportKnowledge",
            },
            "/briefing": {"readCatchUpBriefing"},
            "/canvas": {"transformReply", "saveCanvasEdit", "readCanvas", "promoteCanvasInsight"},
            "/diagnostics": set(),
        }
        expected_headings = {
            "/": "Kipinä",
            "/voice": "Kipinä Voice",
            "/knowledge": "Journal & knowledge",
            "/briefing": "Catch me up",
            "/canvas": "Multimodal canvas",
            "/diagnostics": "Audio diagnostics",
        }

        with sync_playwright() as p:
            launch_kwargs = {"headless": True, "args": ["--no-sandbox", "--disable-dev-shm-usage"]}
            if Path("/usr/bin/google-chrome").exists():
                launch_kwargs["executable_path"] = "/usr/bin/google-chrome"
            else:
                launch_kwargs["channel"] = "chromium"
            browser = p.chromium.launch(**launch_kwargs)

            # 1) Unauthenticated form check on /
            anon_ctx = browser.new_context(viewport={"width": 1320, "height": 840})
            anon_page = anon_ctx.new_page()
            anon_page.goto(f"{base_url}/", wait_until="networkidle")
            anon_page.locator("form[toolname='startConversation']").get_by_role("button", name="New conversation").click()
            anon_alert = anon_page.locator("form[toolname='startConversation']").locator("..").locator("[role='alert']")
            anon_alert.wait_for(state="visible", timeout=5000)
            assert "Sign in as the workspace owner to start a conversation." in anon_alert.inner_text()
            anon_ctx.close()

            # 2) Authenticated Alice E2E across all 6 routes
            ctx = browser.new_context(
                viewport={"width": 1320, "height": 840},
                extra_http_headers={"Authorization": "Bearer alice-token"},
            )
            ctx.add_init_script(
                """
                window.__getUserMediaCalls = 0;
                if (!navigator.mediaDevices) navigator.mediaDevices = {};
                navigator.mediaDevices.getUserMedia = async () => {
                  window.__getUserMediaCalls += 1;
                  throw new Error('getUserMedia should not be auto-called');
                };
                """
            )
            page = ctx.new_page()
            console_errors = []
            page_errors = []
            page.on("console", lambda m: console_errors.append(m.text) if m.type == "error" else None)
            page.on("pageerror", lambda err: page_errors.append(str(err)))

            # --- / (Workspace) ---
            page.goto(f"{base_url}/", wait_until="networkidle")
            check_css_tokens_only(page, allowed_hexes, "/")
            assert page.get_by_role("heading", name="Kipinä").is_visible()

            # Theme toggle persistence
            page.locator("#theme-toggle").click()
            assert page.evaluate("() => document.documentElement.getAttribute('data-theme')") == "light"
            page.reload(wait_until="networkidle")
            assert page.evaluate("() => document.documentElement.getAttribute('data-theme')") == "light"
            page.locator("#theme-toggle").click()
            assert page.evaluate("() => document.documentElement.getAttribute('data-theme')") == "dark"

            # Refresh secondary outline styling
            refresh_bg = page.locator("form[toolname='readWorkspace'] button").evaluate(
                "el => getComputedStyle(el).backgroundColor"
            )
            assert refresh_bg in ("rgba(0, 0, 0, 0)", "transparent")

            # StartConversation & auto-bind
            f_start = page.locator("form[toolname='startConversation']")
            f_start.get_by_role("textbox", name="Conversation title").fill("Cycle 04 E2E")
            f_start.get_by_role("button", name="New conversation").click()
            a_start = f_start.locator("..").locator("[role='alert']")
            a_start.wait_for(state="visible")
            assert "Started conversation conv-" in a_start.inner_text()
            conv_id = page.locator("form[toolname='submitTurn'] input[name='conversationId']").input_value()
            assert conv_id.startswith("conv-")

            # SubmitTurn + empty refusal
            f_turn = page.locator("form[toolname='submitTurn']")
            f_turn.get_by_role("textbox", name="Message").fill("")
            f_turn.get_by_role("button", name="Send").click()
            a_turn = f_turn.locator("..").locator("[role='alert']")
            a_turn.wait_for(state="visible")
            assert "Enter a nonempty message before sending." in a_turn.inner_text()

            f_turn.get_by_role("textbox", name="Message").fill("Summarize today's open tasks")
            f_turn.get_by_role("button", name="Send").click()
            page.locator("#active-transcript .pill-text").first.wait_for(state="visible")
            assert f"Recorded turn in conversation {conv_id}." in a_turn.inner_text()

            # AdmitTask + conflict refusal
            f_task = page.locator("form[toolname='admitTask']")
            f_task.get_by_role("textbox", name="Request ID").fill("req-e2e-1")
            f_task.get_by_role("textbox", name="Workspace").fill("main")
            f_task.get_by_role("textbox", name="Instruction").fill("Verify release")
            f_task.get_by_role("button", name="Admit task").click()
            a_task = f_task.locator("..").locator("[role='alert']")
            a_task.wait_for(state="visible")
            assert "Accepted task task-" in a_task.inner_text()

            f_task.get_by_role("textbox", name="Request ID").fill("req-e2e-1")
            f_task.get_by_role("textbox", name="Instruction").fill("Conflicting work")
            f_task.get_by_role("button", name="Admit task").click()
            page.wait_for_timeout(150)
            assert "Request ID req-e2e-1 was already used with different input" in a_task.inner_text()

            # ReadWorkspace
            page.locator("form[toolname='readWorkspace'] button[type='submit']").click()
            a_ws = page.locator("form[toolname='readWorkspace']").locator("..").locator("[role='alert']")
            a_ws.wait_for(state="visible")
            assert "Workspace loaded." in a_ws.inner_text()

            # --- /voice ---
            page.goto(f"{base_url}/voice", wait_until="networkidle")
            assert page.evaluate("() => window.__getUserMediaCalls") == 0
            assert page.locator("#voice-orb").get_attribute("data-phase") == "READY"
            assert page.locator("#voice-transcript .pill-text").count() >= 1

            f_vs_start = page.locator("form[toolname='startVoiceSession']")
            f_vs_start.get_by_role("button", name="Start voice").click()
            a_vs_start = f_vs_start.locator("..").locator("[role='alert']")
            a_vs_start.wait_for(state="visible")
            assert "Voice session vs-" in a_vs_start.inner_text()
            assert page.locator("#voice-orb").get_attribute("data-phase") == "LISTENING"

            f_vs_turn = page.locator("form[toolname='submitSpokenTurn']")
            f_vs_turn.get_by_role("textbox", name="Spoken transcript").fill("Check open release tasks")
            f_vs_turn.get_by_role("button", name="Send spoken turn").click()
            page.locator("#voice-transcript .pill-voice").first.wait_for(state="visible")

            f_vs_stop = page.locator("form[toolname='stopVoiceSession']")
            f_vs_stop.get_by_role("textbox", name="Stop reason").fill("barge-in")
            f_vs_stop.get_by_role("button", name="Stop voice").click()
            a_vs_stop = f_vs_stop.locator("..").locator("[role='alert']")
            a_vs_stop.wait_for(state="visible")
            assert page.locator("#voice-orb").get_attribute("data-phase") == "STOPPED"

            f_vs_turn.get_by_role("textbox", name="Spoken transcript").fill("After stop")
            f_vs_turn.get_by_role("button", name="Send spoken turn").click()
            a_vs_turn = f_vs_turn.locator("..").locator("[role='alert']")
            a_vs_turn.wait_for(state="visible")
            assert "Start a new voice session to continue." in a_vs_turn.inner_text()

            # --- /knowledge ---
            page.goto(f"{base_url}/knowledge", wait_until="networkidle")
            f_cap = page.locator("form[toolname='captureNote']")
            f_cap.get_by_role("textbox", name="Note title").fill("Frozen specs, throwaway code")
            f_cap.get_by_role("textbox", name="Summary").fill("Phoenix architecture regenerates replaceable parts.")
            f_cap.get_by_role("textbox", name="Topics").fill("Architecture, User experience")
            f_cap.get_by_role("button", name="Capture note").click()
            a_cap = f_cap.locator("..").locator("[role='alert']")
            a_cap.wait_for(state="visible")
            assert "Captured proposed note note-" in a_cap.inner_text()

            # Click note card to populate noteId inputs (@item-03-004)
            note_card = page.locator(".note-card").first
            note_id = note_card.get_attribute("data-note-id")
            note_card.click()
            assert page.locator("form[toolname='approveNote'] input[name='noteId']").input_value() == note_id

            # Approve
            f_app = page.locator("form[toolname='approveNote']")
            f_app.get_by_role("button", name="Approve").click()
            a_app = f_app.locator("..").locator("[role='alert']")
            a_app.wait_for(state="visible")
            assert f"Confirmed note {note_id}." in a_app.inner_text()

            # Credit source (Chad Fowler)
            f_attr = page.locator("form[toolname='attributeNoteSource']")
            f_attr.get_by_role("textbox", name="Person").fill("Chad Fowler")
            f_attr.get_by_role("textbox", name="Talk or source title").fill("Ep. #11: Durable Systems, Disposable Code")
            f_attr.get_by_role("textbox", name="Source URL").fill("https://www.youtube.com/watch?v=3SxrSf3W0XQ")
            f_attr.get_by_role("button", name="Credit source").click()
            a_attr = f_attr.locator("..").locator("[role='alert']")
            a_attr.wait_for(state="visible")
            assert "Credited Chad Fowler" in a_attr.inner_text()

            # Search by Person textbox and by keyword
            f_srch = page.locator("form[toolname='searchKnowledge']")
            f_srch.get_by_role("textbox", name="Person").fill("Chad Fowler")
            f_srch.get_by_role("button", name="Search").click()
            page.wait_for_timeout(150)
            assert page.locator(".note-card").count() == 1
            f_srch.get_by_role("textbox", name="Person").fill("")
            f_srch.get_by_role("textbox", name="Search notes").fill("Chad")
            f_srch.get_by_role("button", name="Search").click()
            page.wait_for_timeout(150)
            assert page.locator(".note-card").count() == 1
            f_srch.get_by_role("textbox", name="Search notes").fill("")

            # Supersede confirmed note
            f_sup = page.locator("form[toolname='supersedeNote']")
            f_sup.get_by_role("textbox", name="Replacement title").fill("Barge-in keeps voice listening")
            f_sup.get_by_role("textbox", name="Replacement summary").fill("Interrupt speech without closing session.")
            f_sup.get_by_role("button", name="Supersede note").click()
            a_sup = f_sup.locator("..").locator("[role='alert']")
            a_sup.wait_for(state="visible")
            assert f"Superseded note {note_id} with note-" in a_sup.inner_text()

            # Reject a second proposed note via UI
            f_cap.get_by_role("textbox", name="Note title").fill("To reject in UI")
            f_cap.get_by_role("textbox", name="Summary").fill("Should transition to rejected")
            f_cap.get_by_role("button", name="Capture note").click()
            page.wait_for_timeout(150)
            rej_nid = page.locator(".note-card[data-status='proposed']").first.get_attribute("data-note-id")
            page.locator(f".note-card[data-note-id='{rej_nid}']").click()
            f_rej = page.locator("form[toolname='rejectNote']")
            f_rej.get_by_role("button", name="Reject").click()
            a_rej = f_rej.locator("..").locator("[role='alert']")
            a_rej.wait_for(state="visible")
            assert f"Rejected note {rej_nid}." in a_rej.inner_text()

            # Export JSON-LD, N-Quads, and invalid format
            f_exp = page.locator("form[toolname='exportKnowledge']")
            f_exp.get_by_role("textbox", name="Export format").fill("nquads")
            f_exp.get_by_role("button", name="Export knowledge").click()
            a_exp = f_exp.locator("..").locator("[role='alert']")
            a_exp.wait_for(state="visible")
            assert "Exported personal knowledge." in a_exp.inner_text()
            assert "http://www.w3.org/ns/prov#wasAttributedTo" in page.locator("#export-output").inner_text()

            f_exp.get_by_role("textbox", name="Export format").fill("invalid")
            f_exp.get_by_role("button", name="Export knowledge").click()
            page.wait_for_timeout(150)
            assert "Supported export formats are 'jsonld' and 'nquads'." in a_exp.inner_text()

            # --- /briefing ---
            page.goto(f"{base_url}/briefing", wait_until="networkidle")
            f_brief = page.locator("form[toolname='readCatchUpBriefing']")
            f_brief.get_by_role("button", name="Catch me up").click()
            a_brief = f_brief.locator("..").locator("[role='alert']")
            a_brief.wait_for(state="visible")
            assert "Loaded catch-up briefing." in a_brief.inner_text()
            assert "Chad Fowler" in page.locator("#briefing-content").inner_text()

            # --- /canvas ---
            page.goto(f"{base_url}/canvas", wait_until="networkidle")
            f_tr = page.locator("form[toolname='transformReply']")
            f_tr.get_by_role("textbox", name="Modality").fill("hologram")
            f_tr.get_by_role("textbox", name="Canvas title").fill("Invalid")
            f_tr.get_by_role("textbox", name="Initial content").fill("Bad")
            f_tr.get_by_role("button", name="Transform reply").click()
            a_tr = f_tr.locator("..").locator("[role='alert']")
            a_tr.wait_for(state="visible")
            assert "Supported modalities are diagram, slides, canvas, and audio_transform." in a_tr.inner_text()

            f_tr.get_by_role("textbox", name="Modality").fill("diagram")
            f_tr.get_by_role("textbox", name="Canvas title").fill("C4 Flow")
            f_tr.get_by_role("textbox", name="Initial content").fill("Context -> Container -> Component")
            f_tr.get_by_role("button", name="Transform reply").click()
            page.wait_for_timeout(150)
            assert "Created diagram canvas canvas-" in a_tr.inner_text()

            # Verify sandbox="allow-scripts" WITHOUT allow-same-origin
            sandbox_attr = page.locator("#canvas-sandbox").get_attribute("sandbox")
            assert sandbox_attr == "allow-scripts", f"Expected sandbox='allow-scripts', got {sandbox_attr!r}"

            # Interact INSIDE sandboxed iframe -> triggers postMessage -> saveCanvasEdit (v2) & promoteCanvasInsight!
            frame = page.frame_locator("#canvas-sandbox")
            frame.locator("#sandbox-edit").fill("Updated v2 via postMessage")
            frame.locator("#btn-edit").click()
            a_ed = page.locator("form[toolname='saveCanvasEdit']").locator("..").locator("[role='alert']")
            a_ed.wait_for(state="visible")
            assert "version 2." in a_ed.inner_text()

            frame.locator("#btn-promote").click()
            a_pr = page.locator("form[toolname='promoteCanvasInsight']").locator("..").locator("[role='alert']")
            a_pr.wait_for(state="visible")
            assert "Captured proposed note note-" in a_pr.inner_text()

            f_rc = page.locator("form[toolname='readCanvas']")
            f_rc.get_by_role("button", name="Load canvas").click()
            a_rc = f_rc.locator("..").locator("[role='alert']")
            a_rc.wait_for(state="visible")
            assert "Loaded canvas history." in a_rc.inner_text()

            # --- /diagnostics ---
            page.goto(f"{base_url}/diagnostics", wait_until="networkidle")
            assert page.locator("#diagnostics-list .action-card").count() >= 1
            page.locator(".diag-filter-btn[data-filter='rnnoise']").click()
            page.wait_for_timeout(150)

            # 3) Responsive layout, affordances conformance & 0px horizontal overflow across all 6 routes x 3 viewports
            console_errors.clear()
            for width, height in [(1320, 840), (768, 1024), (390, 844)]:
                page.set_viewport_size({"width": width, "height": height})
                for route, expected_tools in declared_tools_by_route.items():
                    page.goto(f"{base_url}{route}", wait_until="networkidle")
                    check_css_tokens_only(page, allowed_hexes, route)
                    assert_zero_overflow(page, route, width)
                    assert page.get_by_role("heading", name=expected_headings[route]).is_visible()

                    found_tools = set(
                        page.evaluate("() => Array.from(document.querySelectorAll('form[toolname]')).map(f => f.getAttribute('toolname'))")
                    )
                    assert found_tools == expected_tools, f"Toolname mismatch on {route}: {found_tools} != {expected_tools}"

                    if route == "/" and width > 1080:
                        cols = page.locator(".workspace-grid").evaluate("el => getComputedStyle(el).gridTemplateColumns.split(' ').length")
                        assert cols == 3, f"Desktop / should have 3 columns, got {cols}"
                    elif route == "/" and 601 <= width <= 1080:
                        cols = page.locator(".workspace-grid").evaluate("el => getComputedStyle(el).gridTemplateColumns.split(' ').length")
                        assert cols == 2, f"Tablet / should have 2 columns, got {cols}"
                    elif width <= 600:
                        hdr_h = page.locator("header.pi-header").evaluate("el => el.getBoundingClientRect().height")
                        assert hdr_h <= 56.5, f"Mobile header height {hdr_h} > 56px on {route}"
                        badge_vis = page.locator(".owner-badge").is_visible()
                        assert not badge_vis, f"Owner badge should be hidden <=600px on {route}"
                        if route == "/":
                            ty = page.locator(".pane-transcript").evaluate("el => el.getBoundingClientRect().top")
                            cy = page.locator(".pane-conversations").evaluate("el => el.getBoundingClientRect().top")
                            assert ty < cy, f"Active transcript ({ty}) should precede conversations ({cy}) on mobile"

            assert not console_errors, f"Console errors on clean navigation: {console_errors}"
            assert not page_errors, f"Page errors encountered: {page_errors}"
            browser.close()
        print("E2E Playwright checks PASSED (all 6 routes x 3 viewports, all 5 slices affordances, zero errors).")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
        shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    main()
