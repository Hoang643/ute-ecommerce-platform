import {api, token, toLogin} from './api.js';

const el = name => document.getElementById('sh-' + name);
const money = value => new Intl.NumberFormat('vi-VN', {style:'currency', currency:'VND'}).format(value);
let timer;

export async function showPayment() {
    const id = Number(new URLSearchParams(location.search).get('order'));
    if (!token()) return toLogin();
    if (!id) return location.replace('/account/orders');
    el('status').textContent = '';
    el('view-order').href = '/account/orders/' + id;
    el('copy-code').onclick = () => navigator.clipboard.writeText(el('order-code').textContent)
        .then(() => el('copied').textContent = 'Đã sao chép mã đơn.')
        .catch(() => el('copied').textContent = 'Hãy chọn mã để sao chép.');
    el('report').onclick = async () => {
        el('report').disabled = true;
        try {
            await api('/customer/orders/' + id + '/payment/report', 'POST');
            await load(id);
        } catch (error) {
            el('pay-note').textContent = error.message;
            el('report').disabled = false;
        }
    };
    window.addEventListener('live', () => load(id).catch(() => {}));
    await load(id);
}

async function load(id) {
    const pay = await api('/customer/orders/' + id + '/payment');
    clearTimeout(timer);
    const waiting = pay.method === 'QR' && pay.status === 'PENDING';
    const done = pay.status === 'PAID' || (pay.method === 'COD' && pay.status !== 'CANCELLED');
    const open = waiting && !pay.reported && pay.secondsLeft > 0;
    const title = done ? 'Đặt hàng thành công' : 'Thanh toán đơn hàng';
    el('current').textContent = title;
    document.title = title + ' | UTECommerce';
    el('order-code').textContent = pay.orderCode;
    el('success').hidden = !done;
    el('receipt').hidden = false;
    el('qr').hidden = !open;
    el('pay-title').textContent = done ? money(pay.amount)
        : open ? 'Quét mã để chuyển khoản'
        : waiting && pay.reported ? 'Đang chờ xác nhận tiền' : 'Đơn hàng đã hủy hoặc hết hạn';
    el('pay-note').textContent = done ? (pay.method === 'COD' ? 'Thanh toán khi nhận hàng.' : 'Đã nhận thanh toán.')
        : open ? 'Chỉ chuyển khi đồng hồ còn thời gian. Chuyển xong, bấm nút bên dưới.'
        : waiting && pay.reported ? 'Đơn ' + pay.orderCode + ' sẽ báo thành công ngay khi cửa hàng đối soát. Bạn không cần chuyển lại.'
        : 'Nếu bạn đã chuyển tiền, hãy liên hệ cửa hàng.';
    if (open) {
        if (el('qr-image').getAttribute('src') !== pay.qrUrl) el('qr-image').src = pay.qrUrl;
        el('qr-text').textContent = money(pay.amount) + ' · ' + pay.bankId.toUpperCase() + ' · '
            + pay.accountNumber + ' · ' + pay.accountName + ' · Nội dung: ' + pay.content;
        countdown(id, Date.now() + pay.secondsLeft * 1000, Date.now());
    } else if (waiting) {
        timer = setTimeout(() => load(id).catch(() => {}), 5000);
    }
}

function countdown(id, end, fetched) {
    const left = Math.max(0, Math.round((end - Date.now()) / 1000));
    el('countdown').textContent = String(Math.floor(left / 60)).padStart(2, '0') + ':' + String(left % 60).padStart(2, '0');
    // Refresh now and then, in case the order was confirmed or cancelled elsewhere.
    if (!left || Date.now() - fetched > 10000) timer = setTimeout(() => load(id).catch(() => countdown(id, end, Date.now())), 1000);
    else timer = setTimeout(() => countdown(id, end, fetched), 1000);
}
