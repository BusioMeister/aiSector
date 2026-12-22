@echo off
setlocal
cd /d "%~dp0"
where python.exe >nul 2>nul
if errorlevel 1 (
    echo Potrzebny jest Python 3 dostepny w PATH.
    pause
    exit /b 1
)
python.exe -X utf8 -u tools\runtime\lastplay_panel.py
set "lastplay_exit=%errorlevel%"
if not "%lastplay_exit%"=="0" pause
exit /b %lastplay_exit%
