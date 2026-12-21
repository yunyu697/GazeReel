# -*- coding: utf-8 -*-
import io
import re

s = io.open(r"docs\design\phone-ui.html", encoding="utf-8").read()
css = s[s.index("<style>"):s.index("</style>")]
print("--- rules mentioning .sw (not .swt) ---")
for m in re.finditer(r"([^{}]+)\{([^}]*)\}", css):
    sel, body = m.group(1).strip(), m.group(2).strip()
    if re.search(r"\.sw(?!t)", sel):
        print(sel, "{", body, "}")
print("\n--- 各 cell 里 .sw / .swt 出现次数 ---")
import collections
cells = re.split(r"<!-- ", s)
for c in cells:
    tag = c.split(" ", 1)[0]
    if not re.match(r"^[A-Z]{1,2}$", tag):
        continue
    if 'class="scr' not in c:
        continue
    n_sw = len(re.findall(r'class="sw[ "]', c))
    n_swt = len(re.findall(r'class="swt[ "]', c))
    if n_sw or n_swt:
        print(f"{tag:3s} .sw={n_sw}  .swt={n_swt}")
