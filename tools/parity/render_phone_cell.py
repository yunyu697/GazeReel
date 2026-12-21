# -*- coding: utf-8 -*-
"""渲染稿里任意 cell。用法：
   python render_cell.py <锚点起> <锚点止> <出图名> <宽> <高> [dark|light]
   加 light 时给 .scr 追加 light 类，出浅色档。
"""
import io, os, re, subprocess, sys

SRC = 'docs/design/phone-ui.html'
OUT = 'output/shots'
start, end, name, w, h = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), int(sys.argv[5])
theme = sys.argv[6] if len(sys.argv) > 6 else 'dark'

html = io.open(SRC, encoding='utf-8').read()
style = re.search(r'<style>(.*?)</style>', html, re.S).group(1)
i = html.index(start)
j = html.index(end, i)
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
p = os.path.join(OUT, '_cell.html')
io.open(p, 'w', encoding='utf-8').write(page)
png = os.path.abspath(os.path.join(OUT, name))
subprocess.run([r'C:\Program Files\Google\Chrome\Application\chrome.exe',
                '--headless=new', '--disable-gpu', '--hide-scrollbars',
                '--force-device-scale-factor=2', '--window-size=%d,%d' % (w, h),
                '--screenshot=' + png,
                'file:///' + os.path.abspath(p).replace('\\', '/')], capture_output=True)
print(png, os.path.getsize(png) if os.path.exists(png) else 'MISSING')
