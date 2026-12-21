# -*- coding: utf-8 -*-
import io
import re

s = io.open(r"docs\design\phone-ui.html", encoding="utf-8").read()
css = s[s.index("<style>"):s.index("</style>")]
want = [".swt", ".swtr", ".slw", ".slx", ".ir", ".itm", ".seg", "input[type", "input{"]
seen = set()
for m in re.finditer(r"([^{}]+)\{([^}]*)\}", css):
    sel, body = m.group(1).strip(), m.group(2).strip()
    if any(w in sel for w in want) or "range" in sel:
        key = sel + "|" + body
        if key in seen:
            continue
        seen.add(key)
        line = s[:s.index(sel)].count("\n") + 1 if sel in s else 0
        print(sel, "{", body, "}")
print("\n--- markup of O cell ---")
i = s.index("<!-- O -->")
j = s.index("<!-- P -->", i)
print(s[i:j])
