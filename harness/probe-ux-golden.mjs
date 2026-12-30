#!/usr/bin/env node
// Automated AWP Voice + MCP App visual golden gate (@item-05-008).
// Verifies pixel-faithful AWP v2 geometry, clean idle load even with prior saved canvases,
// Last visual / Reset toggle, borderless saved visuals (no nested .box border or vertical gap),
// and zero truncation or clipping at 1280x800 & 390x844.
import { execFileSync } from "node:child_process";

const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const TOKEN = process.env.ALICE_TOKEN || "alice-token";

const PY_SCRIPT = `
import json, os, urllib.request
from playwright.sync_api import sync_playwright

BASE = os.environ["KIPINA_URL"]
TOKEN = os.environ["ALICE_TOKEN"]

def api(method, path, body=None):
    req = urllib.request.Request(f"{BASE}{path}", method=method)
    req.add_header("Authorization", f"Bearer {TOKEN}")
    data = json.dumps(body).encode("utf-8") if body is not None else None
    if data: req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, data=data, timeout=10) as r:
        return json.loads(r.read().decode("utf-8"))

def inspect_page(page, w, h):
    return page.evaluate("""() => {
        const hdr = document.querySelector(".app-header");
        const dock = document.querySelector(".voice-dock");
        const head = document.querySelector(".canvas-head");
        const iframe = document.querySelector("#voiceMcpHost iframe");
        const navLinks = [...document.querySelectorAll(".header-actions a, .header-actions button[aria-label]")].filter(e => !e.hasAttribute("data-theme-toggle"));
        const clipped = navLinks.filter(e => e.getBoundingClientRect().right > window.innerWidth + 1).length;
        const act = document.getElementById("voiceActivity");
        const actVisible = act ? (getComputedStyle(act).display !== "none" && !act.hidden) : false;
        const sel = document.getElementById("inputFilterSelect");
        const lastBtn = document.getElementById("restoreLastVisualBtn");
        const resetBtn = document.getElementById("resetVisualBtn");
        const micBtn = document.getElementById("mic");
        const muteBtn = document.getElementById("muteVoiceBtn");
        const stopBtn = document.getElementById("stopVoiceBtn");
        const isVis = (el) => Boolean(el && !el.hidden && getComputedStyle(el).display !== "none");
        const gapTop = (head && iframe) ? (iframe.getBoundingClientRect().top - head.getBoundingClientRect().bottom) : 999;
        return {
            overflow: document.documentElement.scrollWidth - window.innerWidth,
            hdrH: hdr ? hdr.getBoundingClientRect().height : 0,
            dockBottom: dock ? dock.getBoundingClientRect().bottom : 9999,
            clipped,
            actVisible,
            selInDetails: Boolean(sel && sel.closest("details")),
            selInDock: Boolean(sel && sel.closest(".voice-dock")),
            hasIframe: Boolean(iframe),
            sandbox: iframe ? iframe.getAttribute("sandbox") : null,
            hasBadge: document.body.innerText.includes("MCP APP"),
            lastVis: isVis(lastBtn),
            resetVis: isVis(resetBtn),
            micVis: isVis(micBtn),
            muteVis: isVis(muteBtn),
            stopVis: isVis(stopBtn),
            hasSendTurn: document.body.innerText.includes("Send turn now"),
            hasLiveExchange: Boolean(document.querySelector(".live-canvas #liveExchange")),
            gapTop
        };
    }""")

def inspect_frame(page):
    frame = page.frame_locator("#voiceMcpHost iframe")
    return frame.locator("body").evaluate("""() => {
        const util = document.querySelector(".util-bar");
        const src = document.querySelector(".source-toggle");
        const box = document.querySelector(".box");
        const svg = document.querySelector("svg");
        const isVis = (el) => Boolean(el && !el.hidden && getComputedStyle(el).display !== "none");
        const boxBorder = box ? getComputedStyle(box).borderTopStyle : "none";
        return {
            origin: window.origin,
            idleAttr: document.documentElement.getAttribute("data-idle"),
            utilVis: isVis(util),
            srcVis: isVis(src),
            boxBorder,
            hasSvg: Boolean(svg),
            svgText: svg ? svg.textContent : "",
            bodyText: document.body.innerText || ""
        };
    }""")

def check_viewport(browser, w, h, has_saved):
    ctx = browser.new_context(viewport={"width": w, "height": h}, extra_http_headers={"Tailscale-User-Login": "alice"})
    ctx.add_init_script('localStorage.setItem("kipina_theme","light");document.documentElement.setAttribute("data-theme","light");')
    page = ctx.new_page()
    page.route("https://fonts.googleapis.com/**", lambda r: r.abort())
    page.route("https://fonts.gstatic.com/**", lambda r: r.abort())
    page.goto(f"{BASE}/", wait_until="domcontentloaded")
    page.wait_for_timeout(850)

    m = inspect_page(page, w, h)
    f = inspect_frame(page)

    assert m["overflow"] <= 0, f"{w}x{h} overflow: {m['overflow']}"
    assert m["clipped"] == 0, f"{w}x{h} clipped nav: {m['clipped']}"
    assert m["hdrH"] <= (68 if w >= 780 else 60), f"{w}x{h} header height: {m['hdrH']}"
    assert m["dockBottom"] <= h + 2, f"{w}x{h} dock below fold: {m['dockBottom']} > {h}"
    assert m["hasIframe"] and m["sandbox"] == "allow-scripts", f"{w}x{h} missing sandbox iframe"
    assert m["hasBadge"], f"{w}x{h} missing MCP APP label"
    assert not m["actVisible"], f"{w}x{h} idle #voiceActivity must stay hidden"
    assert m["micVis"] and not m["muteVis"] and not m["stopVis"], f"{w}x{h} idle dock must show only Start voice (hide Mute & Stop)"
    assert not m["hasSendTurn"], f"{w}x{h} must never show Send turn now"
    assert not m["hasLiveExchange"], f"{w}x{h} .live-canvas must not contain inline #liveExchange HEARD/REPLY chat boxes"
    assert m["selInDetails"] and not m["selInDock"], f"{w}x{h} filter select must live in collapsible details"
    assert f["origin"] == "null", f"{w}x{h} iframe origin must be null"
    assert f["hasSvg"] and "Waiting for response" in f["svgText"], f"{w}x{h} '/' must open on clean idle AWP flow"
    assert not f["utilVis"] and not f["srcVis"], f"{w}x{h} idle MCP App must hide util/source"
    assert f["boxBorder"] == "none", f"{w}x{h} idle MCP App must have borderless .box"

    if has_saved:
        assert m["lastVis"], f"{w}x{h} must show Last visual chip when saved canvases exist"
        page.click("#restoreLastVisualBtn")
        page.wait_for_timeout(850)
        m2 = inspect_page(page, w, h)
        f2 = inspect_frame(page)
        assert m2["overflow"] <= 0, f"{w}x{h} saved visual overflow: {m2['overflow']}"
        assert m2["resetVis"], f"{w}x{h} must show Reset chip when viewing saved visual"
        assert m2["gapTop"] < 64, f"{w}x{h} giant vertical dead gap above saved visual: {m2['gapTop']}px"
        assert f2["boxBorder"] == "none", f"{w}x{h} saved MCP App must not draw nested inner .box border"
        assert f2["utilVis"] and f2["srcVis"], f"{w}x{h} saved MCP App must show compact bottom util & collapsed source"
        assert "flowchart" not in f2["svgText"], f"{w}x{h} directive leaked"
        assert "..." not in f2["bodyText"] and "…" not in f2["bodyText"], f"{w}x{h} prose/label truncated"
        page.click("#resetVisualBtn")
        page.wait_for_timeout(750)
        f3 = inspect_frame(page)
        assert "Waiting for response" in f3["svgText"] and not f3["utilVis"], f"{w}x{h} Reset must return to clean idle AWP flow"

    ctx.close()

def check_canvas_library(browser, w, h):
    ctx = browser.new_context(viewport={"width": w, "height": h}, extra_http_headers={"Tailscale-User-Login": "alice"})
    ctx.add_init_script('localStorage.setItem("kipina_theme","light");document.documentElement.setAttribute("data-theme","light");')
    page = ctx.new_page()
    page.route("https://fonts.googleapis.com/**", lambda r: r.abort())
    page.route("https://fonts.gstatic.com/**", lambda r: r.abort())
    page.goto(f"{BASE}/canvas", wait_until="domcontentloaded")
    page.wait_for_timeout(900)

    m = page.evaluate("""() => {
        const isVis = (el) => {
            if (!el || el.hidden) return false;
            const d = el.closest("dialog");
            if (d && !d.open) return false;
            const s = getComputedStyle(el);
            return s.display !== "none" && s.visibility !== "hidden" && el.getBoundingClientRect().width > 0;
        };
        const navLinks = [...document.querySelectorAll(".header-actions a, .header-actions button[aria-label]")].filter(e => !e.hasAttribute("data-theme-toggle"));
        const clipped = navLinks.filter(e => e.getBoundingClientRect().right > window.innerWidth + 1).length;
        const rawInputs = [...document.querySelectorAll("input, textarea")].filter(el => {
            if (!isVis(el) || el.type === "hidden") return false;
            const label = ((el.getAttribute("aria-label") || "") + " " + (el.getAttribute("placeholder") || "")).toLowerCase();
            return label.includes("canvas id") || label.includes("conversation id");
        }).length;
        const visibleCrudForms = ["transformReply", "saveCanvasEdit", "promoteCanvasInsight"].filter(id => isVis(document.getElementById(id))).length;
        const iframe = document.querySelector("#canvasMcpStage iframe");
        const pills = [...document.querySelectorAll("[data-modality-filter]")].map(b => b.getAttribute("data-modality-filter"));
        const shell = document.querySelector(".library-shell");
        const stageCard = document.querySelector(".library-stage-card");
        const sidebar = document.querySelector(".library-sidebar");
        return {
            overflow: document.documentElement.scrollWidth - window.innerWidth,
            clipped,
            hasHeading: document.body.innerText.includes("Visuals library"),
            hasDomainEvents: document.body.innerText.includes("Domain events") || Boolean(document.getElementById("eventHistory")) || Boolean(document.getElementById("eventCount")),
            rawInputs,
            visibleCrudForms,
            pills,
            cards: document.querySelectorAll("#canvasList [data-canvas-id]").length,
            hasIframe: Boolean(iframe),
            sandbox: iframe ? iframe.getAttribute("sandbox") : null,
            iframeH: iframe ? Math.round(iframe.getBoundingClientRect().height) : 0,
            shellW: shell ? Math.round(shell.getBoundingClientRect().width) : 0,
            stageW: stageCard ? Math.round(stageCard.getBoundingClientRect().width) : 0,
            stageH: stageCard ? Math.round(stageCard.getBoundingClientRect().height) : 0,
            sidebarVis: isVis(sidebar),
            hasNewBtn: isVis(document.getElementById("openCreateVisualBtn")),
            hasEditBtn: isVis(document.getElementById("openEditVisualBtn")),
            hasPromoteBtn: isVis(document.getElementById("openPromoteVisualBtn")),
            hasExpandBtn: isVis(document.getElementById("toggleExpandVisualBtn")),
            hasHistoryDetails: Boolean(document.querySelector("details#versionHistoryDrawer")),
        };
    }""")

    assert m["overflow"] <= 0, f"/canvas {w}x{h} overflow: {m['overflow']}"
    assert m["clipped"] == 0, f"/canvas {w}x{h} clipped nav: {m['clipped']}"
    assert m["hasHeading"], f"/canvas {w}x{h} missing 'Visuals library' heading"
    assert not m["hasDomainEvents"], f"/canvas {w}x{h} must not display Domain events clutter"
    assert m["rawInputs"] == 0, f"/canvas {w}x{h} exposed visible raw Canvas/Conversation ID input"
    assert m["visibleCrudForms"] == 0, f"/canvas {w}x{h} CRUD forms must live inside closed dialogs, not inline below stage"
    assert m["hasNewBtn"] and m["hasEditBtn"] and m["hasPromoteBtn"] and m["hasExpandBtn"], f"/canvas {w}x{h} missing library action buttons"
    assert m["hasHistoryDetails"], f"/canvas {w}x{h} missing collapsible details#versionHistoryDrawer"
    assert m["cards"] >= 2, f"/canvas {w}x{h} expected >=2 gallery cards, got {m['cards']}"
    assert m["hasIframe"] and m["sandbox"] == "allow-scripts", f"/canvas {w}x{h} missing sandbox iframe"
    for p_mod in ["all", "diagram", "slides", "canvas", "audio_transform"]:
        assert p_mod in m["pills"], f"/canvas {w}x{h} missing modality filter pill {p_mod}"

    if w >= 1400:
        assert m["shellW"] >= w - 16, f"/canvas {w}x{h} shell width capped: {m['shellW']} < {w - 16}"
        assert m["stageH"] >= int(h * 0.58), f"/canvas {w}x{h} viewer stage too short: {m['stageH']}px"
        assert m["iframeH"] >= int(h * 0.45), f"/canvas {w}x{h} MCP iframe too short: {m['iframeH']}px"
        page.click("#toggleExpandVisualBtn")
        page.wait_for_timeout(200)
        exp = page.evaluate("""() => {
            const s = document.querySelector(".library-stage-card");
            const sb = document.querySelector(".library-sidebar");
            const isVis = (el) => Boolean(el && !el.hidden && getComputedStyle(el).display !== "none");
            return {
                stageW: s ? Math.round(s.getBoundingClientRect().width) : 0,
                stageH: s ? Math.round(s.getBoundingClientRect().height) : 0,
                sidebarVis: isVis(sb),
                label: document.getElementById("toggleExpandVisualBtn")?.innerText || ""
            };
        }""")
        assert not exp["sidebarVis"] and exp["stageW"] >= w - 72, f"/canvas expand failed: {exp}"
        assert "Exit" in exp["label"], f"/canvas expand button must say Exit fullscreen: {exp}"
        page.keyboard.press("Escape")
        page.wait_for_timeout(200)
        restored = page.evaluate('() => getComputedStyle(document.querySelector(".library-sidebar")).display !== "none"')
        assert restored, "/canvas Escape key must exit fullscreen and restore sidebar"

    frame = page.frame_locator("#canvasMcpStage iframe")
    f = frame.locator("body").evaluate("""() => {
        const box = document.querySelector(".box");
        return { origin: window.origin, boxBorder: box ? getComputedStyle(box).borderTopStyle : "none" };
    }""")
    assert f["origin"] == "null", f"/canvas {w}x{h} iframe origin must be null"
    assert f["boxBorder"] == "none", f"/canvas {w}x{h} MCP App must render borderlessly without inner .box border"

    if w == 1280:
        page.click('[data-modality-filter="slides"]')
        page.wait_for_timeout(200)
        assert page.locator("#canvasList [data-canvas-id]").count() == 1, "/canvas slides filter must show 1 slide deck"
        page.click('[data-modality-filter="all"]')
        page.wait_for_timeout(200)

        page.click("#openEditVisualBtn")
        page.wait_for_timeout(200)
        assert page.locator("#editVisualModal[open]").count() == 1, "Edit button must open #editVisualModal"
        page.fill("#editSummary", "Library polish pass")
        page.click("#saveCanvasEdit button[type=submit]")
        page.wait_for_timeout(600)
        assert "v2" in page.locator("#stageMeta").inner_text(), "Saving edit must bump version badge to v2"

        page.click("#openPromoteVisualBtn")
        page.wait_for_timeout(200)
        assert page.locator("#promoteVisualModal[open]").count() == 1, "Promote button must open #promoteVisualModal"
        page.click("#promoteCanvasInsight button[type=submit]")
        page.wait_for_timeout(600)

        page.click("#openCreateVisualBtn")
        page.wait_for_timeout(200)
        assert page.locator("#createVisualModal[open]").count() == 1, "+ New visual must open #createVisualModal"
        page.fill("#transformTitle", "Library Test Diagram")
        page.fill("#transformContent", "flowchart LR\\n  Idea[Idea] --> Ship[Ship]")
        page.click("#transformReply button[type=submit]")
        page.wait_for_timeout(700)
        assert page.locator("#canvasList [data-canvas-id]").count() >= 3, "Creating visual must add card to gallery"

    ctx.close()

def check_active_dock(browser):
    vjs = ""
    for asset in ("/assets/voice-state.js", "/assets/voice-io.js", "/assets/voice-view.js"):
        with urllib.request.urlopen(f"{BASE}{asset}", timeout=10) as r:
            vjs += r.read().decode("utf-8") + "\\n"
    assert "Send turn now" not in vjs, "voice assets must remove Send turn now in favor of AWP Mute/Unmute"
    try:
        feats = api("GET", "/api/voice/features")
        if not feats.get("audioFilter", {}).get("ready"):
            return
    except Exception:
        return
    ctx = browser.new_context(viewport={"width": 1280, "height": 800}, extra_http_headers={"Tailscale-User-Login": "alice"})
    ctx.add_init_script('localStorage.setItem("kipina_theme","light");document.documentElement.setAttribute("data-theme","light");')
    page = ctx.new_page()
    page.route("https://fonts.googleapis.com/**", lambda r: r.abort())
    page.route("https://fonts.gstatic.com/**", lambda r: r.abort())
    page.goto(f"{BASE}/", wait_until="domcontentloaded")
    page.wait_for_timeout(850)
    page.click("#mic")
    page.wait_for_timeout(900)
    live = inspect_page(page, 1280, 800)
    assert not live["micVis"] and live["muteVis"] and live["stopVis"], f"active dock must show Mute + Stop voice and hide Start: {live}"
    assert not live["hasSendTurn"], "active dock must never show Send turn now"
    assert "Mute" in page.locator("#muteVoiceBtn").inner_text(), "active mute button must say Mute"
    assert "LISTENING" in page.locator("#phaseLabel").inner_text(), "active phase must be LISTENING"
    page.click("#muteVoiceBtn")
    page.wait_for_timeout(250)
    assert "Unmute" in page.locator("#muteVoiceBtn").inner_text(), "muted button must flip to Unmute"
    assert "MUTED" in page.locator("#phaseLabel").inner_text(), "muted phase must be MUTED"
    assert "Microphone muted" in page.locator("#dockHeadline").inner_text(), "muted headline must match AWP copy"
    page.click("#muteVoiceBtn")
    page.wait_for_timeout(250)
    assert "Mute" in page.locator("#muteVoiceBtn").inner_text(), "unmuted button must flip back to Mute"
    assert "LISTENING" in page.locator("#phaseLabel").inner_text(), "unmuted phase must return to LISTENING"
    page.click("#stopVoiceBtn")
    page.wait_for_timeout(600)
    done = inspect_page(page, 1280, 800)
    assert done["micVis"] and not done["muteVis"] and not done["stopVis"] and not done["actVisible"], f"Stop voice must return cleanly to idle dock: {done}"
    ctx.close()

def check_live_canvas_sync(browser, conv_id):
    ctx = browser.new_context(viewport={"width": 1280, "height": 800}, extra_http_headers={"Tailscale-User-Login": "alice"})
    ctx.add_init_script('localStorage.setItem("kipina_theme","light");document.documentElement.setAttribute("data-theme","light");')
    page = ctx.new_page()
    page.route("https://fonts.googleapis.com/**", lambda r: r.abort())
    page.route("https://fonts.gstatic.com/**", lambda r: r.abort())
    page.goto(f"{BASE}/", wait_until="domcontentloaded")
    page.wait_for_timeout(900)
    f0 = inspect_frame(page)
    assert "Waiting for response" in f0["svgText"], "live sync check must begin on clean idle AWP flow"
    api("POST", "/api/canvas", {
        "title": "Chat Synced Mermaid Flow",
        "modality": "diagram",
        "conversationId": conv_id,
        "content": "flowchart TD\\n  Chat[Mattermost Chat] --> Pi[Pi Agent]\\n  Pi --> Live[Live MCP App]"
    })
    page.wait_for_timeout(3200)
    f1 = inspect_frame(page)
    m1 = inspect_page(page, 1280, 800)
    assert "Mattermost Chat" in f1["svgText"] and "Live MCP App" in f1["svgText"], f"/ did not auto-sync new chat diagram: {f1}"
    assert f1["boxBorder"] == "none", "auto-synced MCP App must render borderlessly"
    assert m1["resetVis"], "auto-synced MCP App must show Reset button"
    ctx.close()

with sync_playwright() as p:
    browser = p.chromium.launch(args=["--use-fake-ui-for-media-stream", "--use-fake-device-for-media-stream"])
    check_viewport(browser, 1280, 800, has_saved=False)
    check_viewport(browser, 390, 844, has_saved=False)
    check_active_dock(browser)
    conv = api("POST", "/api/conversations", {"title": "Golden Check"})
    api("POST", "/api/canvas", {
        "title": "Voice -> Pi Architecture",
        "modality": "diagram",
        "conversationId": conv["id"],
        "content": "flowchart TD\\n  Voice[Browser Voice] -->|16kHz PCM| Pi[Pi Agent]\\n  Pi --> TTS[Kokoro TTS]"
    })
    check_viewport(browser, 1280, 800, has_saved=True)
    check_viewport(browser, 390, 844, has_saved=True)
    check_live_canvas_sync(browser, conv["id"])
    api("POST", "/api/canvas", {
        "title": "Kipina Architecture Deck",
        "modality": "slides",
        "conversationId": conv["id"],
        "content": "# Kipina Overview\\n- Local voice\\n- Sandboxed MCP Apps\\n---\\n# Next\\n- Visuals Library"
    })
    check_canvas_library(browser, 1440, 900)
    check_canvas_library(browser, 1280, 800)
    check_canvas_library(browser, 390, 844)
    browser.close()
print("probe-ux-golden OK (@item-05-007 live sync + @item-05-008 + @item-05-009)")
`;

execFileSync("python3", ["-c", PY_SCRIPT], {
  stdio: "inherit",
  env: { ...process.env, KIPINA_URL: BASE, ALICE_TOKEN: TOKEN }
});
