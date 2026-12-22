@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0add-agent.ps1" %*
if "%~1"=="" pause
