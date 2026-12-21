# 把 tools/hooks/pre-commit 装进 .git/hooks。
# 为什么不直接改 .git/hooks：那里不进版本库，换台机器/重新克隆就没了，
# 门禁会静默消失——这正是 2026-12-21 之前的状态。
$repo = (git rev-parse --show-toplevel).Trim()
Copy-Item "$repo\tools\hooks\pre-commit" "$repo\.git\hooks\pre-commit" -Force
Write-Host "installed: $repo\.git\hooks\pre-commit"
