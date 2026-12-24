@echo off
rem One-time: makes this folder a git repo linked to GitHub (DrakeEldridge/HytaleFlashlightMod) with a first commit.
rem It doesn't push: run "git push -u origin main" yourself when you're happy with it.
setlocal
cd /d "%~dp0"
where git >nul 2>nul || ( echo git not found. Install Git for Windows first. & pause & exit /b 1 )
if exist .git (
  echo This folder is already a git repo. Nothing to do.
  pause & exit /b 0
)
git init -b main
git remote add origin https://github.com/DrakeEldridge/HytaleFlashlightMod.git
git add -A
git commit -m "Flashlight 0.1.7: its own mod (out of SubGrid), off by default, lights chunk grids"
echo.
echo Done. To upload:  git push -u origin main
echo (If GitHub says the repo already has commits, e.g. a README made on the website, run
echo  "git pull origin main --allow-unrelated-histories" first, then push.)
pause
