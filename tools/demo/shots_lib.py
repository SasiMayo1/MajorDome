"""Screenshots and a video of MajorDome on the demo Jenkins (127.0.0.1:8080), for the README."""
import re
import sys
import time

from playwright.sync_api import sync_playwright

B = "http://127.0.0.1:8080/jenkins"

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
