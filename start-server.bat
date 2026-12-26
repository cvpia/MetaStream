@echo off
cd /d "%~dp0"

rem If MetaStream is already listening on 8080, do not start a second instance.
powershell -NoProfile -Command "try { $null = Invoke-WebRequest -Uri 'http://127.0.0.1:8080/api/auth/status' -TimeoutSec 2 -UseBasicParsing; exit 0 } catch { exit 1 }"
if %errorlevel%==0 (
  echo MetaStream is already running at http://localhost:8080
  pause
  exit /b 0
)

rem 115 CDN rejects proxy requests; clear proxy vars for ffmpeg/meta.exe.
set "HTTP_PROXY="
set "HTTPS_PROXY="
set "ALL_PROXY="
set "http_proxy="
set "https_proxy="
set "all_proxy="

echo Starting MetaStream at http://localhost:8080 ...
echo Keep this window open while watching. Close this window to stop the server.
"%~dp0meta.exe" -addr :8080 -data "%~dp0data"
pause
