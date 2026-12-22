// Khung "Tài khoản" ở cuối sidebar (dùng chung cho mọi trang sau khi đăng nhập):
// hiển thị người dùng, xem / sao chép Agent Token và đăng xuất.
(function () {
    const css = `
    .account-box { margin-top: auto; padding: 14px 16px 18px; border-top: 1px solid var(--border-color); position: relative; }
    .account-user { display: flex; align-items: center; gap: 10px; }
    .account-avatar { width: 36px; height: 36px; border-radius: 50%; flex: 0 0 36px;
        background: var(--brand-teal); color: #fff; font-weight: 700; font-size: 15px;
        display: flex; align-items: center; justify-content: center; }
    .account-meta { min-width: 0; }
    .account-name { font-size: 14px; font-weight: 600; color: var(--text-primary); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .account-role { font-size: 11px; color: var(--text-secondary); }
    .account-actions { display: flex; gap: 6px; margin-top: 12px; }
    .account-actions button { flex: 1 1 auto; height: 32px; padding: 0 4px; white-space: nowrap; border-radius: 6px; font-size: 12px; font-weight: 600; cursor: pointer;
        border: 1px solid var(--border-color); background: var(--bg-card); color: var(--text-primary); }
    .account-actions button:hover { background: var(--bg-hover); }
    .account-actions .btn-logout { color: #dc2626; }
    .account-pop { display: none; position: absolute; left: 12px; right: 12px; bottom: calc(100% - 4px);
        background: var(--bg-card); border: 1px solid var(--border-color); border-radius: 10px;
        box-shadow: 0 10px 30px rgba(0,0,0,.15); padding: 12px; }
    .account-pop.open { display: block; }
    .account-pop strong { display: block; font-size: 12px; color: var(--text-primary); margin-bottom: 4px; }
    .account-pop p { font-size: 11px; color: var(--text-secondary); margin-bottom: 8px; line-height: 1.4; }
    .account-pop code { display: block; padding: 8px; border-radius: 6px; background: var(--bg-hover);
        border: 1px solid var(--border-color); font-family: Consolas, monospace; font-size: 12px;
        color: var(--text-primary); word-break: break-all; }
    .account-pop .btn-copy-token { margin-top: 8px; width: 100%; height: 30px; border-radius: 6px; cursor: pointer;
        border: none; background: var(--brand-teal); color: #fff; font-size: 12px; font-weight: 600; }
    .account-pop .btn-rotate-token { margin-top: 6px; width: 100%; height: 28px; border-radius: 6px; cursor: pointer;
        border: 1px solid var(--border-color); background: transparent; color: var(--text-secondary); font-size: 11px; }
    .account-pop .btn-rotate-token:hover { color: #dc2626; border-color: #dc2626; }
    .account-actions { gap: 6px; }
    .account-pop input { display: block; width: 100%; height: 30px; margin-bottom: 6px; padding: 0 8px; border-radius: 6px;
        border: 1px solid var(--border-color); background: var(--bg-hover); color: var(--text-primary); font-size: 12px; box-sizing: border-box; }
    .account-pop .pw-msg { font-size: 11px; margin-top: 6px; line-height: 1.4; word-break: break-word; }
    .account-pop .pw-msg.err { color: #dc2626; }
    .account-pop .pw-msg.ok { color: #16a34a; }
    .account-pop hr { border: none; border-top: 1px solid var(--border-color); margin: 12px 0 10px; }`;

    function el(tag, cls, text) {
        const e = document.createElement(tag);
        if (cls) e.className = cls;
        if (text !== undefined) e.textContent = text;
        return e;
    }

    async function init() {
        const sidebar = document.querySelector('.sidebar');
        if (!sidebar || document.querySelector('.account-box')) return;

        const style = document.createElement('style');
        style.textContent = css;
        document.head.appendChild(style);

        const box = el('div', 'account-box');
        const user = el('div', 'account-user');
        const avatar = el('div', 'account-avatar', '?');
        const meta = el('div', 'account-meta');
        const name = el('div', 'account-name', 'Đang tải...');
        const role = el('div', 'account-role', '');
        meta.append(name, role);
        user.append(avatar, meta);

        const actions = el('div', 'account-actions');
        const tokenBtn = el('button', '', 'Token');
        tokenBtn.type = 'button';
        tokenBtn.id = 'account-token-btn';
        tokenBtn.title = 'Agent Token';
        const pwBtn = el('button', '', 'Mật khẩu');
        pwBtn.type = 'button';
        const logoutBtn = el('button', 'btn-logout', 'Đăng xuất');
        logoutBtn.type = 'button';
        // Đăng xuất bằng POST kèm token CSRF (để trang khác không thể đăng xuất hộ người dùng)
        logoutBtn.addEventListener('click', () => window.postForm('/logout'));
        actions.append(tokenBtn, pwBtn, logoutBtn);

        const pop = el('div', 'account-pop');
        const code = el('code', '', '');
        const copyBtn = el('button', 'btn-copy-token', 'Sao chép');
        copyBtn.type = 'button';
        const rotateBtn = el('button', 'btn-rotate-token', 'Đổi token');
        rotateBtn.type = 'button';
        rotateBtn.addEventListener('click', async () => {
            if (!confirm('Cấp Agent Token mới?\n\nToken cũ sẽ không dùng được nữa. Các Agent đang chạy bằng token cũ ' +
                         'sẽ bị từ chối ở lần kết nối lại, cần cấu hình lại token mới cho chúng.')) return;
            try {
                const res = await fetch('/api/auth/token/rotate', { method: 'POST' });
                if (!res.ok) throw new Error();
                const data = await res.json();
                code.textContent = data.agentToken;
                rotateBtn.textContent = 'Đã cấp token mới';
            } catch (_) {
                rotateBtn.textContent = 'Đổi token thất bại';
            }
            setTimeout(() => (rotateBtn.textContent = 'Đổi token'), 2000);
        });
        pop.append(el('strong', '', 'Agent Token của bạn'),
                   el('p', '', 'Cấu hình cho Agent qua agent.token hoặc PBL4_AGENT_TOKEN.'),
                   code, copyBtn, rotateBtn);

        // --- Khung Mật khẩu: đổi mật khẩu của mình; SUPER_ADMIN đặt lại mật khẩu tạm cho tài khoản khác ---
        const pwPop = el('div', 'account-pop');
        const pwOwn = el('div');
        const curIn = el('input'); curIn.type = 'password'; curIn.placeholder = 'Mật khẩu hiện tại'; curIn.autocomplete = 'current-password';
        const newIn = el('input'); newIn.type = 'password'; newIn.placeholder = 'Mật khẩu mới (8+ ký tự, có chữ và số)'; newIn.autocomplete = 'new-password';
        const newIn2 = el('input'); newIn2.type = 'password'; newIn2.placeholder = 'Nhập lại mật khẩu mới'; newIn2.autocomplete = 'new-password';
        const pwSave = el('button', 'btn-copy-token', 'Đổi mật khẩu'); pwSave.type = 'button';
        const pwMsg = el('div', 'pw-msg');
        pwOwn.append(el('strong', '', 'Đổi mật khẩu'), curIn, newIn, newIn2, pwSave, pwMsg);
        const pwGoogle = el('p', '', 'Tài khoản Google không có mật khẩu riêng.');
        pwGoogle.style.display = 'none';

        const resetBox = el('div');
        resetBox.style.display = 'none';
        const resetIn = el('input'); resetIn.placeholder = 'Tên đăng nhập cần đặt lại';
        const resetBtn = el('button', 'btn-rotate-token', 'Cấp mật khẩu tạm'); resetBtn.type = 'button';
        const resetMsg = el('div', 'pw-msg');
        resetBox.append(el('hr'), el('strong', '', 'Đặt lại mật khẩu cho người quên'),
                        resetIn, resetBtn, resetMsg);
        pwPop.append(pwOwn, pwGoogle, resetBox);

        function showMsg(box, text, ok) { box.textContent = text; box.className = 'pw-msg ' + (ok ? 'ok' : 'err'); }
        async function postJson(url, body) {
            const res = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
            let data = {};
            try { data = await res.json(); } catch (_) { /* không có nội dung JSON */ }
            return { ok: res.ok, data };
        }

        pwSave.addEventListener('click', async () => {
            if (newIn.value !== newIn2.value) return showMsg(pwMsg, 'Hai lần nhập mật khẩu mới không khớp.', false);
            pwSave.disabled = true;
            try {
                const r = await postJson('/api/auth/password', { currentPassword: curIn.value, newPassword: newIn.value });
                if (r.ok) { showMsg(pwMsg, r.data.message || 'Đã đổi mật khẩu.', true); curIn.value = newIn.value = newIn2.value = ''; }
                else showMsg(pwMsg, r.data.error || 'Đổi mật khẩu thất bại.', false);
            } catch (_) { showMsg(pwMsg, 'Không kết nối được Server.', false); }
            pwSave.disabled = false;
        });
        resetBtn.addEventListener('click', async () => {
            const u = resetIn.value.trim();
            if (!u) return showMsg(resetMsg, 'Nhập tên đăng nhập.', false);
            if (!confirm('Đặt lại mật khẩu của "' + u + '"?\nMật khẩu cũ của tài khoản này sẽ không dùng được nữa.')) return;
            try {
                const r = await postJson('/api/auth/admin/reset-password', { username: u });
                if (r.ok) showMsg(resetMsg, 'Mật khẩu tạm của ' + r.data.username + ': ' + r.data.temporaryPassword, true);
                else showMsg(resetMsg, r.data.error || 'Không đặt lại được.', false);
            } catch (_) { showMsg(resetMsg, 'Không kết nối được Server.', false); }
        });

        function togglePop(target, e) {
            e.stopPropagation();
            const willOpen = !target.classList.contains('open');
            pop.classList.remove('open'); pwPop.classList.remove('open');
            if (willOpen) target.classList.add('open');
        }
        tokenBtn.addEventListener('click', (e) => togglePop(pop, e));
        pwBtn.addEventListener('click', (e) => togglePop(pwPop, e));
        pop.addEventListener('click', (e) => e.stopPropagation());
        pwPop.addEventListener('click', (e) => e.stopPropagation());
        document.addEventListener('click', () => { pop.classList.remove('open'); pwPop.classList.remove('open'); });
        copyBtn.addEventListener('click', async () => {
            try {
                await navigator.clipboard.writeText(code.textContent);
                copyBtn.textContent = 'Đã chép';
            } catch (_) {
                const r = document.createRange(); r.selectNodeContents(code);
                const s = window.getSelection(); s.removeAllRanges(); s.addRange(r);
                copyBtn.textContent = 'Nhấn Ctrl+C';
            }
            setTimeout(() => (copyBtn.textContent = 'Sao chép'), 1500);
        });

        box.append(pop, pwPop, user, actions);
        sidebar.appendChild(box);

        try {
            const res = await fetch('/api/auth/me', { headers: { 'Accept': 'application/json' } });
            if (!res.ok || !(res.headers.get('content-type') || '').includes('json')) {
                // Phiên đăng nhập đã hết hạn
                window.location.href = '/login.html';
                return;
            }
            const me = await res.json();
            name.textContent = me.fullName || me.username;
            name.title = me.username;
            role.textContent = me.role === 'SUPER_ADMIN' ? 'Quản trị cấp cao' : 'Quản trị viên';
            avatar.textContent = (me.fullName || me.username || '?').trim().charAt(0).toUpperCase();
            code.textContent = me.agentToken || '';
            if (me.google) { pwOwn.style.display = 'none'; pwGoogle.style.display = 'block'; }
            if (me.role === 'SUPER_ADMIN') resetBox.style.display = 'block';
        } catch (_) {
            name.textContent = 'Không tải được tài khoản';
        }
    }

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
    else init();
})();
