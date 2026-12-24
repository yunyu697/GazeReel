# 把 .git/hooks/pre-commit 装成一个「转发 shim」，不是复制。
#
# 为什么不再复制：2026-12-21 这脚本是 Copy-Item 一份快照过去，之后真身
# （tools/hooks/pre-commit）补了两道门禁的 sys.exit(1)，副本还停在 20:09 那版——
# 结果九屏门禁红着照样提交成功，打印的「提交被拒」只是句空话。
# 复制式安装必然漂移；shim 每次都转发到真身，改了立即生效。
$repo = (git rev-parse --show-toplevel).Trim()
$shim = @'
#!/bin/sh
# 转发到 tools/hooks/pre-commit（唯一真相源）。不要往这里复制文件。
exec python "$(git rev-parse --show-toplevel)/tools/hooks/pre-commit" "$@"
'@
$shim = $shim -replace "`r`n", "`n"
$hook = Join-Path $repo ".git/hooks/pre-commit"
[IO.File]::WriteAllText($hook, $shim, (New-Object System.Text.UTF8Encoding($false)))
& "C:\Program Files\Git\bin\bash.exe" -lc "chmod +x '$($hook -replace '\\','/')'"
Write-Host "installed shim: $hook -> tools/hooks/pre-commit"
