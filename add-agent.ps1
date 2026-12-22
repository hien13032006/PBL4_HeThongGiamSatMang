<#
  Thêm 1 Agent vào tài khoản có Agent Token cho trước (dùng khi demo "tài khoản mới chưa có Agent nào").

  Cách chạy:   add-agent.cmd <token>            chạy Agent ngay trên laptop này (máy thật, cần Npcap)
               add-agent.cmd <token> -Docker    tạo thêm 1 máy ảo Docker chạy Agent
               add-agent.cmd                    (không ghi token) -> script sẽ hỏi để dán token vào
  Dừng Agent trên laptop: bấm Ctrl+C trong cửa sổ này (Agent sẽ chuyển OFFLINE trên web).
#>
param(
    [string]$Token = "",
    [switch]$Docker,
    [string]$ServerHost = "localhost",
    [string]$Name = ""
)

[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$AgentDir = $PSScriptRoot

function Ok($msg)   { Write-Host "    $msg" -ForegroundColor Green }
function Fail($msg) { Write-Host "    $msg" -ForegroundColor Red; exit 1 }

if (-not $Token) { $Token = Read-Host "Dán Agent Token (lấy ở nút 'Token' góc dưới trái trang web)" }
$Token = $Token.Trim()
if ($Token -notmatch '^[0-9a-fA-F]{16,64}$') { Fail "Token không đúng dạng. Hãy bấm 'Sao chép' trong khung Token rồi dán lại." }
$masked = $Token.Substring(0, 4) + "****"

# Server phải đang chạy thì Agent mới đăng ký được
try { Invoke-WebRequest "http://${ServerHost}:8080/login.html" -UseBasicParsing -TimeoutSec 3 | Out-Null }
catch { Fail "Không kết nối được Server tại http://${ServerHost}:8080. Hãy chạy demo-start.cmd trước." }

if ($Docker) {
    # ------------------------------------------------ Máy ảo Docker (mỗi container là 1 máy mới)
    if (-not $Name) { $Name = "may-moi-" + (Get-Date -Format "HHmmss") }
    $image = "pbl4-agent:ubuntu2404"
    docker image inspect $image *> $null
    if ($LASTEXITCODE -ne 0) { Fail "Chưa có image $image. Chạy demo-start.cmd một lần để build image." }
    $dockerHost = if ($ServerHost -eq "localhost") { "host.docker.internal" } else { $ServerHost }
    Write-Host "`n==> Tạo máy Docker '$Name' (token $masked)" -ForegroundColor Cyan
    docker run -d --name "agent-$Name" --hostname $Name `
        --cap-add NET_RAW --cap-add NET_ADMIN --memory 160m `
        --add-host "host.docker.internal:host-gateway" `
        -e "SERVER_HOST=$dockerHost" -e "PBL4_PING_TARGET=$dockerHost" -e "PBL4_LINK_SPEED_MBPS=100" `
        -e "PBL4_AGENT_TOKEN=$Token" `
        -e "JAVA_TOOL_OPTIONS=-Xmx64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1" `
        $image | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail "Không tạo được container (tên 'agent-$Name' có thể đã tồn tại)." }
    Ok "Đã tạo. Sau vài giây máy '$Name' sẽ hiện trên trang Tổng quan."
    Ok "Xóa máy này sau buổi demo: docker rm -f agent-$Name"
    exit 0
}

# ---------------------------------------------------- Agent trên chính laptop này
$jar = Join-Path $AgentDir "target\network-agent-1.0.0-SNAPSHOT.jar"
if (-not (Test-Path $jar)) { Fail "Chưa có file $jar. Build Agent trước: mvnw.cmd -DskipTests package" }
$java = if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
if (-not (Get-Service -Name npcap -ErrorAction SilentlyContinue)) {
    Write-Host "    Cảnh báo: chưa thấy Npcap - Agent cần Npcap để đo lưu lượng (https://npcap.com)." -ForegroundColor Yellow
}

Write-Host "`n==> Chạy Agent trên máy $env:COMPUTERNAME (token $masked, Server $ServerHost`:9999)" -ForegroundColor Cyan
Ok "Thấy dòng 'Sent registration' là Agent đã đăng ký; mở trang web để xem."
Ok "Bấm Ctrl+C để dừng Agent (trên web sẽ chuyển OFFLINE)."
Write-Host ""
$env:PBL4_AGENT_TOKEN = $Token
& $java "-Dserver.host=$ServerHost" -jar $jar
