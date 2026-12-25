@echo off
setlocal
cd /d "%~dp0"
where python.exe >nul 2>nul
if errorlevel 1 (
    echo Potrzebny jest Python 3 dostepny w PATH.
    pause
    exit /b 1
)
set "LASTPLAY_RUN_DIRECTORY=%~dp0..\run\lastplay-no-redis"
set "LASTPLAY_INPUT_DIRECTORY=%~dp0..\run\lastplay-offline\inputs"
set "LASTPLAY_PUBLIC_PROXY=1"
python.exe -X utf8 -u tools\runtime\lastplay_panel.py
set "lastplay_exit=%errorlevel%"
if not "%lastplay_exit%"=="0" pause
exit /b %lastplay_exit%
