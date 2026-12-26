# -*- coding: utf-8 -*-
"""渲染稿里任意 cell。用法：
   python render_cell.py <锚点起> <锚点止> <出图名> <宽> <高> [dark|light]
   加 light 时给 .scr 追加 light 类，出浅色档。

锚点可以带 `#n` 取第 n 次出现：稿里 `<!-- X -->` 用了两次（「T2 横屏设置」与
「X 更新·镜像展开」），按首现定位会把横屏设置渲染成更新页那张。见 `find()`。
"""
import io, os, re, subprocess, sys

SRC = 'docs/design/phone-ui.html'
OUT = 'output/shots'
start, end, name, w, h = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), int(sys.argv[5])
theme = sys.argv[6] if len(sys.argv) > 6 else 'dark'


def find(hay, token, start=0):
    """`X` 取首现；`X#2` 取第二次出现。找不到就抛 ValueError（不静默落到别的屏）。"""
    nth = 1
    if '#' in token:
        token, n = token.split('#', 1)
        nth = int(n)
    i = start - 1
    for _ in range(nth):
        i = hay.index(token, i + 1)
    return i

html = io.open(SRC, encoding='utf-8').read()
style = re.search(r'<style>(.*?)</style>', html, re.S).group(1)
i = find(html, start)
j = find(html, end, i + 1)
chunk = html[i:j]
a = chunk.index('<div class="scr')
b = chunk.index('<div class="cap"')
scr = chunk[a:b].rstrip()

if theme == 'light':
    scr = scr.replace('<div class="scr"', '<div class="scr light"', 1)
    scr = scr.replace('<div class="scr land"', '<div class="scr land light"', 1)

page = """<!doctype html><html><head><meta charset="utf-8"><style>__S__</style>
<style>html,body{margin:0;background:#0B1420}#w{padding:24px;display:inline-block}</style></head>
<body><div id="w">__C__</div></body></html>"""
page = page.replace('__S__', style).replace('__C__', scr)
# 临时页按出图名分开：`_cell.html` 共用一个文件时，两条渲染并行（比如 refresh 正在
# 出 25 张、另一边手动核一张）会互相覆盖，Chrome 截到别人的页面——图上文件名是 A、
# 内容是 B，而门禁只比哈希，串了照样绿。2026-12-26 就这么串过一张更新页。
p = os.path.join(OUT, '_cell_%s.html' % os.path.splitext(name)[0])
io.open(p, 'w', encoding='utf-8').write(page)
png = os.path.abspath(os.path.join(OUT, name))
subprocess.run([r'C:\Program Files\Google\Chrome\Application\chrome.exe',
                '--headless=new', '--disable-gpu', '--hide-scrollbars',
                '--force-device-scale-factor=2', '--window-size=%d,%d' % (w, h),
                '--screenshot=' + png,
                'file:///' + os.path.abspath(p).replace('\\', '/')], capture_output=True)
print(png, os.path.getsize(png) if os.path.exists(png) else 'MISSING')
if os.path.exists(p):                 # 临时页不留在 output/（每张一份，不删会攒成垃圾）
    os.remove(p)
