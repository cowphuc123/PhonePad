@echo off
chcp 65001 >nul
cd /d "%~dp0"
python -c "import aiohttp, customtkinter" 2>nul || python -m pip install aiohttp customtkinter
python server.py %*
pause
