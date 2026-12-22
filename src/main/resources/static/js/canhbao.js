let stompClient = null;
document.addEventListener('DOMContentLoaded', () => {
    initThemeToggle();
    startClock();
    fetchThresholdConfigs();
    fetchAlertLogs();
    connectWebSocket();

    // Lắng nghe sự kiện submit form lưu cấu hình ngưỡng
    const thresholdForm = document.getElementById('threshold-form');
    if (thresholdForm) {
        thresholdForm.addEventListener('submit', async (e) => {
            e.preventDefault();
            await saveThresholdConfigs();
        });
    }

    // Tự động làm mới nhật ký cảnh báo mỗi 5 giây
    setInterval(fetchAlertLogs, 5000);
});

function initThemeToggle() {
    const themeBtn = document.getElementById('theme-toggle-btn');
    if (themeBtn) {
        themeBtn.addEventListener('click', () => {
            document.body.classList.toggle('dark');
        });
    }
}

function updateWsStatusUI(isConnected) {
    const container = document.getElementById('ws-status-container');
    if (!container) return;

    if (isConnected === 'connecting') {
        container.innerHTML = '<div class="ws-status-connected"><span>Đang kết nối…</span></div>';
        return;
    }

    const currentTime = new Date().toLocaleTimeString('vi-VN', { hour12: false });

    if (isConnected) {
        container.innerHTML = `
            <div class="ws-status-connected">
                <span class="dot-ping-wrapper">
                    <span class="dot-ping"></span>
                    <span class="dot-solid-green"></span>
                </span>
                <span>Đã kết nối · <span id="ws-live-time">${currentTime}</span></span>
            </div>
        `;
    } else {
        container.innerHTML = `
            <div class="ws-status-disconnected">
                <span class="dot-solid-red"></span>
                <span>Mất kết nối WebSocket</span>
            </div>
        `;
    }
}

// Cập nhật đồng hồ từng giây cho nhãn WebSocket
function startClock() {
    setInterval(() => {
        const timeElem = document.getElementById('ws-live-time');
        if (timeElem) {
            timeElem.innerText = new Date().toLocaleTimeString('vi-VN', { hour12: false });
        }
    }, 1000);
}

function connectWebSocket() {
    // Lần đầu mở trang chỉ hiện "Đang kết nối…"; khi kết nối lại thì giữ trạng thái mất kết nối
    if (!stompClient) updateWsStatusUI('connecting');

    if (typeof SockJS === 'undefined' || typeof Stomp === 'undefined') {
        console.warn("Chưa nạp thư viện SockJS/STOMP");
        return;
    }

    const socket = new SockJS('/ws-network-monitor');
    stompClient = Stomp.over(socket);
    stompClient.debug = null;

    stompClient.connect({}, function () {
        updateWsStatusUI(true);

        // Khi Agent của Admin này thay đổi trạng thái/chất lượng -> nạp lại log cảnh báo ngay
        stompClient.subscribe('/user/queue/agents', function () {
            fetchAlertLogs();
        });
    }, function () {
        updateWsStatusUI(false);
        setTimeout(connectWebSocket, 5000);
    });
}

// 1. Nạp toàn bộ ngưỡng cấu hình từ REST API và đổ vào các ô input
async function fetchThresholdConfigs() {
    try {
        const response = await fetch('/api/alerts/thresholds');
        if (response.ok) {
            const data = await response.json();

            // Mức độ Warning
            if (data.bwWarnPercent !== undefined) document.getElementById('bwWarnPercent').value = data.bwWarnPercent;
            if (data.bwWarnDuration !== undefined) document.getElementById('bwWarnDuration').value = data.bwWarnDuration;
            if (data.latencyWarnMs !== undefined) document.getElementById('latencyWarnMs').value = data.latencyWarnMs;
            if (data.latencyWarnDuration !== undefined) document.getElementById('latencyWarnDuration').value = data.latencyWarnDuration;
            if (data.lossWarnPercent !== undefined) document.getElementById('lossWarnPercent').value = data.lossWarnPercent;
            if (data.lossWarnDuration !== undefined) document.getElementById('lossWarnDuration').value = data.lossWarnDuration;

            // Mức độ Critical
            if (data.bwCritPercent !== undefined) document.getElementById('bwCritPercent').value = data.bwCritPercent;
            if (data.bwCritDuration !== undefined) document.getElementById('bwCritDuration').value = data.bwCritDuration;
            if (data.latencyCritMs !== undefined) document.getElementById('latencyCritMs').value = data.latencyCritMs;
            if (data.latencyCritDuration !== undefined) document.getElementById('latencyCritDuration').value = data.latencyCritDuration;
            if (data.lossCritPercent !== undefined) document.getElementById('lossCritPercent').value = data.lossCritPercent;
            if (data.lossCritDuration !== undefined) document.getElementById('lossCritDuration').value = data.lossCritDuration;
            if (data.lossCritImmediate !== undefined) document.getElementById('lossCritImmediate').value = data.lossCritImmediate;
            if (data.ppsCritThreshold != null) document.getElementById('ppsCritThreshold').value = data.ppsCritThreshold;
        }
    } catch (err) {
        console.error("Lỗi khi nạp ngưỡng cảnh báo từ API:", err);
    }
}

// 2. Gửi bộ thông số ngưỡng mới lên REST API để lưu vào CSDL 
async function saveThresholdConfigs() {
    const payload = {
        bwWarnPercent: parseFloat(document.getElementById('bwWarnPercent').value),
        bwWarnDuration: parseInt(document.getElementById('bwWarnDuration').value),
        latencyWarnMs: parseFloat(document.getElementById('latencyWarnMs').value),
        latencyWarnDuration: parseInt(document.getElementById('latencyWarnDuration').value),
        lossWarnPercent: parseFloat(document.getElementById('lossWarnPercent').value),
        lossWarnDuration: parseInt(document.getElementById('lossWarnDuration').value),

        bwCritPercent: parseFloat(document.getElementById('bwCritPercent').value),
        bwCritDuration: parseInt(document.getElementById('bwCritDuration').value),
        latencyCritMs: parseFloat(document.getElementById('latencyCritMs').value),
        latencyCritDuration: parseInt(document.getElementById('latencyCritDuration').value),
        lossCritPercent: parseFloat(document.getElementById('lossCritPercent').value),
        lossCritDuration: parseInt(document.getElementById('lossCritDuration').value),
        lossCritImmediate: parseFloat(document.getElementById('lossCritImmediate').value),
        ppsCritThreshold: parseFloat(document.getElementById('ppsCritThreshold').value)
    };

    try {
        const response = await fetch('/api/alerts/thresholds', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
        });

        if (response.ok) {
            showCustomAlert("Đã lưu cấu hình ngưỡng cảnh báo thành công!", "THÀNH CÔNG");
            fetchAlertLogs(); 
        } else {
            // Hiện đúng lý do Server từ chối (ví dụ WARNING >= CRITICAL, thời gian ngoài 1–10 phút)
            let reason = "Lưu thất bại! Vui lòng kiểm tra lại phía Server.";
            try { const err = await response.json(); if (err && err.error) reason = err.error; } catch (_) {}
            showCustomAlert(reason, "KHÔNG LƯU ĐƯỢC", true);
        }
    } catch (err) {
        console.error("Lỗi khi kết nối REST API lưu ngưỡng:", err);
        showCustomAlert("Không thể kết nối đến máy chủ!", "KHÔNG LƯU ĐƯỢC", true);
    }
}

// 3. Tải danh sách Nhật ký cảnh báo thực tế từ REST API
async function fetchAlertLogs() {
    const container = document.getElementById('alert-log-container');
    if (!container) return;

    try {
        const response = await fetch('/api/alerts/logs');
        if (!response.ok) return;

        const logs = await response.json();
        container.innerHTML = '';

        if (typeof setAlertBadge === 'function') setAlertBadge(logs);

        if (!logs || logs.length === 0) {
            container.innerHTML = `<div class="log-item" style="color: #64748b; font-style: italic; justify-content: center; padding: 20px 0;">Chưa có cảnh báo nào.</div>`;
            return;
        }

        // Render danh sách cảnh báo thực tế
        logs.forEach(log => {
            // Cảnh báo hôm nay chỉ hiện giờ, ngày khác hiện kèm ngày/tháng
            const t = parseServerTime(log.createdAt || log.timestamp);
            const p = n => String(n).padStart(2, '0');
            const hms = t ? `${p(t.getHours())}:${p(t.getMinutes())}:${p(t.getSeconds())}` : '--:--:--';
            const timeStr = t && t.toDateString() !== new Date().toDateString() ? `${p(t.getDate())}/${p(t.getMonth() + 1)} ${hms}` : hms;
            
            const logValue = (log.metricValue !== undefined) ? log.metricValue : log.value;
            const thresholdVal = (log.thresholdValue !== undefined) ? log.thresholdValue : log.threshold;
            
            const severityUpper = (log.severity || 'WARNING').toUpperCase();
            const isWarning = severityUpper === 'WARNING';
            
            const titleClass = isWarning ? 'alert-title-warning' : 'alert-title-critical';

            const itemHtml = `
                <div class="log-item">
                    <span class="log-time">${timeStr}</span>
                    
                    <div class="${titleClass} log-header-block">
                        [${escapeHtml(severityUpper)}]<br>
                        ${escapeHtml(log.type || 'Alert')}
                    </div>

                    <span style="color: #94a3b8; margin-right: 2px;">–</span>

                    <span class="log-detail-block">
                        ${escapeHtml(log.hostname || log.agentId || 'Agent')}:<br>
                        ${escapeHtml(log.type)} = ${escapeHtml(logValue)} ${escapeHtml(log.unit || '')} (ngưỡng > ${escapeHtml(thresholdVal)})
                    </span>
                </div>
            `;
            container.innerHTML += itemHtml;
        });
    } catch (err) {
        console.error("Lỗi khi nạp nhật ký cảnh báo:", err);
        container.innerHTML = `<div class="log-item" style="color: #ef4444;">Không thể kết nối đến máy chủ API.</div>`;
    }
}

/**
 * Hàm hiển thị Modal thông báo 
 */
function showCustomAlert(message, title = 'THÔNG BÁO', isError = false) {
    const existingOverlay = document.querySelector('.custom-alert-overlay');
    if (existingOverlay) existingOverlay.remove();

    const overlay = document.createElement('div');
    overlay.className = 'custom-alert-overlay';

    overlay.innerHTML = `
        <div class="custom-alert-card">
            <div class="custom-alert-icon" ${isError ? 'style="background:#fef2f2;color:#dc2626;"' : ''}>${isError ? '!' : '✓'}</div>
            <div class="custom-alert-title">${escapeHtml(title)}</div>
            <div class="custom-alert-message">${String(message).replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}</div>
            <button class="custom-alert-btn" onclick="closeCustomAlert(this)">Đồng ý</button>
        </div>
    `;

    document.body.appendChild(overlay);
}

// Hàm đóng Modal
function closeCustomAlert(btnElem) {
    if (!btnElem) return;
    const overlay = btnElem.closest('.custom-alert-overlay');
    if (overlay && !overlay.classList.contains('fadeOut')) {
        overlay.classList.add('fadeOut');
        setTimeout(() => {
            if (overlay.parentNode) {
                overlay.parentNode.removeChild(overlay);
            }
        }, 200);
    }
}