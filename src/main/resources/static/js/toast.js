document.addEventListener('DOMContentLoaded', () => {
    initToastContainer();
    connectToastWebSocket();
    refreshAlertBadge();
});

// Huy hiệu đỏ ở mục "Cảnh báo": số cảnh báo CHƯA XEM, tức mới hơn lần cuối mở trang Cảnh báo.
// Mở trang Cảnh báo thì đánh dấu đã xem hết và huy hiệu ẩn đi.
const ALERT_SEEN_KEY = 'netwatch.alertsSeenAt';
const onAlertPage = () => /canhbao\.html$/.test(location.pathname);

function getAlertsSeenAt() {
    const v = parseInt(localStorage.getItem(ALERT_SEEN_KEY), 10);
    if (Number.isFinite(v)) return v;
    const now = Date.now();               // Lần đầu dùng: bắt đầu đếm từ bây giờ
    localStorage.setItem(ALERT_SEEN_KEY, String(now));
    return now;
}

function markAlertsSeen() {
    localStorage.setItem(ALERT_SEEN_KEY, String(Date.now()));
}

function setAlertBadge(logs) {
    const badge = document.getElementById('alert-count-badge');
    if (!badge) return;
    if (onAlertPage()) markAlertsSeen();
    const seenAt = getAlertsSeenAt();
    const list = logs || [];
    const unseen = list.filter(l => {
        const t = parseServerTime(l.createdAt);
        return t && t.getTime() > seenAt;
    }).length;
    // API chỉ trả 50 cảnh báo mới nhất: nếu cả 50 đều chưa xem thì thực tế có thể nhiều hơn
    const label = (unseen >= 50 && list.length >= 50) ? '50+' : String(unseen);
    badge.innerText = label;
    badge.style.display = unseen > 0 ? '' : 'none';
    badge.title = unseen > 0 ? (label === '50+' ? 'Hơn 50' : label) + ' cảnh báo mới kể từ lần xem trước' : '';
}

async function refreshAlertBadge() {
    try {
        const res = await fetch('/api/alerts/logs');
        if (res.ok) setAlertBadge(await res.json());
    } catch (_) { /* bỏ qua */ }
}

function initToastContainer() {
    if (!document.getElementById('toast-container')) {
        const container = document.createElement('div');
        container.id = 'toast-container';
        document.body.appendChild(container);
    }
}

function connectToastWebSocket() {
    if (typeof SockJS === 'undefined' || typeof Stomp === 'undefined') return;

    const socket = new SockJS('/ws-network-monitor');
    const stompClient = Stomp.over(socket);
    stompClient.debug = null;

    stompClient.connect({}, () => {
        // Kênh riêng của tài khoản: chỉ nhận cảnh báo của Agent thuộc mình
        stompClient.subscribe('/user/queue/alerts/toast', (messageOutput) => {
            try {
                const log = JSON.parse(messageOutput.body);
                showToastNotification(log);
                refreshAlertBadge();
            } catch (e) {
                console.error("Lỗi parse gói tin Toast:", e);
            }
        });
    }, (err) => {
        setTimeout(connectToastWebSocket, 5000);
    });
}

function showToastNotification(log) {
    const logType = (log.type || '').toLowerCase();
    
    // ĐẶC BIỆT: Nếu là cảnh báo bất thường Packet Rate Anomaly -> Hiện Modal chính giữa màn hình
    if (logType.includes('packet rate')) {
        showCenterAnomalyModal(log);
        return;
    }

    // Ngược lại: Hiển thị thẻ Toast góc dưới bên phải như bình thường
    showStandardToast(log);
}

// Hàm hiển thị Cảnh báo Bất thường chính giữa màn hình
function showCenterAnomalyModal(log) {
    const overlay = document.createElement('div');
    overlay.className = 'anomaly-modal-overlay';

    const hostText = log.hostname || log.agentId || 'UNKNOWN AGENT';
    const metricVal = log.metricValue !== undefined ? log.metricValue : log.value;
    const thresholdVal = log.thresholdValue !== undefined ? log.thresholdValue : log.threshold;
    const unitText = log.unit || 'pps';

    overlay.innerHTML = `
        <div class="anomaly-modal-card">
            <div>
                <span class="anomaly-badge-critical">CẢNH BÁO</span>
            </div>
            <div class="anomaly-title">Phát hiện bất thường</div>
            <div class="anomaly-body">
                <div class="anomaly-agent-name">${escapeHtml(hostText)}</div>
                Packet Rate Anomaly = ${escapeHtml(metricVal)} ${escapeHtml(unitText)} (ngưỡng > ${escapeHtml(thresholdVal)})
            </div>
            <button class="anomaly-close-btn" onclick="closeAnomalyModal(this)">XÁC NHẬN</button>
        </div>
    `;

    document.body.appendChild(overlay);

    setTimeout(() => {
        closeAnomalyModal(overlay.querySelector('.anomaly-close-btn'));
    }, 10000);
}

// Hàm đóng Modal cảnh báo
function closeAnomalyModal(btnElem) {
    if (!btnElem) return;
    const overlay = btnElem.closest('.anomaly-modal-overlay');
    if (overlay && !overlay.classList.contains('fadeOut')) {
        overlay.classList.add('fadeOut');
        setTimeout(() => {
            if (overlay.parentNode) {
                overlay.parentNode.removeChild(overlay);
            }
        }, 250);
    }
}

// Hàm hiển thị Toast thông thường ở góc phải dưới
function showStandardToast(log) {
    initToastContainer();
    const container = document.getElementById('toast-container');
    if (!container) return;

    const toast = document.createElement('div');
    const severityUpper = (log.severity || 'WARNING').toUpperCase();
    const isWarning = severityUpper === 'WARNING';

    toast.className = `toast-card ${isWarning ? 'warning' : 'critical'}`;

    const titleText = `${severityUpper}: ${log.type || 'Chỉ số'} vượt ngưỡng`;
    const hostText = log.hostname || log.agentId || 'Agent';

    toast.innerHTML = `
        <div class="toast-title">${escapeHtml(titleText)}</div>
        <div class="toast-body">${escapeHtml(hostText)}: ${escapeHtml(log.type)} = ${escapeHtml(log.metricValue)} ${escapeHtml(log.unit || '')} (ngưỡng > ${escapeHtml(log.thresholdValue)})</div>
    `;

    container.appendChild(toast);

    setTimeout(() => {
        toast.classList.add('fadeOut');
        setTimeout(() => { if (toast.parentNode) toast.parentNode.removeChild(toast); }, 400);
    }, 6000);
}