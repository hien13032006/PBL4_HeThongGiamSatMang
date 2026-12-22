let agentDataStore = new Map();
let stompClient = null;
let subscribedMetricAgents = new Set();

let globalThresholds = {
    bwWarnPercent: 80.0,
    bwCritPercent: 95.0,
    latencyWarnMs: 80.0,
    latencyCritMs: 150.0,
    lossWarnPercent: 1.0,
    lossCritPercent: 5.0
};

// Lần nạp đầu (ngưỡng + danh sách Agent + số liệu mới nhất), dùng chung với lần kết nối WebSocket đầu tiên
let initialLoad = null;
// Sắp xếp bảng: mặc định theo hostname (thứ tự cố định, không nhảy khi trạng thái đổi).
// Bấm tiêu đề cột -> xếp theo cột đó ĐÚNG MỘT LẦN tại thời điểm bấm rồi giữ nguyên thứ tự (frozenOrder).
let sortState = { key: 'hostname', dir: 1 };
let frozenOrder = null;          // Map agentId -> vị trí; null = đang xếp theo hostname
let onlyExceeded = false;        // bấm thẻ "Agent vượt ngưỡng" để chỉ hiện Agent Warning/Critical

// Đã nạp danh sách Agent ít nhất 1 lần (tránh hiện "Chưa có Agent" khi dữ liệu chưa về)
let agentsLoaded = false;

// Khởi chạy khi DOM tải xong: tải song song rồi vẽ bảng một lần, đồng thời mở WebSocket luôn
document.addEventListener('DOMContentLoaded', () => {
    initEventListeners();
    initialLoad = Promise.all([fetchThresholdsConfig(), fetchInitialAgents(false), fetchLiveMetrics()])
        .then(([, , live]) => {
            applyLiveMetrics(live);
            renderDashboard();
        });
    connectWebSocket();
    startClock();
});

// Số liệu mới nhất Server đang giữ, để bảng có số ngay thay vì 0.0 chờ gói WebSocket kế tiếp
async function fetchLiveMetrics() {
    try {
        const response = await fetch('/api/agents/live');
        return response.ok ? await response.json() : {};
    } catch (err) {
        return {};
    }
}

function applyLiveMetrics(live) {
    Object.entries(live || {}).forEach(([id, m]) => {
        const existing = agentDataStore.get(id);
        if (existing && existing.status === 'ONLINE') setMetricValues(existing, m);
    });
}

function setMetricValues(existing, m) {
    existing.rxRate = Number(m.rxRate || 0).toFixed(1);
    existing.txRate = Number(m.txRate || 0).toFixed(1);
    // null = mọi lần ping đều thất bại (mất gói 100%): hiển thị "-" thay vì 0 ms
    existing.latency = (m.latency === null || m.latency === undefined) ? null : Math.round(m.latency);
    existing.packetLoss = Number(m.packetLoss || 0).toFixed(1);
    if (m.maxSpeed) existing.maxSpeed = m.maxSpeed;
}

function initEventListeners() {
    const themeBtn = document.getElementById('theme-toggle-btn');
    if (themeBtn) themeBtn.addEventListener('click', toggleDarkMode);

    const ipInput = document.getElementById('filter-ip');
    if (ipInput) ipInput.addEventListener('input', renderDashboard);

    const osSelect = document.getElementById('filter-os');
    if (osSelect) osSelect.addEventListener('change', renderDashboard);

    const statusSelect = document.getElementById('filter-status');
    if (statusSelect) statusSelect.addEventListener('change', renderDashboard);

    const resetBtn = document.getElementById('reset-filter-btn');
    if (resetBtn) resetBtn.addEventListener('click', resetFilters);

    const exceededCard = document.getElementById('card-exceeded');
    if (exceededCard) exceededCard.addEventListener('click', () => {
        onlyExceeded = !onlyExceeded;
        renderDashboard();
    });

    document.querySelectorAll('th[data-sort]').forEach(th => {
        th.title = 'Bấm để sắp xếp';
        th.addEventListener('click', () => sortBy(th.dataset.sort));
    });
}

// Mức chất lượng để lọc / sắp xếp (OFFLINE thấp nhất)
function agentQuality(agent) {
    if (agent.status !== 'ONLINE') return 'OFFLINE';
    return (agent.qualityStatus || checkAgentQualityStatus(agent) || 'NORMAL').toUpperCase();
}

const QUALITY_RANK = { CRITICAL: 3, WARNING: 2, NORMAL: 1, OFFLINE: 0 };
const TEXT_SORT_KEYS = ['hostname', 'ip', 'os'];

function ipValue(ip) {
    const parts = String(ip || '').split('.').map(Number);
    if (parts.length !== 4 || parts.some(isNaN)) return Number.MAX_SAFE_INTEGER;
    return ((parts[0] * 256 + parts[1]) * 256 + parts[2]) * 256 + parts[3];
}

function compareHostname(a, b) {
    return String(a.hostname || '').localeCompare(String(b.hostname || ''), 'vi', { numeric: true, sensitivity: 'base' });
}

function sortValue(agent, key) {
    switch (key) {
        case 'status': return agent.status === 'ONLINE' ? 1 : 0;
        case 'ip': return ipValue(agent.ipAddress);
        case 'os': return String(agent.os || '').toLowerCase();
        case 'rx': return agent.status === 'ONLINE' ? parseFloat(agent.rxRate || 0) : -1;
        case 'tx': return agent.status === 'ONLINE' ? parseFloat(agent.txRate || 0) : -1;
        case 'latency': return agent.status === 'ONLINE' && agent.latency !== null && agent.latency !== undefined ? Number(agent.latency) : -1;
        case 'loss': return agent.status === 'ONLINE' ? parseFloat(agent.packetLoss || 0) : -1;
        case 'quality': return QUALITY_RANK[agentQuality(agent)] ?? 0;
        default: return 0;
    }
}

function compareBy(key, dir) {
    return (a, b) => {
        if (key === 'hostname') return dir * compareHostname(a, b);
        const va = sortValue(a, key), vb = sortValue(b, key);
        const diff = typeof va === 'string' ? va.localeCompare(vb) : va - vb;
        return diff !== 0 ? dir * diff : compareHostname(a, b);
    };
}

// Bấm tiêu đề cột: lần đầu xếp theo hướng tự nhiên (chữ A→Z, số lớn trước), bấm lại thì đảo chiều
function sortBy(key) {
    const defaultDir = TEXT_SORT_KEYS.includes(key) ? 1 : -1;
    const dir = sortState.key === key ? -sortState.dir : defaultDir;
    sortState = { key, dir };
    if (key === 'hostname') {
        frozenOrder = null; // theo tên thì thứ tự vốn đã cố định
    } else {
        const sorted = Array.from(agentDataStore.values()).sort(compareBy(key, dir));
        frozenOrder = new Map(sorted.map((a, i) => [a.agentId, i]));
    }
    renderDashboard();
}

function orderedAgents() {
    const list = Array.from(agentDataStore.values());
    if (!frozenOrder) return list.sort(compareBy('hostname', sortState.dir));
    // Agent mới xuất hiện sau lúc bấm sắp xếp: xếp cuối, theo tên
    return list.sort((a, b) => {
        const ia = frozenOrder.get(a.agentId), ib = frozenOrder.get(b.agentId);
        if (ia !== undefined && ib !== undefined) return ia - ib;
        if (ia !== undefined) return -1;
        if (ib !== undefined) return 1;
        return compareHostname(a, b);
    });
}

function updateSortIndicators() {
    document.querySelectorAll('th[data-sort]').forEach(th => {
        th.classList.toggle('sort-active', th.dataset.sort === sortState.key);
        th.dataset.dir = th.dataset.sort === sortState.key ? (sortState.dir > 0 ? 'asc' : 'desc') : '';
    });
    const card = document.getElementById('card-exceeded');
    if (card) card.classList.toggle('active', onlyExceeded);
}

function toggleDarkMode() {
    document.body.classList.toggle('dark');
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

// 1. Nạp bộ ngưỡng cấu hình mới nhất từ CSDL qua REST API
async function fetchThresholdsConfig() {
    try {
        const response = await fetch('/api/alerts/thresholds');
        if (response.ok) {
            const data = await response.json();
            globalThresholds = {
                bwWarnPercent: data.bwWarnPercent ?? 80.0,
                bwCritPercent: data.bwCritPercent ?? 95.0,
                latencyWarnMs: data.latencyWarnMs ?? 80.0,
                latencyCritMs: data.latencyCritMs ?? 150.0,
                lossWarnPercent: data.lossWarnPercent ?? 1.0,
                lossCritPercent: data.lossCritPercent ?? 5.0
            };
        }
    } catch (err) {
        console.error("Lỗi nạp cấu hình ngưỡng từ REST API:", err);
    }
}

/**
 * Phân loại chất lượng Agent sử dụng qualityStatus từ CSDL 
 * hoặc so sánh động với bộ ngưỡng CSDL (CRITICAL > WARNING > NORMAL)
 */
function checkAgentQualityStatus(agent) {
    if (!agent) return 'NORMAL';

    //Đọc thuộc tính qualityStatus trực tiếp từ CSDL/Backend
    if (agent.qualityStatus) {
        return agent.qualityStatus.toUpperCase();
    }

    //Tính toán động theo đúng ngưỡng lấy từ CSDL 
    const latency = parseFloat(agent.latency || 0);
    const packetLoss = parseFloat(agent.packetLoss || 0);
    const rxRate = parseFloat(agent.rxRate || 0);
    const txRate = parseFloat(agent.txRate || 0);
    // Liên kết full-duplex: lấy chiều lớn hơn; chưa biết tốc độ card mạng thì không xét băng thông
    const maxSpeedMb = parseFloat(agent.maxSpeed || 0);
    const usagePercent = maxSpeedMb > 0 ? (Math.max(rxRate, txRate) / maxSpeedMb) * 100.0 : 0;

    // KIỂM TRA MỨC CRITICAL
    const isCriticalLatency = latency >= globalThresholds.latencyCritMs;
    const isCriticalLoss = packetLoss >= globalThresholds.lossCritPercent;
    const isCriticalBandwidth = usagePercent >= globalThresholds.bwCritPercent;

    if (isCriticalLatency || isCriticalLoss || isCriticalBandwidth) {
        return 'CRITICAL';
    }

    // KIỂM TRA MỨC WARNING 
    const isWarningLatency = latency >= globalThresholds.latencyWarnMs;
    const isWarningLoss = packetLoss >= globalThresholds.lossWarnPercent;
    const isWarningBandwidth = usagePercent >= globalThresholds.bwWarnPercent;

    if (isWarningLatency || isWarningLoss || isWarningBandwidth) {
        return 'WARNING';
    }

    return 'NORMAL';
}

// 2. Lấy danh sách Agent ban đầu từ CSDL qua REST API
async function fetchInitialAgents(render = true) {
    try {
        const response = await fetch('/api/agents');
        if (!response.ok) return;

        const agents = await response.json();

        // Bỏ các Agent không còn trong CSDL (bị xóa trong lúc mất kết nối WebSocket)
        const ids = new Set(agents.map(a => a.agentId || a.id));
        Array.from(agentDataStore.keys()).forEach(id => { if (!ids.has(id)) agentDataStore.delete(id); });

        agents.forEach(agent => {
            const id = agent.agentId || agent.id;
            const existing = agentDataStore.get(id) || {};

            agentDataStore.set(id, {
                agentId: id,
                hostname: agent.hostname || id,
                ipAddress: agent.ipAddress || 'N/A',
                os: agent.os || 'N/A',
                status: agent.status || 'OFFLINE',
                maxSpeed: agent.maxSpeed || null,
                qualityStatus: agent.qualityStatus || existing.qualityStatus || 'NORMAL',
                rxRate: existing.rxRate || '0.0',
                txRate: existing.txRate || '0.0',
                latency: existing.latency ?? null,
                packetLoss: existing.packetLoss || 0
            });
        });

        agentsLoaded = true;
        if (render) renderDashboard();
    } catch (err) {
        console.error("Lỗi kết nối REST API agents:", err);
    }
}

// Helper: đăng ký kênh metrics riêng cho từng Agent (chỉ đăng ký 1 lần)
function subscribeToAgentMetrics(agentId) {
    if (!stompClient || !stompClient.connected || !agentId) return;
    if (subscribedMetricAgents.has(agentId)) return;

    subscribedMetricAgents.add(agentId);
    stompClient.subscribe(`/user/queue/metrics/${agentId}`, function (messageOutput) {
        try {
            const data = JSON.parse(messageOutput.body);
            updateAgentMetric(data);
        } catch (e) {
            console.error("Lỗi parse metric WebSocket:", e);
        }
    });
}

// Kết nối WebSocket STOMP (cô lập theo từng Admin)
function connectWebSocket() {
    // Lần đầu mở trang chỉ hiện "Đang kết nối…"; khi kết nối lại thì giữ trạng thái mất kết nối
    if (!stompClient) updateWsStatusUI('connecting');

    if (typeof SockJS === 'undefined' || typeof Stomp === 'undefined') return;

    const socket = new SockJS('/ws-network-monitor');
    stompClient = Stomp.over(socket);
    stompClient.debug = null;
    subscribedMetricAgents.clear();

    stompClient.connect({}, function (frame) {
        updateWsStatusUI(true);

        // 1. Nhận cập nhật trạng thái Agent (ONLINE/OFFLINE/WARNING) CHỈ của Admin đang đăng nhập
        stompClient.subscribe('/user/queue/agents', function (messageOutput) {
            try {
                const payload = JSON.parse(messageOutput.body);

                const upsertAgent = (agent) => {
                    const id = agent.agentId || agent.id;
                    if (!id) return;
                    // Agent đã bị xóa -> bỏ khỏi danh sách
                    if (agent.deleted) {
                        agentDataStore.delete(id);
                        return;
                    }
                    let existing = agentDataStore.get(id);
                    if (existing) {
                        if (agent.status) existing.status = agent.status;
                        existing.maxSpeed = agent.maxSpeed || null;
                        if (agent.qualityStatus) existing.qualityStatus = agent.qualityStatus;
                        if (agent.hostname) existing.hostname = agent.hostname;
                        if (agent.ipAddress) existing.ipAddress = agent.ipAddress;
                        if (agent.os) existing.os = agent.os;
                    } else {
                        agentDataStore.set(id, {
                            agentId: id,
                            hostname: agent.hostname || id,
                            ipAddress: agent.ipAddress || 'N/A',
                            os: agent.os || 'N/A',
                            status: agent.status || 'ONLINE',
                            maxSpeed: agent.maxSpeed || null,
                            qualityStatus: agent.qualityStatus || 'NORMAL',
                            rxRate: '0.0',
                            txRate: '0.0',
                            latency: null,
                            packetLoss: 0
                        });
                    }
                    // Nếu có Agent mới vừa REGISTER vào Admin này thì tự động subscribe metrics cho nó
                    subscribeToAgentMetrics(id);
                };

                if (Array.isArray(payload)) {
                    payload.forEach(upsertAgent);
                } else if (payload && (payload.agentId || payload.id)) {
                    upsertAgent(payload);
                }

                updateSummaryCards();
                renderDashboard();
            } catch (err) {
                console.error("Lỗi parse dữ liệu từ /user/queue/agents:", err);
                fetchInitialAgents();
            }
        });

        // 2. Lần đầu: chờ lần nạp ban đầu; kết nối lại: nạp lại danh sách (có thể đã đổi lúc mất kết nối).
        //    Sau đó đăng ký kênh metrics của từng Agent
        const reload = initialLoad || fetchInitialAgents();
        initialLoad = null;
        reload.then(() => {
            agentDataStore.forEach((_, agentId) => subscribeToAgentMetrics(agentId));
        });

    }, function (error) {
        updateWsStatusUI(false);
        setTimeout(connectWebSocket, 5000);
    });
}

// Xử lý gói tin metric từ WebSocket
function updateAgentMetric(data) {
    if (!data) return;
    
    const targetAgentId = data.agentId || (data.agent ? data.agent.agentId : null);
    if (!targetAgentId) return;

    let existing = agentDataStore.get(targetAgentId);
    if (!existing) {
        existing = {
            agentId: targetAgentId,
            hostname: targetAgentId,
            ipAddress: 'N/A',
            os: 'N/A',
            status: 'ONLINE',
            maxSpeed: null,
            qualityStatus: 'NORMAL'
        };
    }

    if (data.agent) {
        if (data.agent.maxSpeed) existing.maxSpeed = data.agent.maxSpeed;
        if (data.agent.qualityStatus) existing.qualityStatus = data.agent.qualityStatus;
    }

    const m = data.metrics || data;
    if (m) {
        setMetricValues(existing, m);
    }

    existing.status = 'ONLINE';
    agentDataStore.set(targetAgentId, existing);

    updateSingleAgentRow(existing);
    updateSummaryCards();
}

// Cập nhật trực tiếp 1 dòng trên bảng DOM
function updateSingleAgentRow(agent) {
    const tr = document.getElementById(`row-agent-${agent.agentId}`);
    if (!tr) {
        // Chỉ vẽ lại bảng khi dòng này đáng lẽ phải hiện (bị bộ lọc ẩn thì bỏ qua, tránh vẽ lại mỗi giây)
        if (matchesFilters(agent)) renderDashboard();
        return;
    }

    const isOnline = agent.status === 'ONLINE';
    const qualityStatus = checkAgentQualityStatus(agent);

    const dot = tr.querySelector('.dot-status');
    if (dot) dot.className = `dot-status ${isOnline ? 'dot-online' : 'dot-offline'}`;

    const statusText = tr.querySelector('.status-text-val');
    if (statusText) {
        statusText.innerText = agent.status;
        statusText.style.color = isOnline ? '#059669' : '#6b7280';
    }

    const rxCell = tr.querySelector('.cell-rx');
    if (rxCell) rxCell.innerText = agent.rxRate || '0.0';

    const txCell = tr.querySelector('.cell-tx');
    if (txCell) txCell.innerText = agent.txRate || '0.0';

    const latencyCell = tr.querySelector('.cell-latency');
    if (latencyCell) latencyCell.innerText = agent.latency ?? '-';

    const lossCell = tr.querySelector('.cell-loss');
    if (lossCell) lossCell.innerText = (agent.packetLoss || 0) + '%';

    const qualityCell = tr.querySelector('.cell-quality');
    if (qualityCell) {
        if (qualityStatus === 'CRITICAL') {
            qualityCell.innerHTML = `<span class="badge-critical">Critical</span>`;
        } else if (qualityStatus === 'WARNING') {
            qualityCell.innerHTML = `<span class="badge-warning">Warning</span>`;
        } else {
            qualityCell.innerHTML = `<span class="badge-normal">Normal</span>`;
        }
    }
}

// Cập nhật các thẻ thống kê tổng quan
function updateSummaryCards() {
    let totalCount = agentDataStore.size;
    let onlineCount = 0;
    let offlineCount = 0;
    let totalRx = 0;
    let totalTx = 0;
    let exceededCount = 0; // Tổng số Agent vượt ngưỡng (CRITICAL + WARNING)

    agentDataStore.forEach(agent => {
        if (agent.status === 'ONLINE') {
            onlineCount++;
        } else {
            offlineCount++;
            return; // Agent OFFLINE: không cộng băng thông cũ, không tính là "vượt ngưỡng"
        }

        totalRx += parseFloat(agent.rxRate || 0);
        totalTx += parseFloat(agent.txRate || 0);

        // Đọc chất lượng từ CSDL REST API hoặc hàm kiểm tra
        const quality = (agent.qualityStatus || checkAgentQualityStatus(agent) || 'NORMAL').toUpperCase();

        // Đếm tổng nếu chất lượng ở mức WARNING hoặc CRITICAL
        if (quality === 'CRITICAL' || quality === 'WARNING') {
            exceededCount++;
        }
    });

    // 1. Tổng số Agent
    const elTotal = document.getElementById('metric-total');
    if (elTotal) elTotal.innerText = totalCount;

    // 2. Số Agent Online
    const elOnline = document.getElementById('metric-online');
    if (elOnline) elOnline.innerText = onlineCount;

    // 3. Số Agent Offline
    const elOffline = document.getElementById('metric-offline');
    if (elOffline) elOffline.innerText = offlineCount;

    // 4. Tổng băng thông (RX + TX); rê chuột để xem riêng từng chiều
    const elRx = document.getElementById('metric-rx-total');
    if (elRx) {
        elRx.innerText = (totalRx + totalTx).toFixed(1);
        elRx.title = 'RX ' + totalRx.toFixed(1) + ' MB/s · TX ' + totalTx.toFixed(1) + ' MB/s';
    }

    // 5. Cập nhật thẻ Agent vượt ngưỡng
    const elExceeded = document.getElementById('metric-warning');
    if (elExceeded) {
        elExceeded.innerText = exceededCount;
    }
}

// Vẽ lại toàn bộ bảng danh sách
function renderDashboard() {
    const tbody = document.getElementById('agent-table-body');
    if (!tbody) return;

    tbody.innerHTML = '';

    const filterIpVal = document.getElementById('filter-ip');
    const filterOsVal = document.getElementById('filter-os');
    const filterStatusVal = document.getElementById('filter-status');

    const filterIp = filterIpVal ? filterIpVal.value.toLowerCase().trim() : '';
    const filterOs = filterOsVal ? filterOsVal.value.toLowerCase() : '';
    const filterStatus = filterStatusVal ? filterStatusVal.value : '';

    updateSummaryCards();
    updateSortIndicators();

    orderedAgents().forEach(agent => {
        const isOnline = agent.status === 'ONLINE';

        // Lọc theo bộ lọc giao diện
        if (!matchesFilters(agent, filterIp, filterOs, filterStatus)) return;

        const tr = document.createElement('tr');
        tr.id = `row-agent-${agent.agentId}`;
        // Bấm vào dòng để mở trang chi tiết của đúng Agent đó
        tr.style.cursor = 'pointer';
        tr.title = 'Xem chi tiết';
        tr.addEventListener('click', () => {
            window.location.href = 'chitietAgent.html?agentId=' + encodeURIComponent(agent.agentId);
        });

        // 1. Xử lý các chỉ số số liệu 
        const rxText = isOnline ? (agent.rxRate !== undefined ? agent.rxRate : '0.0') : '-';
        const txText = isOnline ? (agent.txRate !== undefined ? agent.txRate : '0.0') : '-';
        const latencyText = isOnline ? (agent.latency ?? '-') : '-';
        const lossText = isOnline ? `${agent.packetLoss !== undefined ? agent.packetLoss : 0}%` : '-';

        // 2. Xử lý cột Chất lượng
        let qualityBadgeHtml = `-`;

        if (isOnline) {
            // Lấy qualityStatus trực tiếp từ CSDL hoặc dùng hàm kiểm tra
            const qualityStatus = (agent.qualityStatus || checkAgentQualityStatus(agent) || 'NORMAL').toUpperCase();

            if (qualityStatus === 'CRITICAL') {
                qualityBadgeHtml = `<span class="badge-critical">Critical</span>`;
            } else if (qualityStatus === 'WARNING') {
                qualityBadgeHtml = `<span class="badge-warning">Warning</span>`;
            } else {
                qualityBadgeHtml = `<span class="badge-normal">Normal</span>`;
            }
        }

        tr.innerHTML = `
            <td>
                <div class="status-indicator">
                    <span class="dot-status ${isOnline ? 'dot-online' : 'dot-offline'}"></span>
                    <span class="status-text-val" style="color: ${isOnline ? '#059669' : '#6b7280'}; font-weight: 600;">${escapeHtml(agent.status)}</span>
                </div>
            </td>
            <td>
                <div style="font-weight: 700;" title="Agent ID: ${escapeHtml(agent.agentId)}">${escapeHtml(agent.hostname || 'Unknown')}</div>
            </td>
            <td style="font-family: monospace;">${escapeHtml(agent.ipAddress || '-')}</td>
            <td>${escapeHtml(agent.os || '-')}</td>
            <td class="text-right cell-rx" style="font-weight: 600;">${rxText}</td>
            <td class="text-right cell-tx" style="font-weight: 600;">${txText}</td>
            <td class="text-right cell-latency" style="font-weight: 600;">${latencyText}</td>
            <td class="text-right cell-loss" style="font-weight: 600;">${lossText}</td>
            <td class="text-center cell-quality">${qualityBadgeHtml}</td>
        `;

        tbody.appendChild(tr);
    });

    if (!tbody.children.length && agentsLoaded) renderEmptyState(tbody);
}

// Bảng trống: tài khoản chưa có Agent -> hướng dẫn kết nối; có Agent nhưng bị lọc hết -> nút xóa bộ lọc
function renderEmptyState(tbody) {
    const tr = document.createElement('tr');
    tr.className = 'empty-row';
    const td = document.createElement('td');
    td.colSpan = 9;

    if (agentDataStore.size === 0) {
        const host = escapeHtml(location.hostname);
        td.innerHTML = `
            <div class="empty-state">
                <div class="empty-title">Chưa có Agent nào</div>
                <ol class="empty-steps">
                    <li>Bấm <button type="button" class="empty-btn" id="empty-token-btn">Token</button> để lấy Agent Token của tài khoản.</li>
                    <li>Chạy Agent trên máy cần giám sát với token đó và địa chỉ Server <code>${host}</code> (cổng TCP 9999).</li>
                    <li>Agent kết nối thành công sẽ tự xuất hiện tại đây.</li>
                </ol>
            </div>`;
        td.querySelector('#empty-token-btn').addEventListener('click', (e) => {
            e.stopPropagation(); // không để sự kiện lan ra document làm đóng khung Token vừa mở
            document.getElementById('account-token-btn')?.click();
        });
    } else {
        td.innerHTML = `
            <div class="empty-state">
                <div class="empty-title">Không có Agent nào khớp bộ lọc</div>
                <button type="button" class="empty-btn" id="empty-reset-btn">Xóa bộ lọc</button>
            </div>`;
        td.querySelector('#empty-reset-btn').addEventListener('click', resetFilters);
    }

    tr.appendChild(td);
    tbody.appendChild(tr);
}

function matchesFilters(agent, ip, os, status) {
    if (ip === undefined) {
        ip = (document.getElementById('filter-ip')?.value || '').toLowerCase().trim();
        os = (document.getElementById('filter-os')?.value || '').toLowerCase();
        status = document.getElementById('filter-status')?.value || '';
    }
    if (ip && !String(agent.ipAddress || '').toLowerCase().includes(ip)) return false;
    if (os && !String(agent.os || '').toLowerCase().includes(os)) return false;
    if (status && agent.status !== status) return false;
    if (onlyExceeded && !['CRITICAL', 'WARNING'].includes(agentQuality(agent))) return false;
    return true;
}

function resetFilters() {
    const ipInput = document.getElementById('filter-ip');
    if (ipInput) ipInput.value = '';

    const osSelect = document.getElementById('filter-os');
    if (osSelect) osSelect.value = '';

    const statusSelect = document.getElementById('filter-status');
    if (statusSelect) statusSelect.value = '';

    onlyExceeded = false;
    renderDashboard();
}

document.addEventListener('DOMContentLoaded', () => {
    // Kiểm tra và hiển thị Toast nếu có thông báo từ trang Chi tiết chuyển sang
    const toastMsg = sessionStorage.getItem("toast_msg");
    const toastType = sessionStorage.getItem("toast_type") || "success";

    if (toastMsg) {
        if (typeof showToast === "function") {
            showToast(toastMsg, toastType);
        }
        // Xóa thông báo khỏi lưu trữ để không bị lặp lại khi refresh trang
        sessionStorage.removeItem("toast_msg");
        sessionStorage.removeItem("toast_type");
    }
});