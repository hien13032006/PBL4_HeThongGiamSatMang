<#
  Bật toàn bộ hệ thống demo bằng một lệnh: MySQL (kiểm tra) -> Server Spring Boot -> các Agent Docker -> mở trình duyệt.

  Cách chạy:   demo-start.cmd                 (nhấp đúp, hoặc gõ trong terminal)
               demo-start.cmd -Light          (chỉ 10 Agent, cho máy yếu)
               demo-start.cmd -Build          (build lại Server trước khi chạy)
               demo-start.cmd -Token <token>  (đăng ký Agent vào tài khoản có token này)
  Tắt:         demo-stop.cmd
#>
param(
    [string]$Token = "",
    [switch]$Light,
    [switch]$Build,
    [switch]$NoBrowser,
    [string]$ServerDir = (Join-Path $PSScriptRoot "..\PBL4_server")
)

$ErrorActionPreference = "Continue"   # lỗi được kiểm tra thủ công qua $LASTEXITCODE
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$AgentDir = $PSScriptRoot
$ServerDir = [System.IO.Path]::GetFullPath($ServerDir)
$StateDir = Join-Path $env:TEMP "pbl4-demo"
$PidFile = Join-Path $StateDir "server.pid"
$LogFile = Join-Path $StateDir "server.log"
$Url = "http://localhost:8080"
$Compose = @("-f", (Join-Path $AgentDir "docker-compose.yml"), "-f", (Join-Path $AgentDir "docker-compose.demo.yml"))

$NormalAgents = @("ubuntu-srv-01","ubuntu-srv-02","ubuntu-srv-03","ubuntu-srv-04","ubuntu-srv-05","ubuntu-srv-06",
                  "debian-srv-01","debian-srv-02","debian-srv-03",
                  "rocky-srv-01","rocky-srv-02","rocky-srv-03","rocky-srv-04","alma-srv-01","alma-srv-02")
$ScenarioAgents = @("sc-overload","sc-upload","sc-lag","sc-loss","demo-high-pps","demo-packet-loss","demo-latency")
if ($Light) { $NormalAgents = @("ubuntu-srv-01","debian-srv-01","rocky-srv-01") }
$Agents = $NormalAgents + $ScenarioAgents

function Step($msg) { Write-Host "`n==> $msg" -ForegroundColor Cyan }
function Ok($msg)   { Write-Host "    $msg" -ForegroundColor Green }
function Warn($msg) { Write-Host "    $msg" -ForegroundColor Yellow }
function Fail($msg) { Write-Host "    $msg" -ForegroundColor Red; exit 1 }

function Test-Server {
    try { Invoke-WebRequest "$Url/login.html" -UseBasicParsing -TimeoutSec 2 | Out-Null; return $true } catch { return $false }
}

New-Item -ItemType Directory -Force $StateDir | Out-Null

# ---------------------------------------------------------------- 1. Kiểm tra môi trường
Step "Kiểm tra môi trường"
$mysql = Get-Service -Name "MySQL*" -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $mysql) { Warn "Không thấy dịch vụ MySQL trên Windows - hãy chắc chắn MySQL đang chạy." }
elseif ($mysql.Status -ne "Running") { Fail "Dịch vụ $($mysql.Name) đang tắt. Bật MySQL rồi chạy lại (services.msc hoặc 'net start $($mysql.Name)' với quyền Administrator)." }
else { Ok "MySQL: $($mysql.Name) đang chạy" }

docker info *> $null
if ($LASTEXITCODE -ne 0) { Fail "Docker chưa chạy. Mở Docker Desktop, đợi biểu tượng chuyển xanh rồi chạy lại." }
Ok "Docker: đang chạy"

# Tìm Java 21 (Spring Boot 3 cần Java 17+)
$java = $null
foreach ($jdk in @($env:JAVA_HOME) + (Get-ChildItem "C:\Program Files\Java" -Directory -Filter "jdk-2*" -ErrorAction SilentlyContinue |
         Sort-Object Name -Descending | ForEach-Object FullName)) {
    if ($jdk -and (Test-Path (Join-Path $jdk "bin\java.exe"))) {
        $ver = & cmd /c "`"$(Join-Path $jdk 'bin\java.exe')`" -version 2>&1" | Select-Object -First 1
        if ($ver -match '"(\d+)') { if ([int]$Matches[1] -ge 17) { $java = $jdk; break } }
    }
}
if (-not $java) { Fail "Không tìm thấy JDK 17+ (đặt JAVA_HOME hoặc cài JDK 21 vào C:\Program Files\Java)." }
Ok "Java: $java"

# Google OAuth: lấy từ biến môi trường người dùng nếu cửa sổ hiện tại chưa có
foreach ($name in @("GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET")) {
    if (-not [Environment]::GetEnvironmentVariable($name, "Process")) {
        $v = [Environment]::GetEnvironmentVariable($name, "User")
        if ($v) { [Environment]::SetEnvironmentVariable($name, $v, "Process") }
    }
}
if ($env:GOOGLE_CLIENT_ID -and $env:GOOGLE_CLIENT_SECRET) { Ok "Google OAuth: đã có cấu hình" }
else { Warn "Chưa có GOOGLE_CLIENT_ID / GOOGLE_CLIENT_SECRET - nút đăng nhập Google sẽ không dùng được." }

# ---------------------------------------------------------------- 2. Server
Step "Khởi động Server"
$jar = Join-Path $ServerDir "target\network-server-0.0.1-SNAPSHOT.jar"
if (Test-Server) {
    Ok "Server đã chạy sẵn tại $Url - bỏ qua bước này."
} else {
    if ($Build -or -not (Test-Path $jar)) {
        Ok "Đang build Server (mất khoảng 1 phút)..."
        $env:JAVA_HOME = $java
        Push-Location $ServerDir
        try { & .\mvnw.cmd -q -DskipTests package; if ($LASTEXITCODE -ne 0) { Fail "Build Server thất bại." } }
        finally { Pop-Location }
    }
    $proc = Start-Process -FilePath (Join-Path $java "bin\java.exe") -ArgumentList @("-jar", "`"$jar`"") `
        -WorkingDirectory $ServerDir -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput $LogFile -RedirectStandardError "$LogFile.err"
    Set-Content -Path $PidFile -Value $proc.Id
    Write-Host "    Đang chờ Server sẵn sàng" -NoNewline
    $ready = $false
    for ($i = 0; $i -lt 90; $i++) {
        Start-Sleep -Seconds 2
        if ($proc.HasExited) { break }
        if (Test-Server) { $ready = $true; break }
        Write-Host "." -NoNewline
    }
    Write-Host ""
    if (-not $ready) { Fail "Server không khởi động được. Xem log: $LogFile" }
    Ok "Server sẵn sàng tại $Url (PID $($proc.Id))"
}

# ---------------------------------------------------------------- 3. Agent Docker
Step "Khởi động $($Agents.Count) Agent Docker"
if (-not $Token) { $Token = $env:PBL4_AGENT_TOKEN }
if (-not $Token -and (Test-Path (Join-Path $AgentDir ".env"))) {
    $line = Select-String -Path (Join-Path $AgentDir ".env") -Pattern '^PBL4_AGENT_TOKEN=(.+)$' | Select-Object -First 1
    if ($line) { $Token = $line.Matches[0].Groups[1].Value.Trim() }
}
if (-not $Token) {
    # Dùng lại token của lần demo trước (lưu trong container cũ, nếu có)
    $old = docker ps -a --filter "name=agent-ubuntu-srv-01-1" --format "{{.Names}}"
    if ($old) {
        $Token = (docker inspect $old --format '{{range .Config.Env}}{{println .}}{{end}}' |
                  Select-String '^PBL4_AGENT_TOKEN=(.+)$' | Select-Object -First 1).Matches[0].Groups[1].Value
    }
}
if (-not $Token) {
    Fail "Chưa có Agent Token. Đăng nhập $Url, bấm nút 'Token' ở góc dưới trái, rồi chạy: demo-start.cmd -Token <token>"
}
$env:PBL4_AGENT_TOKEN = $Token
Ok "Token: $($Token.Substring(0, [Math]::Min(4, $Token.Length)))****"

# Lần đầu (chưa có image) docker compose sẽ tự build, mất vài phút
docker compose @Compose up -d @Agents
if ($LASTEXITCODE -ne 0) { Fail "Không khởi động được Agent Docker." }
Ok "Đã bật $($Agents.Count) Agent ($($NormalAgents.Count) bình thường + $($ScenarioAgents.Count) mô phỏng sự cố)."

# ---------------------------------------------------------------- 4. Xong
Step "Hoàn tất"
Ok "Mở $Url để xem. Agent cần vài giây để kết nối và gửi số liệu đầu tiên."
Ok "Log Server: $LogFile"
Ok "Tắt toàn bộ: demo-stop.cmd"
if (-not $NoBrowser) { Start-Process $Url }
