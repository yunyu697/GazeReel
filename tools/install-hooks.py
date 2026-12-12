#!/usr/bin/env python
"""把 tools/hooks/ 装进 .git/hooks —— 每台机器 clone 后跑一次即可。

hooks 本身不在版本库里（.git 不提交），所以必须有这个安装脚本，
否则"门禁"只是我本机的私货，换台机器就失效。
"""
import os
import shutil
import stat
import subprocess

root = subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip()
src = os.path.join(root, "tools", "hooks")
dst = os.path.join(root, ".git", "hooks")
os.makedirs(dst, exist_ok=True)

for name in os.listdir(src):
    s, d = os.path.join(src, name), os.path.join(dst, name)
    shutil.copyfile(s, d)
    os.chmod(d, os.stat(d).st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    print("装好 %s -> %s" % (name, d))

print("\n验证：cd 仓库根 && python tools/check_ui_edges.py")
