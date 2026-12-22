// Chống CSRF: Server đặt token vào cookie XSRF-TOKEN. Một trang web khác không đọc được cookie này,
// nên chỉ trang của hệ thống mới gửi kèm được token. File này phải được nạp TRƯỚC các script khác.
(function () {
    function csrfToken() {
        const m = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/);
        return m ? decodeURIComponent(m[1]) : '';
    }
    window.csrfToken = csrfToken;

    // Chống chèn mã (XSS): hostname, OS, IP... do Agent tự khai báo nên phải lọc trước khi đưa vào innerHTML
    window.escapeHtml = function (value) {
        return String(value ?? '').replace(/[&<>"'`]/g, c => ({
            '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;', '`': '&#96;'
        })[c]);
    };

    // Tự gắn header X-XSRF-TOKEN cho mọi fetch gửi dữ liệu (POST/PUT/DELETE...) tới chính Server
    const originalFetch = window.fetch.bind(window);
    window.fetch = function (input, init) {
        init = init || {};
        const method = (init.method || (input instanceof Request ? input.method : 'GET')).toUpperCase();
        const url = new URL(input instanceof Request ? input.url : input, window.location.href);
        if (!['GET', 'HEAD', 'OPTIONS'].includes(method) && url.origin === window.location.origin) {
            const headers = new Headers(init.headers || (input instanceof Request ? input.headers : undefined));
            headers.set('X-XSRF-TOKEN', csrfToken());
            init = Object.assign({}, init, { headers });
        }
        return originalFetch(input, init);
    };

    // "2026-12-21T10:15:30.123456" (LocalDateTime của Server, giờ địa phương) -> Date; null nếu không đọc được
    window.parseServerTime = function (value) {
        const m = String(value || '').match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})/);
        return m ? new Date(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]) : null;
    };

    // Gửi một form POST thật (dùng cho Đăng xuất), có kèm token
    window.postForm = function (action) {
        const f = document.createElement('form');
        f.method = 'POST';
        f.action = action;
        const i = document.createElement('input');
        i.type = 'hidden';
        i.name = '_csrf';
        i.value = csrfToken();
        f.appendChild(i);
        document.body.appendChild(f);
        f.submit();
    };
})();
