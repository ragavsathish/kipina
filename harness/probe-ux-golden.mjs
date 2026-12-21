#!/usr/bin/env node
// Automated AWP Voice + MCP App visual golden gate (@item-05-008).
// Uses Python Playwright (installed on devbox/CI) to assert above-the-fold fit,
// borderless idle MCP App serenity, single-tier dock, and zero clipping at 1280x800 & 390x844.
import { execFileSync } from "node:child_process";

const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const TOKEN = process.env.ALICE_TOKEN || "alice-token";

const PY_SCRIPT = `
import json, os, sys, urllib.request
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

def check_viewport(browser, w, h, expect_idle):
    ctx = browser.new_context(viewport={"width": w, "height": h}, extra_http_headers={"Tailscale-User-Login": "alice"})
    ctx.add_init_script('localStorage.setItem("kipina_theme","light");document.documentElement.setAttribute("data-theme","light");')
    page = ctx.new_page()
    page.route("https://fonts.googleapis.com/**", lambda r: r.abort())
    page.route("https://fonts.gstatic.com/**", lambda r: r.abort())
    page.goto(f"{BASE}/", wait_until="domcontentloaded")
    page.wait_for_timeout(850)

    metrics = page.evaluate("""() => {
        const hdr = document.querySelector(".app-header");
        const dock = document.querySelector(".voice-dock");
        const navLinks = [...document.querySelectorAll(".header-actions a, .header-actions button[aria-label]")].filter(e => !e.hasAttribute("data-theme-toggle"));
        const clipped = navLinks.filter(e => e.getBoundingClientRect().right > window.innerWidth + 1).length;
        const act = document.getElementById("voiceActivity");
        const actVisible = act ? (getComputedStyle(act).display !== "none" && !act.hidden) : false;
        const sel = document.getElementById("inputFilterSelect");
        const selInDetails = Boolean(sel && sel.closest("details"));
        const selInDock = Boolean(sel && sel.closest(".voice-dock"));
        const iframe = document.querySelector("#voiceMcpHost iframe");
        return {
            overflow: document.documentElement.scrollWidth - window.innerWidth,
            hdrH: hdr ? hdr.getBoundingClientRect().height : 0,
            dockBottom: dock ? dock.getBoundingClientRect().bottom : 9999,
            clipped,
            actVisible,
            selInDetails,
            selInDock,
            hasIframe: Boolean(iframe),
            sandbox: iframe ? iframe.getAttribute("sandbox") : null,
            hasBadge: document.body.innerText.includes("MCP APP")
        };
    }""")

    assert metrics["overflow"] <= 0, f"{w}x{h} horizontal overflow: {metrics['overflow']}"
    assert metrics["clipped"] == 0, f"{w}x{h} clipped nav items: {metrics['clipped']}"
    assert metrics["hdrH"] <= (68 if w >= 780 else 60), f"{w}x{h} header too tall: {metrics['hdrH']}"
    assert metrics["hasIframe"] and metrics["sandbox"] == "allow-scripts", f"{w}x{h} missing sandboxed MCP App iframe"
    assert metrics["hasBadge"], f"{w}x{h} missing MCP APP badge"
    assert metrics["selInDetails"] and not metrics["selInDock"], f"{w}x{h} filter select must be inside collapsible details, not idle dock"

    frame = page.frame_locator("#voiceMcpHost iframe")
    frame_info = frame.locator("body").evaluate("""() => {
        const util = document.querySelector(".util-bar");
        const src = document.querySelector(".source-toggle");
        const svg = document.querySelector("svg");
        const utilVis = util ? (!util.hidden && getComputedStyle(util).display !== "none") : false;
        const srcVis = src ? (!src.hidden && getComputedStyle(src).display !== "none") : false;
        return {
            origin: window.origin,
            utilVis,
            srcVis,
            hasSvg: Boolean(svg),
            svgText: svg ? svg.textContent : ""
        };
    }""")
    assert frame_info["origin"] == "null", f"{w}x{h} iframe origin must be opaque null, got {frame_info['origin']}"
    assert frame_info["hasSvg"], f"{w}x{h} missing rendered SVG inside MCP App"

    if expect_idle:
        assert metrics["dockBottom"] <= h + 2, f"{w}x{h} idle voice dock clipped below fold: {metrics['dockBottom']} > {h}"
        assert not metrics["actVisible"], f"{w}x{h} idle #voiceActivity must be hidden until listening starts"
        assert not frame_info["utilVis"], f"{w}x{h} idle MCP App must hide .util-bar"
        assert not frame_info["srcVis"], f"{w}x{h} idle MCP App must hide .source-toggle"
        assert "Waiting for response" in frame_info["svgText"], f"{w}x{h} idle SVG missing default flow"
    else:
        assert frame_info["utilVis"], f"{w}x{h} saved MCP App must show compact .util-bar"
        assert frame_info["srcVis"], f"{w}x{h} saved MCP App must show collapsed .source-toggle"
        assert "flowchart" not in frame_info["svgText"], f"{w}x{h} directive leaked into SVG"

    ctx.close()

with sync_playwright() as p:
    browser = p.chromium.launch()
    check_viewport(browser, 1280, 800, expect_idle=True)
    check_viewport(browser, 390, 844, expect_idle=True)
    conv = api("POST", "/api/conversations", {"title": "Golden Check"})
    api("POST", "/api/canvas", {
        "title": "Voice -> Pi Architecture",
        "modality": "diagram",
        "conversationId": conv["id"],
        "content": "flowchart TD\\n  Voice[Browser Voice] -->|16kHz PCM| Pi[Pi Agent]\\n  Pi --> TTS[Kokoro TTS]"
    })
    check_viewport(browser, 1280, 800, expect_idle=False)
    check_viewport(browser, 390, 844, expect_idle=False)
    browser.close()
print("probe-ux-golden OK (@item-05-008)")
`;

execFileSync("python3", ["-c", PY_SCRIPT], {
  stdio: "inherit",
  env: { ...process.env, KIPINA_URL: BASE, ALICE_TOKEN: TOKEN }
});
