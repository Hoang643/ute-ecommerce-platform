import {api, token, toLogin, escapeText as esc, dateTime} from './api.js';

const el = id => document.getElementById(id);
const names = {PENDING:'Chờ xác nhận', CONFIRMED:'Đã xác nhận', PROCESSING:'Đang chuẩn bị', SHIPPING:'Đang giao',
    DELIVERED:'Đã giao', COMPLETED:'Hoàn thành', CANCELLED:'Đã hủy', RETURNED:'Đã trả hàng'};
const following = {PENDING:'CONFIRMED', CONFIRMED:'PROCESSING', PROCESSING:'SHIPPING', SHIPPING:'DELIVERED'};
const money = value => Number(value).toLocaleString('vi-VN') + ' ₫';
let page = 0;
let carriers = [];
const fail = error => el('status').textContent = error.message;

function controls(order) {
    const to = following[order.status];
    const waiting = order.paymentMethod === 'QR' && order.paymentStatus !== 'PAID';
    if (!to) return '';
    if (waiting) return '<p>Đang chờ quản trị viên xác nhận chuyển khoản.</p>';
    const shipping = to === 'SHIPPING' ? `<select class="form-select w-auto" name="carrier" required>
        ${carriers.map(c => `<option value="${esc(c.code)}">${esc(c.name)}</option>`).join('')}</select>
        <input class="form-control w-auto" name="trackingNumber" required maxlength="100" placeholder="Mã vận đơn">` : '';
    const cancel = order.paymentMethod === 'COD' && order.status !== 'SHIPPING'
        ? '<button type="button" class="btn btn-outline-danger" data-cancel>Hủy đơn</button>' : '';
    return `<form class="d-flex flex-wrap gap-2" data-advance="${to}">${shipping}
        <button class="btn btn-warning">Chuyển sang: ${names[to]}</button>${cancel}</form>`
        + (order.status === 'SHIPPING' ? `<form class="d-flex flex-wrap gap-2 mt-2" data-track>
            <input class="form-control w-auto" name="location" maxlength="255" placeholder="Vị trí">
            <input class="form-control w-auto" name="description" maxlength="500" required placeholder="Cập nhật hành trình">
            <button class="btn btn-outline-secondary">Thêm cập nhật</button></form>` : '');
}

async function orders() {
    const query = new URLSearchParams({page});
    if (el('filter').value) query.set('status', el('filter').value);
    const data = await api('/seller/orders?' + query);
    el('orders').innerHTML = data.items.map(o => `<article class="card card-body mb-3" data-id="${o.id}">
        <div class="d-flex justify-content-between"><strong>${esc(o.code)}</strong>
            <span class="badge text-bg-secondary">${names[o.status]}</span></div>
        <small>${esc(dateTime(o.createdAt))} · ${esc(o.paymentMethod)} · ${money(o.total)}</small>
        <div>${esc(o.receiverName)} · ${esc(o.receiverPhone)} · ${esc(o.address)}</div>
        ${o.note ? `<div>Ghi chú: ${esc(o.note)}</div>` : ''}
        <ul>${o.items.map(i => `<li>${esc(i.name)} ${esc(i.variant || i.sku)} × ${i.quantity} — ${money(i.total)}</li>`).join('')}</ul>
        ${o.carrier ? `<div>${esc(o.carrier)} · ${esc(o.trackingNumber)}</div>` : ''}
        ${controls(o)}</article>`).join('') || '<p>Chưa có đơn hàng.</p>';
    el('previous').hidden = page === 0;
    el('next').hidden = !data.hasNext;
}

async function reviews() {
    const data = await api('/seller/reviews');
    el('reviews').innerHTML = data.items.map(r => `<article class="card card-body mb-2">
        <strong>${esc(r.product)} · ${r.rating} ★ · ${esc(r.customer)}</strong><p>${esc(r.comment)}</p>
        ${r.reply ? `<p>Đã phản hồi: ${esc(r.reply)}</p>` : `<form class="d-flex gap-2" data-reply="${r.id}">
            <input class="form-control" name="reply" maxlength="2000" required placeholder="Phản hồi của shop">
            <button class="btn btn-outline-secondary">Gửi</button></form>`}</article>`).join('') || '<p>Chưa có đánh giá.</p>';
}

async function act(operation) {
    el('status').textContent = '';
    try {
        await operation();
        await Promise.all([orders(), reviews()]);
    } catch (error) { fail(error); }
}

const route = element => '/seller/orders/' + element.closest('[data-id]').dataset.id;
el('orders').onsubmit = event => {
    event.preventDefault();
    const form = event.target;
    const fields = Object.fromEntries(new FormData(form));
    if (form.dataset.advance) act(() => api(route(form) + '/status','PUT',{...fields, status:form.dataset.advance}));
    else act(() => api(route(form) + '/tracking','POST',fields));
};
el('orders').onclick = event => {
    const button = event.target.closest('[data-cancel]');
    if (button && confirm('Hủy đơn này?')) act(() => api(route(button) + '/status','PUT',{status:'CANCELLED'}));
};
el('reviews').onsubmit = event => {
    event.preventDefault();
    const form = event.target;
    act(() => api('/seller/reviews/' + form.dataset.reply + '/reply','PUT',{reply:form.elements.reply.value}));
};
el('filter').innerHTML = '<option value="">Tất cả</option>'
    + Object.entries(names).map(([key,text]) => `<option value="${key}">${text}</option>`).join('');
el('filter').onchange = () => { page = 0; act(async () => {}); };
el('previous').onclick = () => { page--; act(async () => {}); };
el('next').onclick = () => { page++; act(async () => {}); };
window.addEventListener('live', event => {
    // Do not wipe a form the seller is filling in.
    if (event.detail.type === 'notification' && !el('orders').contains(document.activeElement)) orders().catch(fail);
});

async function init() {
    if (!token()) return toLogin();
    carriers = await api('/seller/carriers');
    await act(async () => {});
}
init().catch(fail);
