@echo off
rem Windows 双击/命令行包装：自动递增版本号并打包推送 Docker 镜像
setlocal
cd /d "%~dp0\.."
where bash >nul 2>nul
if %errorlevel%==0 (
  bash scripts/docker-release.sh %*
) else (
  echo 未找到 bash，请安装 Git for Windows 后在 Git Bash 中运行 bash scripts/docker-release.sh
  exit /b 1
)
