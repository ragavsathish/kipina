import json
import sys
from playwright.sync_api import sync_playwright


def assert_no_horizontal_overflow(page, label):
    dims = page.evaluate("() => ({ sw: document.documentElement.scrollWidth, cw: document.documentElement.clientWidth })")
    assert dims["sw"] <= dims["cw"], f"{label}: horizontal overflow detected ({dims['sw']} > {dims['cw']})"


def main():
    base_url = sys.argv[1].rstrip("/")
    alice_headers = {"Authorization": "Bearer alice-token"}

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)

        # 1. Unauthenticated / check: zero private data, declared toolnames only, refusal alert works
        ctx_unauth = browser.new_context(viewport={"width": 1320, "height": 840})
        page_u = ctx_unauth.new_page()
        page_u.goto(f"{base_url}/", wait_until="networkidle")
        assert page_u.locator("h1").inner_text().strip() == "Kipinä"
        tools_root = page_u.locator("form[toolname]").evaluate_all("els => els.map(e => e.getAttribute('toolname')).sort()")
        assert tools_root == ["admitTask", "readWorkspace", "startConversation", "submitTurn"], f"Unexpected root tools: {tools_root}"
        page_u.get_by_role("button", name="Refresh").click()
        alert_loc = page_u.locator("section[data-action='ReadWorkspace'] [role='alert'].is-visible")
        alert_loc.wait_for()
        alert_text = alert_loc.inner_text()
        assert "Sign in as the workspace owner to view this workspace." in alert_text
        ctx_unauth.close()

        # 2. Authenticated desktop (1320x840): WebMCP mock + full E2E UI journey
        ctx = browser.new_context(viewport={"width": 1320, "height": 840}, extra_http_headers=alice_headers)
        page = ctx.new_page()

        # Install navigator.modelContext spy & getUserMedia spy BEFORE navigation
        page.add_init_script("""
            window.__registeredTools = {};
            navigator.modelContext = {
                registerTool: function(t) { window.__registeredTools[t.name] = t; }
            };
            window.__getUserMediaCalls = 0;
            if (!navigator.mediaDevices) navigator.mediaDevices = {};
            navigator.mediaDevices.getUserMedia = function() {
                window.__getUserMediaCalls += 1;
                return Promise.reject(new Error('getUserMedia should not be called automatically'));
            };
        """)

        # Visit /
        page.goto(f"{base_url}/", wait_until="networkidle")
        assert_no_horizontal_overflow(page, "desktop-/")
        reg = page.evaluate("() => Object.keys(window.__registeredTools).sort()")
        assert reg == ["admitTask", "readWorkspace", "startConversation", "submitTurn"], f"WebMCP reg mismatch: {reg}"

        # StartConversation via form submit
        page.get_by_role("textbox", name="Conversation title").fill("Playwright Release")
        page.get_by_role("button", name="New conversation").click()
        page.locator("section[data-action='StartConversation'] [role='alert'].is-ok").wait_for()
        conv_id = page.get_by_role("textbox", name="Conversation", exact=True).input_value()
        assert conv_id.startswith("conv-"), f"Expected auto-bound convId, got {conv_id}"

        # SubmitTurn via WebMCP tool execute
        res_turn = page.evaluate("""async (cid) => {
            return await window.__registeredTools.submitTurn.execute({conversationId: cid, message: 'Summarize open tasks'});
        }""", conv_id)
        assert res_turn["ok"] is True
        assert "Recorded turn in conversation" in page.locator("section[data-action='SubmitTurn'] [role='alert']").inner_text()

        # AdmitTask via form + blank/conflict check
        req_id = page.get_by_role("textbox", name="Request ID").input_value()
        assert req_id.startswith("req-"), "Expected auto-generated requestId"
        page.get_by_role("textbox", name="Instruction").fill("Verify E2E pipeline")
        page.get_by_role("button", name="Admit task").click()
        page.locator("section[data-action='AdmitTask'] [role='alert'].is-ok").wait_for()

        # Re-use same req_id with different instruction -> conflict refusal alert
        page.get_by_role("textbox", name="Request ID").fill(req_id)
        page.get_by_role("textbox", name="Instruction").fill("Different instruction")
        page.get_by_role("button", name="Admit task").click()
        page.locator("section[data-action='AdmitTask'] [role='alert'].is-error").wait_for()
        conflict_alert = page.locator("section[data-action='AdmitTask'] [role='alert'].is-error").inner_text()
        assert "Submit a fresh request ID for new work." in conflict_alert

        # Visit /voice: verify zero getUserMedia calls, zero auto voice session, declared tools only
        page.goto(f"{base_url}/voice", wait_until="networkidle")
        assert_no_horizontal_overflow(page, "desktop-/voice")
        assert page.locator("h1").inner_text().strip() == "Kipinä Voice"
        assert page.evaluate("() => window.__getUserMediaCalls") == 0, "getUserMedia called on /voice load!"
        tools_voice = page.locator("form[toolname]").evaluate_all("els => els.map(e => e.getAttribute('toolname')).sort()")
        assert tools_voice == ["startVoiceSession", "stopVoiceSession", "submitSpokenTurn"], f"Voice tools: {tools_voice}"
        assert page.locator("#voice-orb").inner_text().strip() == "READY"

        # Start voice, spoken turn, barge-in keeping LISTENING, then explicit Stop voice
        page.get_by_role("button", name="Start voice").click()
        page.locator("section[data-action='StartVoiceSession'] [role='alert'].is-ok").wait_for()
        assert page.locator("#voice-orb").inner_text().strip() == "LISTENING"
        page.get_by_role("textbox", name="Spoken transcript").fill("Check live voice turn")
        page.get_by_role("button", name="Send spoken turn").click()
        page.locator("section[data-action='SubmitSpokenTurn'] [role='alert'].is-ok").wait_for()
        page.locator("#btn-barge-in").click()
        page.wait_for_function("() => document.getElementById('voice-stage-status').textContent.includes('remains listening')")
        assert page.locator("#voice-orb").inner_text().strip() == "LISTENING"
        page.get_by_role("button", name="Stop voice").click()
        page.locator("section[data-action='StopVoiceSession'] [role='alert'].is-ok").wait_for()
        assert page.locator("#voice-orb").inner_text().strip() == "STOPPED"

        # Visit /knowledge: verify all 6 tools, capture -> approve -> supersede -> attribute -> search
        page.goto(f"{base_url}/knowledge", wait_until="networkidle")
        assert_no_horizontal_overflow(page, "desktop-/knowledge")
        assert page.locator("h1").inner_text().strip() == "Journal & knowledge"
        tools_kn = page.locator("form[toolname]").evaluate_all("els => els.map(e => e.getAttribute('toolname')).sort()")
        assert tools_kn == ["approveNote", "attributeNoteSource", "captureNote", "rejectNote", "searchKnowledge", "supersedeNote"]

        page.get_by_role("textbox", name="Note title", exact=True).fill("Barge-in rule")
        page.get_by_role("textbox", name="Summary", exact=True).fill("Barge-in stops voice")
        page.get_by_role("textbox", name="Topics", exact=True).fill("Voice, Architecture")
        page.get_by_role("button", name="Capture note", exact=True).click()
        page.locator("section[data-action='CaptureNote'] [role='alert'].is-ok").wait_for()
        page.get_by_role("button", name="Approve", exact=True).click()
        page.locator("section[data-action='ApproveNote'] [role='alert'].is-ok").wait_for()
        page.get_by_role("textbox", name="Replacement title", exact=True).fill("Barge-in keeps voice listening")
        page.get_by_role("textbox", name="Replacement summary", exact=True).fill("Only Stop closes the voice session")
        page.get_by_role("button", name="Supersede note", exact=True).click()
        page.locator("section[data-action='SupersedeNote'] [role='alert'].is-ok").wait_for()
        page.get_by_role("textbox", name="Person", exact=True).fill("Chad Fowler")
        page.get_by_role("textbox", name="Talk or source title", exact=True).fill("Ep. #11: Durable Systems, Disposable Code")
        page.get_by_role("textbox", name="Source URL", exact=True).fill("https://www.youtube.com/watch?v=3SxrSf3W0XQ")
        page.get_by_role("button", name="Credit source", exact=True).click()
        page.locator("section[data-action='AttributeNoteSource'] [role='alert'].is-ok").wait_for()
        assert "Chad Fowler" in page.locator("#note-list").inner_text()

        # Visit /briefing: Catch me up
        page.goto(f"{base_url}/briefing", wait_until="networkidle")
        assert_no_horizontal_overflow(page, "desktop-/briefing")
        assert page.locator("h1").inner_text().strip() == "Catch me up"
        tools_br = page.locator("form[toolname]").evaluate_all("els => els.map(e => e.getAttribute('toolname')).sort()")
        assert tools_br == ["readCatchUpBriefing"]
        page.get_by_role("button", name="Catch me up").click()
        page.locator("section[data-action='ReadCatchUpBriefing'] [role='alert'].is-ok").wait_for()
        assert "Chad Fowler" in page.locator("#briefing-output").inner_text()

        # Theme toggle persisted across reload
        page.locator("#theme-toggle").click()
        assert page.evaluate("() => document.documentElement.getAttribute('data-theme')") == "light"
        page.reload(wait_until="networkidle")
        assert page.evaluate("() => document.documentElement.getAttribute('data-theme')") == "light"

        # Responsive checks: tablet 768x1024 and mobile 390x844
        for vp_name, w, h in [("tablet", 768, 1024), ("mobile", 390, 844)]:
            page.set_viewport_size({"width": w, "height": h})
            for route in ["/", "/voice", "/knowledge", "/briefing"]:
                page.goto(f"{base_url}{route}", wait_until="networkidle")
                assert_no_horizontal_overflow(page, f"{vp_name}-{route}")
                if vp_name == "mobile":
                    hdr_h = page.locator(".pi-header").evaluate("el => el.getBoundingClientRect().height")
                    assert hdr_h <= 56.5, f"Expected mobile header <= 56px on {route}, got {hdr_h}"
                    badge_vis = page.locator(".owner-badge").is_visible()
                    assert not badge_vis, f"Expected owner badge hidden at 390px on {route}"

        ctx.close()
        browser.close()
    print("Playwright E2E OK")


if __name__ == "__main__":
    main()
