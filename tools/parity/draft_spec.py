# -*- coding: utf-8 -*-
"""从设计稿里「量」出九屏规格：用 Chrome 的布局引擎算，不靠像素猜。

为什么不再做像素探测
--------------------
`phone_bands.py` / `phone_cards.py` 都在同一处失败：按颜色扫横向色带，测到的是「行」，
一张含分隔线的卡会被切成若干段，合并阈值怎么调都能找到反例（2026-12-21 连栽三次）。
布局数值本来就在浏览器里，直接问它拿：CDP 连上 headless Chrome，`getBoundingClientRect()`
给出的是小数级的 CSS px，含 border/padding/margin，零噪声。

产出 `docs/design/phone-spec.json`：
    { "cells": [ {"idx":0,"tag":"K","title":"设置","nav":{...},"cards":[{...,"rows":[...]}], "foot":{...}} ] }

用法
----
    python tools/parity/draft_spec.py            # 写回 docs/design/phone-spec.json
    python tools/parity/draft_spec.py --show     # 只打印每屏 cell 概要（对 idx↔tag）
"""
import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request

import websocket

CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"
SRC = os.path.abspath(r"docs\design\phone-ui.html")
OUT = os.path.abspath(r"docs\design\phone-spec.json")
PORT = 9333

MEASURE = r"""
(() => {
  const R = e => { const r = e.getBoundingClientRect();
    return {t:+r.top.toFixed(2), h:+r.height.toFixed(2), x:+r.left.toFixed(2), w:+r.width.toFixed(2)}; };
  const cells = [...document.querySelectorAll('.cell')];
  return cells.map((c, i) => {
    const scr = c.querySelector('.scr');
    if (!scr) return {idx:i, skip:true};
    const em = c.querySelector('.cap .n em');
    const nm = c.querySelector('.cap .n');
    const nav = scr.querySelector('.nav');
    const body = scr.querySelector('.body');
    const foot = scr.querySelector('.foot');
    const cards = [...body.children].filter(e => e.classList.contains('grp')
        || e.classList.contains('logbox') || e.classList.contains('card'));
    return {
      idx: i,
      tag: em ? em.textContent.trim() : '',
      title: nav ? (nav.querySelector('.ttl') || {}).textContent : '',
      cap: nm ? nm.textContent.trim() : '',
      scr: R(scr),
      nav: nav ? R(nav) : null,
      hrs: [...scr.querySelectorAll('.hr')].map(R),
      body: body ? R(body) : null,
      foot: foot ? Object.assign(R(foot), {
          btns: [...foot.querySelectorAll('.btn')].map(b => Object.assign(R(b), {txt: b.textContent.trim()}))
      }) : null,
      cards: cards.map(g => ({
        cls: g.className,
        ...R(g),
        rows: [...g.children].filter(e => e.classList.contains('r') || e.classList.contains('itm')
              || e.classList.contains('stp') || e.classList.contains('note')).map(e => ({
                  cls: e.className, ...R(e)
              })),
        kids: [...g.children].map(e => ({cls: e.className, ...R(e)}))
      }))
    };
  });
})()
"""


CONTROLS = r"""
(() => {
  const num = v => (v && v !== 'auto') ? parseFloat(v) : null;
  const sw = document.querySelector('.sw');
  const knob = sw ? getComputedStyle(sw, '::after') : null;
  const slw = document.querySelector('.slw');
  const slwb = document.querySelector('.slw b');
  const r = sw ? sw.getBoundingClientRect() : null;
  return {
    sw: r ? {w: +r.width.toFixed(2), h: +r.height.toFixed(2)} : null,
    knob: knob ? {size: num(knob.width), inset: num(knob.right), top: num(knob.top)} : null,
    thumb: (slw && slwb) ? {track: num(getComputedStyle(slw).height),
                            size: num(getComputedStyle(slwb).width)} : null
  };
})()
"""


def cdp(url):
    prof = tempfile.mkdtemp(prefix="gcdp_")
    proc = subprocess.Popen([CHROME, "--headless=new", "--disable-gpu", "--no-sandbox",
                             "--remote-debugging-port=%d" % PORT, "--user-data-dir=" + prof,
                             "--force-device-scale-factor=1", "--window-size=974,2400",
                             "--hide-scrollbars", "about:blank"],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(150):
            try:
                urllib.request.urlopen("http://127.0.0.1:%d/json/version" % PORT, timeout=1)
                break
            except Exception:
                time.sleep(0.2)
        req = urllib.request.Request(
            "http://127.0.0.1:%d/json/new?%s" % (PORT, urllib.parse.quote(url, safe="")),
            method="PUT")
        tab = json.loads(urllib.request.urlopen(req, timeout=10).read())
        ws = websocket.create_connection(tab["webSocketDebuggerUrl"], timeout=30)
        mid = [0]

        def send(method, params=None):
            mid[0] += 1
            ws.send(json.dumps({"id": mid[0], "method": method, "params": params or {}}))
            while True:
                msg = json.loads(ws.recv())
                if msg.get("id") == mid[0]:
                    return msg

        send("Page.enable")
        for _ in range(150):
            st = send("Runtime.evaluate", {"expression": "document.readyState",
                                           "returnByValue": True})
            if st["result"]["result"].get("value") == "complete":
                break
            time.sleep(0.2)
        time.sleep(0.5)
        res = send("Runtime.evaluate", {"expression": MEASURE, "returnByValue": True})
        ctl = send("Runtime.evaluate", {"expression": CONTROLS, "returnByValue": True})
        ws.close()
        return res["result"]["result"]["value"], ctl["result"]["result"]["value"]
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=10)
        except Exception:
            proc.kill()
        shutil.rmtree(prof, ignore_errors=True)


def main():
    cells, controls = cdp("file:///" + SRC.replace("\\", "/"))
    # 量尺要能自证「量的是哪一版稿」。2026-12-24：spec 停在 12-21，稿在 12-23 把说明
    # 折成一行、12-24 又去掉瞳距说明的双重内距，尺子没跟——于是三屏卡高集体假红 19dp。
    # 把稿的 sha256 写进 spec，check_phone_spec 每次先比一次：稿变了而尺子没重出就红。
    with open(SRC, "rb") as f:
        draft_sha = hashlib.sha256(f.read()).hexdigest()
    io.open(OUT, "w", encoding="utf-8", newline="\n").write(
        json.dumps({"source": "docs/design/phone-ui.html", "draft_sha256": draft_sha,
                    "controls": controls, "cells": cells},
                   ensure_ascii=False, indent=1))
    for c in cells:
        if c.get("skip"):
            continue
        print("idx=%-2d tag=%-3s cards=%d cap=%s" % (
            c["idx"], c["tag"], len(c["cards"]), c.get("cap", "")[:22]))
    print("\n-> %s" % OUT)
    return 0


if __name__ == "__main__":
    sys.exit(main())
