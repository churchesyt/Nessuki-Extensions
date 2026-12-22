# Prepare a local merge without publishing or executing upstream code.
$ErrorActionPreference = "Stop"
Set-Location -LiteralPath $PSScriptRoot
if (git status --porcelain) { throw "Commit or stash local changes first." }
if ((git remote get-url origin) -notmatch 'churchesyt/Nessuki-Extensions(\.git)?$') { throw "Check origin." }
if ((git remote) -notcontains 'upstream') {
    git remote add upstream https://github.com/yuzono/anime-extensions.git
}
if ((git remote get-url upstream) -ne 'https://github.com/yuzono/anime-extensions.git') { throw "Check upstream." }
git remote set-url --push upstream no_pushing
git fetch --no-tags origin master
if ($LASTEXITCODE) { throw "Origin fetch failed." }
git fetch --no-tags upstream master:refs/remotes/upstream/master
if ($LASTEXITCODE) { throw "Upstream fetch failed." }
$base = git merge-base origin/master upstream/master
if (!$base) { throw "Missing history. Fetch a full clone first." }
if ($base -eq (git rev-parse upstream/master)) { Write-Output "Already synchronized."; return }
git log --oneline "$base..upstream/master"
git switch -c ("sync/yuzono-" + (Get-Date -Format 'yyyyMMdd-HHmmss')) origin/master
if ($LASTEXITCODE) { throw "Cannot create integration branch." }
git merge --no-commit --no-ff upstream/master
if ($LASTEXITCODE -gt 1) { throw "Merge failed." }
git restore --source=HEAD --staged --worktree -- .github/workflows
if ($LASTEXITCODE) { throw "Check workflow files before continuing." }
git status --short
Write-Output "Review changes and conflicts, bump local versions, run tests and commit. No push was made."
