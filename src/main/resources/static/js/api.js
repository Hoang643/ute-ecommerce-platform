// Authenticated JSON calls that surface the server's message.
export const token = () => sessionStorage.getItem('ute-access');

export function toLogin() {
    sessionStorage.removeItem('ute-access');
    sessionStorage.removeItem('ute-user-id');
    location.replace('/login?next=' + encodeURIComponent(location.pathname + location.search));
}

export async function api(path, method = 'GET', body) {
    const headers = {};
    if (token()) headers.Authorization = 'Bearer ' + token();
    if (body) headers['Content-Type'] = 'application/json';
    const response = await fetch('/api' + path, {method, headers, body:body && JSON.stringify(body)});
    if (response.status === 401) {
        toLogin();
        throw new Error('Vui lòng đăng nhập lại.');
    }
    const text = await response.text();
    let data = null;
    try { data = text ? JSON.parse(text) : null; } catch { /* non-JSON error page */ }
    if (!response.ok) {
        throw new Error(data?.message || (response.status === 403 ? 'Tài khoản không có quyền thực hiện.'
            : 'Không thể hoàn tất yêu cầu. Vui lòng thử lại.'));
    }
    return data;
}

export const escapeText = value => String(value ?? '').replace(/[&<>"']/g, c => ({
    '&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;'
})[c]);
export const dateTime = value => new Date(value)
    .toLocaleString('vi-VN', {dateStyle:'short', timeStyle:'short'});
