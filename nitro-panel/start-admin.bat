@echo off
rem Starts NITRO PANEL with administrator rights.
rem Only needed to SAVE NVIDIA driver settings on systems where Windows requires elevation for that.
rem Monitoring and all other features work from the normal start.bat.
cd /d "%~dp0"
net session >nul 2>&1
if %errorlevel% == 0 (
  call "%~dp0start.bat" %*
  exit /b
)
powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath '%~dp0start.bat' -WorkingDirectory '%~dp0' -Verb RunAs"
