@echo off
setlocal EnableExtensions
title NITRO PANEL
cd /d "%~dp0"

echo.
echo   NITRO PANEL - PC monitor ^& game tuner
echo   ------------------------------------
echo.

rem ---- Locate Python 3.10+ (prefer the official "py" launcher) ----
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY (
  where python >nul 2>nul && set "PY=python"
)
if not defined PY goto :nopython
%PY% -c "import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul
if errorlevel 1 goto :nopython

rem ---- First run: private virtual environment inside this folder ----
if not exist ".venv\Scripts\python.exe" (
  echo   First run: creating a private Python environment in .venv ...
  %PY% -m venv .venv
  if errorlevel 1 (
    echo   Could not create the virtual environment.
    pause
    exit /b 1
  )
)
set "VPY=%~dp0.venv\Scripts\python.exe"

rem ---- Install / update dependencies when requirements.txt changes ----
set "NEED_INSTALL="
if not exist ".venv\requirements.installed" set "NEED_INSTALL=1"
if not defined NEED_INSTALL (
  fc /b requirements.txt ".venv\requirements.installed" >nul 2>nul || set "NEED_INSTALL=1"
)
if defined NEED_INSTALL (
  echo   Installing dependencies ^(FastAPI, uvicorn, psutil, nvidia-ml-py^) ...
  "%VPY%" -m pip install --disable-pip-version-check -q -r requirements.txt
  if errorlevel 1 (
    echo.
    echo   Dependency installation failed. Check your internet connection and try again.
    pause
    exit /b 1
  )
  copy /y requirements.txt ".venv\requirements.installed" >nul
)

rem ---- Run ----
"%VPY%" -m backend.main %*
if errorlevel 1 (
  echo.
  echo   NITRO PANEL stopped with an error. See the log in %%LOCALAPPDATA%%\NitroPanel\nitro-panel.log
  pause
)
exit /b 0

:nopython
echo   Python 3.10 or newer was not found.
echo.
echo   1. Install it from https://www.python.org/downloads/windows/
echo      (tick "Add python.exe to PATH" during setup)
echo   2. Run start.bat again.
echo.
start "" "https://www.python.org/downloads/windows/"
pause
exit /b 1
