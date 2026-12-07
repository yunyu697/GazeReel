"""设计稿逐屏渲染：从 GazeReel-界面.html 里截出 1280×720 的 .win 本体，1 像素 = 1 设计像素。

稿子里 `.stage` 是 1920×1080 @(0,0)，`.win` 固定 1280×720 @(320,180)，外面还有工具栏和
背景图。像素级复刻要比的是 `.win` 本身，所以：把舞台锁成 1:1、去掉缩放，1920×1080 整屏截图，
再按 (320,180,1600,900) 裁。这样出来的图和应用 ui-dump 的面板是同一套坐标，可直接叠。

用法：python tools/parity/render_design.py [状态名 ...]
产物：<work>/output/parity/design-<状态>.png
"""
import os
import subprocess
import sys
import tempfile

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
WORK = os.path.dirname(REPO)
SRC = os.path.join(WORK, "output", "design-compare", "GazeReel-界面.html")
OUT = os.path.join(WORK, "output", "parity")
CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"
CROP = (320, 180, 1600, 900)

STATES = [
    ("lib", "sc=lib"),
    ("play", "sc=play"),
    ("set-p0", "sc=set&setp=0"),
    ("set-p1", "sc=set&setp=1"),
    ("set-p2", "sc=set&setp=2"),
    ("set-p3", "sc=set&setp=3"),
    ("filter", "sc=filter"),
    ("fmt", "sc=fmt"),
    ("sub", "sc=sub"),
    ("styl", "sc=styl"),
    ("cab", "sc=cab"),
    ("cab0", "sc=cab&br=cab0"),
    ("msg", "sc=msg"),
    ("fail0", "sc=fail&br=fail0"),
    ("fail1", "sc=fail&br=fail1"),
    ("fail3", "sc=fail&br=fail3"),
    ("refuse", "sc=refuse"),
    ("arm", "sc=arm"),
    ("posture", "sc=posture"),
    ("align", "sc=align"),
    ("buf", "sc=buf"),
    ("tail", "sc=tail"),
    ("wake", "sc=wake"),
    ("hud", "sc=hud"),
    ("hudvol", "sc=hud&br=hudvol"),
]

STYLE = """
html,body{margin:0!important;padding:0!important;overflow:hidden!important}
header.top,.ctrls{display:none!important}
.wrap{max-width:none!important;margin:0!important;padding:0!important}
.stagebox{width:1920px!important;height:1080px!important;aspect-ratio:auto!important;border-radius:0!important}
.stage{transform:none!important}
"""

SCRIPT = """
(function(){
  var q = new URLSearchParams(location.search);
  var set = function(k,v){ if(v!==null && v!=='') document.body.dataset[k]=v; };
  set('sc', q.get('sc'));
  set('br', q.get('br'));
  set('setp', q.get('setp'));
  set('look', q.get('look'));
  set('type', q.get('type'));
})();
"""


def build(path):
    html = open(SRC, encoding="utf-8").read()
    inject = '<style id="parity">' + STYLE + "</style>" + "<script>" + SCRIPT + "</script>"
    html = html.replace("</body>", inject + "\n</body>", 1)
    open(path, "w", encoding="utf-8").write(html)


def shot(url, raw_png):
    cmd = [
        CHROME,
        "--headless=new",
        "--disable-gpu",
        "--hide-scrollbars",
        "--allow-file-access-from-files",
        "--force-device-scale-factor=1",
        "--window-size=1920,1080",
        "--virtual-time-budget=6000",
        "--screenshot=" + raw_png,
        url,
    ]
    subprocess.run(cmd, check=False, capture_output=True)


def main():
    wanted = set(sys.argv[1:])
    os.makedirs(OUT, exist_ok=True)
    tmp = tempfile.mkdtemp(prefix="gr-parity-")
    page = os.path.join(tmp, "render.html")
    build(page)
    raw = os.path.join(tmp, "raw.png")
    made = total = 0
    for name, query in STATES:
        if wanted and name not in wanted:
            continue
        total += 1
        shot("file:///" + page.replace("\\", "/") + "?" + query, raw)
        dst = os.path.join(OUT, "design-%s.png" % name)
        try:
            im = Image.open(raw).convert("RGB")
            if im.size != (1920, 1080):
                im = im.resize((1920, 1080), Image.LANCZOS)
            im.crop(CROP).save(dst)
            print("  ok   %-8s %s" % (name, dst))
            made += 1
        except Exception as e:  # noqa: BLE001
            print("  FAIL %-8s %s" % (name, e))
    print("完成 %d / %d" % (made, total))


if __name__ == "__main__":
    main()
