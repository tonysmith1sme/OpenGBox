@echo off
setlocal enabledelayedexpansion
rem try every IPv4 of a reachable google host as front for play.googleapis.com
for /f "usebackq delims=" %%i in (`powershell -NoProfile -Command "(Resolve-DnsName android.clients.google.com -Type A -ErrorAction SilentlyContinue).IPAddress"`) do (
  echo -- try %%i
  curl -s -m 8 -o NUL -w "  %%{http_code} %%{time_total}s\N" --resolve play.googleapis.com:443:%%i https://play.googleapis.com/generate_204
)
