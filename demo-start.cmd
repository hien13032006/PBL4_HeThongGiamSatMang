@echo off
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0demo-start.ps1" %*
if "%~1"=="" pause
