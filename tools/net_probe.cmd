@echo off
curl -s -m 15 -o NUL -w "play204: %%{http_code} %%{time_total}s\N" https://play.googleapis.com/generate_204
curl -s -m 15 -o NUL -w "fdfe:    %%{http_code}\N" https://play.googleapis.com/fdfe/homeV2
curl -s -m 15 -o NUL -w "clients: %%{http_code}\N" https://android.clients.google.com/
curl -s -m 15 -o NUL -w "gstatic: %%{http_code}\N" https://www.gstatic.com/generate_204
