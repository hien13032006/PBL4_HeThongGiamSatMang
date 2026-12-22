let stompClient = null;
let currentAgentId = null;
let activeSubscription = null;
let targetAgentIdToDelete = null;
let bandwidthChart, latencyChart, packetRateChart, packetLossChart;
const MAX_DATA_POINTS = 60; // 60 giây gần nhất (1 mẫu/giây)
let currentMaxSpeedMb = null; // null = Agent chưa đọc được tốc độ card mạng

// Biến lưu trữ thông số ngưỡng lấy từ CSDL (gán giá trị mặc định phòng trường hợp API chưa phản hồi)
let alertThresholds = {
    bwWarnPercent: 80.0,
    bwCritPercent: 95.0,
    latencyWarnMs: 80.0,
    latencyCritMs: 150.0,
    lossWarnPercent: 1.0,
    lossCritPercent: 5.0
};

document.addEventListener('DOMContentLoaded', () => {
    startClock();
    initThemeToggle();
    initCharts();
    fetchThresholdConfigs(); // Nạp cấu hình ngưỡng từ CSDL
    fetchAgentsList();
    connectWebSocket();

    document.getElementById('agent-select').addEventListener('change', (e) => {
        selectAgent(e.target.value);
    });
});

function initThemeToggle() {
    document.getElementById('theme-toggle-btn').addEventListener('click', () => {
        document.body.classList.toggle('dark');
    });
}

// 1. Gọi API nạp thông số ngưỡng mới nhất từ CSDL MySQL
async function fetchThresholdConfigs() {
    try {
        const response = await fetch('/api/alerts/thresholds');
        if (response.ok) {
            const data = await response.json();
            alertThresholds.bwWarnPercent = data.bwWarnPercent ?? 80.0;
            alertThresholds.bwCritPercent = data.bwCritPercent ?? 95.0;
            alertThresholds.latencyWarnMs = data.latencyWarnMs ?? 80.0;
            alertThresholds.latencyCritMs = data.latencyCritMs ?? 150.0;
            alertThresholds.lossWarnPercent = data.lossWarnPercent ?? 1.0;
            alertThresholds.lossCritPercent = data.lossCritPercent ?? 5.0;

            // Cập nhật lại nhãn/đường ngưỡng trên đồ thị nếu đồ thị đã được khởi tạo
            updateChartThresholdLabels();
        }
    } catch (err) {
        console.error("Lỗi khi tải cấu hình ngưỡng từ API:", err);
    }
}

function updateChartThresholdLabels() {
    if (bandwidthChart) {
        bandwidthChart.data.datasets[2].label = `Warning`;
        bandwidthChart.data.datasets[3].label = `Critical`;
        bandwidthChart.update();
    }
    if (latencyChart) {
        latencyChart.data.datasets[1].label = `Warning`;
        latencyChart.data.datasets[2].label = `Critical`;
        latencyChart.update();
    }
    if (packetLossChart) {
        packetLossChart.data.datasets[1].label = `Warning`;
        packetLossChart.data.datasets[2].label = `Critical`;
        packetLossChart.update();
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


function startClock() {   
    setInterval(() => {
        const timeElem = document.getElementById('ws-live-time');
        if (timeElem) {
            timeElem.innerText = new Date().toLocaleTimeString('vi-VN', { hour12: false });
        }
    }, 1000);
}

// Khởi tạo 4 Đồ thị Chart.js
function initCharts() {
    const commonOptions = {
        responsive: true,
        maintainAspectRatio: false,
        animation: false,
        plugins: {
            legend: { position: 'bottom', labels: { boxWidth: 12, fontSize: 11 } }
        },
        scales: {
            x: { display: false },
            y: { beginAtZero: true, grid: { color: 'rgba(200, 200, 200, 0.15)' } }
        }
    };

    // Chart 1: Bandwidth RX / TX (Bổ sung 2 đường Warning & Critical dựa vào % maxSpeed)
    bandwidthChart = new Chart(document.getElementById('bandwidthChart'), {
        type: 'line',
        data: {
            labels: [],
            datasets: [
                { label: 'RX', borderColor: '#2980b9', borderWidth: 2, data: [], pointRadius: 0, tension: 0.2 },
                { label: 'TX', borderColor: '#d97706', borderWidth: 2, data: [], pointRadius: 0, tension: 0.2 },
                { label: `Warning`, borderColor: '#f59e0b', borderWidth: 1.5, borderDash: [4, 4], data: [], pointRadius: 0 },
                { label: `Critical`, borderColor: '#ef4444', borderWidth: 1.5, borderDash: [4, 4], data: [], pointRadius: 0 }
            ]
        },
        options: commonOptions
    });

    // Chart 2: Latency
    latencyChart = new Chart(document.getElementById('latencyChart'), {
        type: 'line',
        data: {
            labels: [],
            datasets: [
                { label: 'Latency', borderColor: '#2980b9', borderWidth: 2, data: [], pointRadius: 0, tension: 0.2 },
                { label: `Warning`, borderColor: '#f59e0b', borderWidth: 1.5, borderDash: [4, 4], data: [], pointRadius: 0 },
                { label: `Critical`, borderColor: '#ef4444', borderWidth: 1.5, borderDash: [4, 4], data: [], pointRadius: 0 }
            ]
        },
        options: commonOptions
    });

    // Chart 3: Packet Rate
    packetRateChart = new Chart(document.getElementById('packetRateChart'), {
        type: 'line',
        data: {
            labels: [],
            datasets: [
                { label: 'RX packets', borderColor: '#2980b9', borderWidth: 2, data: [], pointRadius: 0, tension: 0.2 },
                { label: 'TX packets', borderColor: '#d97706', borderWidth: 2, data: [], pointRadius: 0, tension: 0.2 }
            ]
        },
        options: commonOptions
    });

    // Chart 4: Packet Loss
    packetLossChart = new Chart(document.getElementById('packetLossChart'), {
        type: 'line',
        data: {
            labels: [],
            datasets: [
                { label: 'Packet Loss', borderColor: '#2980b9', borderWidth: 2, data: [], pointRadius: 0, tension: 0.2 },
                { label: `Warning`, borderColor: '#f59e0b', borderWidth: 1.5, borderDash: [4, 4], data: [], pointRadius: 0 },
                { label: `Critical`, borderColor: '#ef4444', borderWidth: 1.5, borderDash: [4, 4], data: [], pointRadius: 0 }
            ]
        },
        options: commonOptions
    });
}

// Tải danh sách Agent đổ vào Dropdown
async function fetchAgentsList() {
    try {
        const response = await fetch('/api/agents');
        if (!response.ok) return;
        const agents = await response.json();
        const selectElem = document.getElementById('agent-select');
        
        if (agents.length === 0) {
            selectElem.innerHTML = `<option value="">Chưa có Agent nào</option>`;
            currentAgentId = null;
            resetCharts();
            return;
        }

        selectElem.innerHTML = agents.map(a => `<option value="${escapeHtml(a.agentId)}">${escapeHtml(a.hostname || a.agentId)} (${escapeHtml(a.ipAddress)})</option>`).join('');

        // Mở từ dashboard (?agentId=...) thì chọn đúng Agent đó, không thì giữ Agent đang xem / chọn Agent đầu tiên
        const wanted = new URLSearchParams(window.location.search).get('agentId');
        const pick = [wanted, currentAgentId].find(id => id && agents.some(a => a.agentId === id)) || agents[0].agentId;
        selectElem.value = pick;
        if (pick !== currentAgentId) selectAgent(pick);
    } catch (err) {
        console.error("Lỗi lấy danh sách agent:", err);
    }
}

// Gọi API lấy chỉ số từ Database khi chọn Agent
async function selectAgent(agentId) {
    if (!agentId) return;
    currentAgentId = agentId;

    try {
        const response = await fetch(`/api/agents/${encodeURIComponent(agentId)}/summary`);
        // Người dùng đã chọn Agent khác trong lúc chờ: bỏ kết quả cũ
        if (agentId !== currentAgentId) return;
        if (response.ok) {
            const data = await response.json();
            if (agentId !== currentAgentId) return;
            
            // Cập nhật maxSpeedMBps của Agent hiện tại
            if (data.maxSpeedMBps && data.maxSpeedMBps > 0) {
                currentMaxSpeedMb = data.maxSpeedMBps;
            } else if (data.agent && data.agent.maxSpeed) {
                currentMaxSpeedMb = data.agent.maxSpeed;
            } else {
                currentMaxSpeedMb = null;
            }
            
            renderAgentDataFromDB(data);
        }
    } catch (err) {
        console.error("Lỗi lấy chỉ số Database:", err);
    }

    resetCharts();
    subscribeAgentTopic(agentId);
}

// Đổ dữ liệu CSDL lên Banner & Thẻ Thống Kê
function renderAgentDataFromDB(data) {
    if (!data) return;

    const agent = data.agent;
    const m = data.latestMetrics;

    // Kiểm tra trạng thái Agent
    const isOnline = agent && agent.status === 'ONLINE';

    if (agent) {
        document.getElementById('info-hostname').innerText = agent.hostname || 'N/A';
        document.getElementById('info-agent-id').innerText = agent.agentId || 'N/A';
        document.getElementById('info-ip').innerText = agent.ipAddress || '--';
        document.getElementById('info-mac').innerText = agent.macAddress || '--';
        document.getElementById('info-os').innerText = agent.os || '--';
        document.getElementById('info-nic').innerText = agent.nicName || '--';
        document.getElementById('info-last-seen').innerText = formatLastSeen(agent.lastSeen);

        const dot = document.getElementById('info-status-dot');
        if (dot) {
            dot.className = `profile-badge-status ${isOnline ? 'online' : 'offline'}`;
        }
    }

    // 1. Tổng dung lượng: giá trị cuối cùng Agent báo về (vẫn giữ khi Agent OFFLINE)
    if (data.totalRxGB !== undefined) document.getElementById('metric-total-rx').innerText = Number(data.totalRxGB || 0).toFixed(2) + ' GB';
    if (data.totalTxGB !== undefined) document.getElementById('metric-total-tx').innerText = Number(data.totalTxGB || 0).toFixed(2) + ' GB';

    // 2. Xử lý các thẻ metric chi tiết
    if (isOnline && m) {
        // ONLINE: Hiển thị chỉ số thực tế từ latestMetrics
        const rxMb = Number(m.rxRate || 0).toFixed(2);
        const txMb = Number(m.txRate || 0).toFixed(2);
        document.getElementById('metric-rx-rate').innerText = `${rxMb} MB/s`;
        document.getElementById('metric-tx-rate').innerText = `${txMb} MB/s`;
        document.getElementById('metric-rx-packets').innerHTML = `${m.rxPacketRate || 0} <span class="unit">packets/s</span>`;
        document.getElementById('metric-tx-packets').innerHTML = `${m.txPacketRate || 0} <span class="unit">packets/s</span>`;
        showLatencyAndLoss(m);
    } else {
        // OFFLINE: Đưa tất cả các thẻ chỉ số về 0 hết
        document.getElementById('metric-rx-rate').innerText = `0.00 MB/s`;
        document.getElementById('metric-tx-rate').innerText = `0.00 MB/s`;
        document.getElementById('metric-rx-packets').innerHTML = `0 <span class="unit">packets/s</span>`;
        document.getElementById('metric-tx-packets').innerHTML = `0 <span class="unit">packets/s</span>`;
        document.getElementById('metric-latency').innerHTML = `-- <span class="unit">ms</span>`;
        if (document.getElementById('metric-loss-probe')) {
            document.getElementById('metric-loss-probe').innerText = `--`;
        }
    }
}

// Độ trễ null nghĩa là mọi lần ping đều thất bại: hiện "--" thay vì 0 ms
function showLatencyAndLoss(m) {
    const hasLatency = m.latency !== null && m.latency !== undefined;
    const latencyText = hasLatency ? Number(m.latency).toFixed(2) : '--';
    document.getElementById('metric-latency').innerHTML = `${latencyText} <span class="unit">ms</span>`;
    const lossElem = document.getElementById('metric-loss-probe');
    if (lossElem) {
        lossElem.innerText = (m.packetLoss === null || m.packetLoss === undefined)
            ? '--' : `${Number(m.packetLoss).toFixed(1)}%`;
    }
}

// "2026-12-20T22:10:05.123456789" (LocalDateTime) hoặc Date -> "20/12/2026 22:10:05"
function formatLastSeen(value) {
    if (!value) return '--';
    let d = value instanceof Date ? value : null;
    if (!d) {
        const m = String(value).match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})/);
        if (!m) return String(value);
        d = new Date(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]);
    }
    const p = n => String(n).padStart(2, '0');
    return `${p(d.getDate())}/${p(d.getMonth() + 1)}/${d.getFullYear()} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
}

// Kết nối WebSocket
function connectWebSocket() {
    // Lần đầu mở trang chỉ hiện "Đang kết nối…"; khi kết nối lại thì giữ trạng thái mất kết nối
    if (!stompClient) updateWsStatusUI('connecting');

    const socket = new SockJS('/ws-network-monitor');
    stompClient = Stomp.over(socket);
    stompClient.debug = null;

    stompClient.connect({}, function () {
        updateWsStatusUI(true);

        if (currentAgentId) {
            subscribeAgentTopic(currentAgentId);
        }

        // Trạng thái Agent thay đổi (OFFLINE, đổi IP...) hoặc Agent bị xóa
        stompClient.subscribe('/user/queue/agents', function (output) {
            let agent;
            try { agent = JSON.parse(output.body); } catch (_) { return; }
            if (!agent || agent.agentId !== currentAgentId) {
                const sel = document.getElementById('agent-select');
                const listed = agent && Array.from(sel.options).some(o => o.value === agent.agentId);
                if (agent && !agent.deleted && !listed) fetchAgentsList();          // Agent mới: thêm vào danh sách
                if (agent && agent.deleted && listed) {                            // Agent khác bị xóa: bỏ khỏi danh sách
                    Array.from(sel.options).filter(o => o.value === agent.agentId).forEach(o => o.remove());
                }
                return;
            }
            if (agent.deleted) {
                if (typeof showToast === 'function') showToast('Agent đang xem đã bị xóa.', 'warning');
                currentAgentId = null;
                fetchAgentsList();
                return;
            }
            setStatusDot(agent.status === 'ONLINE');
            if (agent.ipAddress) document.getElementById('info-ip').innerText = agent.ipAddress;
            if (agent.nicName) document.getElementById('info-nic').innerText = agent.nicName;
            if (agent.lastSeen) document.getElementById('info-last-seen').innerText = formatLastSeen(agent.lastSeen);
            if (agent.status !== 'ONLINE') {
                renderAgentDataFromDB({ agent, latestMetrics: null });
            }
        });
    }, function () {
        updateWsStatusUI(false);
        setTimeout(connectWebSocket, 5000);
    });
}

function setStatusDot(isOnline) {
    const dot = document.getElementById('info-status-dot');
    if (dot) dot.className = `profile-badge-status ${isOnline ? 'online' : 'offline'}`;
}

function subscribeAgentTopic(agentId) {
    if (!stompClient || !stompClient.connected) return;

    if (activeSubscription) {
        activeSubscription.unsubscribe();
    }

    activeSubscription = stompClient.subscribe('/user/queue/metrics/' + agentId, function (output) {
        const data = JSON.parse(output.body);
        pushMetricToCharts(data);
    });
}

// Nhận dữ liệu real-time và vẽ lên 4 đồ thị
function pushMetricToCharts(data) {
    if (!data || !data.metrics) return;
    const m = data.metrics;
    const timeLabel = new Date().toLocaleTimeString('vi-VN', { hour12: false });
    // Mỗi gói METRICS cũng là một lần Agent hoạt động
    document.getElementById('info-last-seen').innerText = formatLastSeen(new Date());

    if (m.maxSpeed && m.maxSpeed > 0) {
        currentMaxSpeedMb = m.maxSpeed;
    }

    const rxMb = Number(m.rxRate || 0).toFixed(2);
    const txMb = Number(m.txRate || 0).toFixed(2);

    document.getElementById('metric-rx-rate').innerText = `${rxMb} MB/s`;
    document.getElementById('metric-tx-rate').innerText = `${txMb} MB/s`;
    document.getElementById('metric-rx-packets').innerHTML = `${m.rxPacketRate || 0} <span class="unit">packets/s</span>`;
    document.getElementById('metric-tx-packets').innerHTML = `${m.txPacketRate || 0} <span class="unit">packets/s</span>`;
    
    showLatencyAndLoss(m);
    setStatusDot(true);

    // TÍNH TOÁN CÁC ĐƯỜNG NGƯỠNG ĐỘNG DỰA TRÊN CSDL VÀ MAX SPEED CARD MẠNG
    // Chưa biết tốc độ card mạng -> không vẽ đường ngưỡng băng thông (null = bỏ trống điểm)
    const bwWarnVal = currentMaxSpeedMb ? Number((currentMaxSpeedMb * (alertThresholds.bwWarnPercent / 100.0)).toFixed(2)) : null;
    const bwCritVal = currentMaxSpeedMb ? Number((currentMaxSpeedMb * (alertThresholds.bwCritPercent / 100.0)).toFixed(2)) : null;
    addPoint(bandwidthChart, timeLabel, [rxMb, txMb, bwWarnVal, bwCritVal]);
    addPoint(latencyChart, timeLabel, [m.latency ?? null, alertThresholds.latencyWarnMs, alertThresholds.latencyCritMs]);
    addPoint(packetRateChart, timeLabel, [m.rxPacketRate || 0, m.txPacketRate || 0]);
    addPoint(packetLossChart, timeLabel, [m.packetLoss || 0, alertThresholds.lossWarnPercent, alertThresholds.lossCritPercent]);
}

function addPoint(chart, label, values) {
    if (chart.data.labels.length >= MAX_DATA_POINTS) {
        chart.data.labels.shift();
        chart.data.datasets.forEach(ds => ds.data.shift());
    }
    chart.data.labels.push(label);
    chart.data.datasets.forEach((ds, index) => {
        if (values[index] !== undefined) {
            ds.data.push(values[index]);
        }
    });
    chart.update('none');
}

function resetCharts() {
    [bandwidthChart, latencyChart, packetRateChart, packetLossChart].forEach(chart => {
        if (chart) {
            chart.data.labels = [];
            chart.data.datasets.forEach(ds => ds.data = []);
            chart.update();
        }
    });
}

function deleteCurrentAgent() {
    const agentSelect = document.getElementById("agent-select");
    targetAgentIdToDelete = agentSelect ? agentSelect.value : null;

    if (!targetAgentIdToDelete) {
        if (typeof showToast === "function") {
            showToast("Vui lòng chọn một Agent để xóa!", "warning");
        } else {
            console.warn("Chưa có Agent nào được chọn.");
        }
        return;
    }

    const messageElem = document.getElementById("modal-delete-message");
    if (messageElem) {
        messageElem.innerText = `Bạn có chắc chắn muốn xóa Agent "${targetAgentIdToDelete}" và toàn bộ dữ liệu liên quan khỏi hệ thống?`;
    }

    const confirmBtn = document.getElementById("btn-modal-confirm-delete");
    if (confirmBtn) {
        confirmBtn.disabled = false;
        confirmBtn.innerText = "Xác nhận";
        confirmBtn.onclick = executeDeleteAgent;
    }

    const modalOverlay = document.getElementById("delete-modal-overlay");
    if (modalOverlay) {
        modalOverlay.style.display = "flex";
    }
}

// 2. Đóng Modal khi bấm Hủy
function closeDeleteModal() {
    const modalOverlay = document.getElementById("delete-modal-overlay");
    if (modalOverlay) {
        modalOverlay.style.display = "none";
    }
    targetAgentIdToDelete = null;
}

// 3. Thực thi gửi request DELETE tới Backend Server (Tuyệt đối /api/agents/)
function executeDeleteAgent() {
    if (!targetAgentIdToDelete) return;

    const confirmBtn = document.getElementById("btn-modal-confirm-delete");
    if (confirmBtn) {
        confirmBtn.disabled = true;
        confirmBtn.innerText = "Đang xóa...";
    }

    fetch(`/api/agents/${encodeURIComponent(targetAgentIdToDelete)}`, {
        method: 'DELETE',
        headers: {
            'Content-Type': 'application/json'
        }
    })
    .then(response => {
        if (response.ok) {
            const deletedId = targetAgentIdToDelete;   // closeDeleteModal() đặt biến này về null
            closeDeleteModal();
            // Lưu thông báo vào sessionStorage trước khi chuyển trang
            sessionStorage.setItem("toast_msg", `Đã xóa Agent ${deletedId} thành công!`);
            sessionStorage.setItem("toast_type", "success");
            
            // Chuyển hướng ngay lập tức về trang Tổng quan
            window.location.href = "index.html";
        } else {
            return response.json().catch(() => ({})).then(data => {
                throw new Error(data.message || data.error || "Xóa Agent thất bại!");
            });
        }
    })
    .catch(error => {
        console.error("Error deleting agent:", error);
        if (confirmBtn) {
            confirmBtn.disabled = false;
            confirmBtn.innerText = "Xác nhận";
        }
        if (typeof showToast === "function") {
            showToast("Lỗi khi xóa Agent: " + error.message, "error");
        } else {
            closeDeleteModal();
        }
    });
}