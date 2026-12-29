"""Retake only the proposal screenshot, after clearing the demo quarantine."""
import sys
import time

from playwright.sync_api import sync_playwright

import shots_lib as s

OUT = sys.argv[1]

with sync_playwright() as p:
    b = p.chromium.launch()
    state = s.login(b)
    ctx = b.new_context(viewport=s.VIEW, locale="en-US", storage_state=state)
    pg = ctx.new_page()
    pg.goto(s.B + "/script")
    pg.wait_for_selector(".CodeMirror")
    pg.evaluate("document.querySelector('.CodeMirror').CodeMirror.setValue("
                "'io.jenkins.plugins.majordome.memory.Quarantine.get().clear(); println \"cleared\"')")
    pg.click("button[name=Submit], #script-console-submit, button:has-text('Run')")
    time.sleep(2)
    print("console:", pg.inner_text("pre")[-200:] if pg.query_selector("pre") else "?", flush=True)
    pg.goto(s.B + "/job/checkout-e2e/")
    s.open_chat(pg)
    s.new_chat(pg)
    secs = s.ask(pg, "paysWithCard in checkout-e2e fails on and off because the card sandbox times out. "
                     "Put it in quarantine for 14 days, I will fix it.")
    print("proposal", round(secs), "s:", s.last_reply(pg)[:400], flush=True)
    if pg.query_selector(".majordome-proposal"):
        time.sleep(1)
        pg.screenshot(path=OUT + "/proposal.png")
        pg.locator(".majordome-proposal-buttons button").first.click()
        time.sleep(3)
        print("confirmed:", pg.inner_text(".majordome-proposal")[:300], flush=True)
    else:
        print("NO PROPOSAL", flush=True)
    pg.goto(s.B + "/majordome/health")
    time.sleep(2)
    pg.set_viewport_size({"width": 1280, "height": 900})
    pg.screenshot(path=OUT + "/health.png", full_page=True)
    ctx.close()
    b.close()
