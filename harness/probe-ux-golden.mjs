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

with sync_playwright() as p:
    browser = p.chromium.launch()
    check_viewport(browser, 1280, 800, has_saved=False)
    check_viewport(browser, 390, 844, has_saved=False)
    conv = api("POST", "/api/conversations", {"title": "Golden Check"})
    api("POST", "/api/canvas", {
        "title": "Voice -> Pi Architecture",
        "modality": "diagram",
        "conversationId": conv["id"],
        "content": "flowchart TD\\n  Voice[Browser Voice] -->|16kHz PCM| Pi[Pi Agent]\\n  Pi --> TTS[Kokoro TTS]"
    })
    check_viewport(browser, 1280, 800, has_saved=True)
    check_viewport(browser, 390, 844, has_saved=True)
    browser.close()
print("probe-ux-golden OK (@item-05-008)")
`;

execFileSync("python3", ["-c", PY_SCRIPT], {
  stdio: "inherit",
  env: { ...process.env, KIPINA_URL: BASE, ALICE_TOKEN: TOKEN }
});
