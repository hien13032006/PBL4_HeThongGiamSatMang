<#
  Tắt hệ thống demo đã bật bằng demo-start: dừng Server (theo PID đã lưu) và các Agent Docker.
  Dữ liệu trong MySQL được giữ nguyên.
#>
param([switch]$KeepServer)

[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$AgentDir = $PSScriptRoot
$PidFile = Join-Path $env:TEMP "pbl4-demo\server.pid"

Write-Host "`n==> Tắt Agent Docker" -ForegroundColor Cyan
docker compose -f (Join-Path $AgentDir "docker-compose.yml") -f (Join-Path $AgentDir "docker-compose.demo.yml") --profile scenario stop
Write-Host "    Đã tắt các Agent." -ForegroundColor Green

if (-not $KeepServer) {
    Write-Host "`n==> Tắt Server" -ForegroundColor Cyan
    $serverPid = if (Test-Path $PidFile) { Get-Content $PidFile | Select-Object -First 1 } else { $null }
    $proc = if ($serverPid) { Get-Process -Id $serverPid -ErrorAction SilentlyContinue } else { $null }
    if ($proc -and $proc.ProcessName -eq "java") {
        Stop-Process -Id $proc.Id -Force
        Remove-Item $PidFile -ErrorAction SilentlyContinue
        Write-Host "    Đã tắt Server (PID $serverPid)." -ForegroundColor Green
    } else {
        Write-Host "    Không thấy Server do demo-start bật (có thể đã tắt, hoặc được chạy bằng cách khác)." -ForegroundColor Yellow
    }
}
