"""Screenshots and a video of MajorDome on the demo Jenkins (127.0.0.1:8080), for the README."""
import re
import sys
import time

from playwright.sync_api import sync_playwright

B = "http://127.0.0.1:8080/jenkins"
OUT = sys.argv[1]
VIEW = {"width": 1280, "height": 760}


def open_chat(pg):
    pg.click(".majordome-launcher")
    pg.wait_for_selector(".majordome-input", state="visible")


def new_chat(pg):
    btn = pg.get_by_role("button", name=re.compile("^(New chat|New conversation|Nuova chat)$", re.I))
    if btn.count():
        btn.first.click()
        time.sleep(0.5)


def ask(pg, text, typing_delay=35, timeout_s=300):
    pg.click(".majordome-input")
    pg.keyboard.type(text, delay=typing_delay)
    t0 = time.time()
    pg.keyboard.press("Enter")
    # Busy while the send button reads "Stop".
    pg.wait_for_function("() => document.querySelector('.majordome-send').textContent === 'Stop'", timeout=10_000)
    pg.wait_for_function("() => document.querySelector('.majordome-send').textContent !== 'Stop'",
                         timeout=timeout_s * 1000, polling=500)
    return time.time() - t0


def last_reply(pg):
    msgs = pg.query_selector_all(".majordome-msg--assistant")
    return msgs[-1].inner_text() if msgs else ""


def login(b):
    ctx = b.new_context(viewport=VIEW, locale="en-US")
    pg = ctx.new_page()
    pg.goto(B + "/login")
    pg.fill("input[name=j_username]", "alice")
    pg.fill("input[name=j_password]", "demo-only-password")
    pg.press("input[name=j_password]", "Enter")
    pg.wait_for_load_state("networkidle")
    state = ctx.storage_state()
    ctx.close()
    return state


with sync_playwright() as p:
    b = p.chromium.launch()
    STATE = login(b)

    # Warm-up: the model reads the instructions once; not recorded.
    ctx = b.new_context(viewport=VIEW, locale="en-US", storage_state=STATE)
    pg = ctx.new_page()
    pg.goto(B + "/")
    open_chat(pg)
    new_chat(pg)
    print("warm-up", round(ask(pg, "hi", typing_delay=0)), "s:", last_reply(pg)[:120], flush=True)
    new_chat(pg)
    ctx.close()

    # 1. Why did it fail, on the build's page: recorded.
    ctx = b.new_context(viewport=VIEW, locale="en-US", storage_state=STATE, record_video_dir=OUT + "/video", record_video_size=VIEW)
    pg = ctx.new_page()
    pg.goto(B + "/job/payments-service/4/")
    time.sleep(1.5)
    open_chat(pg)
    new_chat(pg)
    time.sleep(0.8)
    secs = ask(pg, "Why did this build fail?")
    time.sleep(3)
    print("diagnose", round(secs), "s:", last_reply(pg)[:400], flush=True)
    pg.screenshot(path=OUT + "/diagnose.png")
    video = pg.video.path()
    ctx.close()
    print("video", video, flush=True)

    # 2. A proposal, then confirmed.
    ctx = b.new_context(viewport=VIEW, locale="en-US", storage_state=STATE)
    pg = ctx.new_page()
    pg.goto(B + "/job/checkout-e2e/")
    open_chat(pg)
    new_chat(pg)
    secs = ask(pg, "paysWithCard in checkout-e2e fails on and off: put it in quarantine for 14 days, I will fix it.")
    print("proposal", round(secs), "s:", last_reply(pg)[:400], flush=True)
    if pg.query_selector(".majordome-proposal"):
        time.sleep(1)
        pg.screenshot(path=OUT + "/proposal.png")
        confirm = pg.locator(".majordome-proposal-buttons button").first
        confirm.click()
        time.sleep(3)
        pg.screenshot(path=OUT + "/proposal-confirmed.png")
        print("confirmed:", pg.inner_text(".majordome-proposal")[:300], flush=True)
    else:
        print("NO PROPOSAL", flush=True)
    ctx.close()

    # 3. How the jobs are doing.
    ctx = b.new_context(viewport={"width": 1280, "height": 900}, locale="en-US", storage_state=STATE)
    pg = ctx.new_page()
    pg.goto(B + "/majordome/health")
    time.sleep(2)
    pg.screenshot(path=OUT + "/health.png", full_page=True)
    ctx.close()
    b.close()
