@echo off
setlocal enabledelayedexpansion
for /f "usebackq delims=" %%i in (`powershell -NoProfile -Command "(Resolve-DnsName www.gstatic.com -Type A -ErrorAction SilentlyContinue).IPAddress"`) do (
  echo -- gstatic %%i
  curl -s -m 8 -o NUL -w "   play: %%{http_code} %%{time_total}s\N" --resolve play.googleapis.com:443:%%i https://play.googleapis.com/generate_204
)
echo -- direct resolve
powershell -NoProfile -Command "Resolve-DnsName play.googleapis.com -Type A -ErrorAction SilentlyContinue | Select-Object -First 4 IPAddress"
