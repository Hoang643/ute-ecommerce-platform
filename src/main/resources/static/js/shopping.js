import {cartRows, saveCart, syncCart, storageKey} from './basket.js';
import {api, token, toLogin} from './api.js';

const el = name => document.getElementById('sh-' + name);
const cart = location.pathname === '/cart';
const checkout = location.pathname === '/checkout';
const success = location.pathname === '/order-success';
const moneyFormat = new Intl.NumberFormat('vi-VN', {style:'currency', currency:'VND', maximumFractionDigits:2});
const money = amount => moneyFormat.format(amount);
const count = items => items.reduce((sum, row) => sum + row.quantity, 0);
let rows = [];
let delivery = 'standard';
let version = '';
const requestId = Array.from(crypto.getRandomValues(new Uint8Array(16)), b => b.toString(16).padStart(2,'0')).join('');
let busy = false;

function node(tag, text = '', style = '') {
    const item = document.createElement(tag);
    item.textContent = text;
    if (style) item.className = style;
    return item;
}

function icon(name) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg','svg');
    const use = document.createElementNS(svg.namespaceURI,'use');
    use.setAttribute('href','#sh-' + name);
    svg.setAttribute('aria-hidden','true');
    svg.append(use);
    return svg;
}

function media(row) {
    const frame = node('span','','sh-photo');
    frame.append(icon('bag'));
    if (typeof row.imageUrl === 'string' && /^https:\/\//i.test(row.imageUrl)) {
        const img = new Image();
        img.referrerPolicy = 'no-referrer';
        img.alt = '';
        img.onerror = () => frame.replaceChildren(icon('bag'));
        frame.replaceChildren(img);
        img.src = row.imageUrl;
    }
    return frame;
}

function empty(message, link, action) {
    el('status').textContent = '';
    el('layout').hidden = true;
    el('empty').hidden = false;
    el('empty-title').textContent = message;
    el('empty-link').href = link;
    el('empty-link').textContent = action;
}

// Current prices and availability come only from the published catalog.
async function refresh(items) {
    const details = new Map();
    for (const {id} of items) {
        if (details.has(id)) continue;
        details.set(id, fetch('/api/catalog/products/' + id).then(response => {
            if (response.status === 404) return null;
            if (!response.ok) throw new Error('Không thể kiểm tra tồn kho.');
            return response.json();
        }));
    }
    return Promise.all(items.map(async row => {
        const product = await details.get(row.id);
        const sku = product?.variants.find(v => v.id === row.variantId && v.status === 'ACTIVE');
        if (!sku) return {...row, available:0, unavailable:true};
        return {...row, name:product.name, shopName:product.shopName, shopId:product.shopId, variant:sku.name || sku.sku,
            price:sku.price, available:sku.availableQuantity, imageUrl:sku.imageUrl || product.images[0]?.imageUrl};
    }));
}

function action(label, title, handler) {
    const button = node('button', label);
    button.type = 'button';
    button.setAttribute('aria-label', title);
    button.onclick = handler;
    return button;
}

function commit(change) {
    if (version !== JSON.stringify(cartRows())) {
        location.reload();
        return;
    }
    el('error').textContent = '';
    const next = change(rows);
    try {
        saveCart(next);
        version = JSON.stringify(cartRows());
        rows = next;
        renderCart();
    } catch (error) {
        el('error').textContent = error.message;
    }
}

function choose(box, members) {
    box.type = 'checkbox';
    const selected = members.filter(r => r.selected);
    box.checked = selected.length === members.length;
    box.indeterminate = selected.length > 0 && !box.checked;
    box.onchange = () => commit(items => items.map(r => members.includes(r) ? {...r,selected:box.checked} : r));
    return box;
}

function remove(members) {
    if (confirm('Xóa ' + count(members) + ' sản phẩm khỏi giỏ hàng?')) {
        commit(items => items.filter(row => !members.includes(row)));
    }
}

function quantityPicker(row) {
    const picker = node('div','','sh-picker');
    const input = node('input');
    input.type = 'number';
    input.min = '1';
    input.max = row.available;
    input.value = row.quantity;
    input.disabled = !row.available;
    input.setAttribute('aria-label','Số lượng ' + row.name);
    const change = quantity => {
        if (!Number.isInteger(quantity) || quantity < 1 || quantity > row.available) {
            input.value = row.quantity;
            el('error').textContent = 'Chọn số lượng từ 1 đến ' + row.available + ' cho ' + row.name + '.';
            return;
        }
        commit(items => items.map(r => r === row ? {...r,quantity} : r));
    };
    input.onchange = () => change(input.valueAsNumber);
    input.onkeydown = event => { if (event.key === 'Enter') input.blur(); };
    const down = action('−', 'Giảm số lượng ' + row.name, () => change(Math.min(row.available, row.quantity - 1)));
    const up = action('+', 'Tăng số lượng ' + row.name, () => change(row.quantity + 1));
    down.disabled = row.quantity <= 1 || !row.available;
    up.disabled = row.quantity >= row.available;
    picker.append(down, input, up);
    return picker;
}

function itemLine(row, editable) {
    const line = node('div','',editable ? 'sh-item' : 'sh-line');
    const info = node('div','','sh-info');
    const title = node(row.unavailable ? 'strong' : 'a', row.name);
    if (!row.unavailable) title.href = '/products/' + row.id + '?variant=' + row.variantId;
    const detail = [row.variant, editable ? null : 'SL ' + row.quantity].filter(Boolean).join(' · ');
    info.append(title,node('small',detail));
    if (editable) {
        const box = choose(node('input'),[row]);
        box.setAttribute('aria-label','Chọn ' + row.name + ' ' + (row.variant || ''));
        const removeRow = action('', 'Xóa ' + row.name, () => remove([row]));
        removeRow.className = 'sh-remove';
        removeRow.append(icon('bin'));
        info.append(node('small', row.unavailable ? '' : money(row.price),'sh-price'));
        if (row.quantity > row.available) {
            info.append(node('small',row.unavailable ? 'Ngừng bán' : row.available ? 'Chỉ còn ' + row.available : 'Hết hàng','sh-warn'));
        }
        line.append(box,media(row),info,quantityPicker(row),node('strong', row.unavailable ? '—' : money(row.price * row.quantity)),removeRow);
    } else {
        line.append(media(row),info,node('strong',money(row.price * row.quantity)));
    }
    return line;
}

function renderCart() {
    const focus = document.activeElement;
    const focusLabel = focus.getAttribute('aria-label');
    const focusIndex = [...el('cart').querySelectorAll('[aria-label]')].indexOf(focus);
    const heading = node('span','(' + count(rows) + ' sản phẩm)');
    el('heading').replaceChildren('Giỏ hàng của bạn ',heading);
    if (!rows.length) return empty('Giỏ hàng của bạn đang trống','/products','Khám phá sản phẩm');
    choose(el('all'), rows);
    const selected = rows.filter(row => row.selected);
    el('remove').disabled = !selected.length;
    el('remove').onclick = () => remove(selected);
    const groups = new Map();
    for (const row of rows) {
        if (!groups.has(row.shopName)) groups.set(row.shopName,[]);
        groups.get(row.shopName).push(row);
    }
    el('shops').replaceChildren();
    for (const [name, members] of groups) {
        const section = node('section','','sh-panel');
        const label = node('label','','sh-store');
        label.append(choose(node('input'), members),icon('store'),node('span',name));
        section.append(label,...members.map(row => itemLine(row,true)));
        el('shops').append(section);
    }
    const invalid = selected.some(row => row.quantity > row.available);
    el('next').disabled = !selected.length || invalid;
    if (invalid) el('error').textContent = 'Hãy chỉnh số lượng hoặc bỏ chọn sản phẩm không đủ hàng.';
    recalculate();
    const replacement = el('cart').querySelectorAll('[aria-label]')[focusIndex];
    if (replacement && replacement.getAttribute('aria-label') === focusLabel) replacement.focus({preventScroll:true});
}

const goods = items => items.reduce((sum,row) => sum + Math.round(row.price * 100) * row.quantity, 0) / 100;

function recalculate() {
    const items = rows.filter(r => r.selected && !r.unavailable);
    const subtotal = goods(items);
    // One parcel and one delivery fee for each shop.
    const parcels = new Set(items.map(r => r.shopId)).size;
    const fee = cart ? 0 : (delivery === 'express' ? 45000 : 30000) * parcels;
    el('subtotal').textContent = money(subtotal);
    el('fee').textContent = cart ? 'Tính khi thanh toán' : money(fee) + (parcels > 1 ? ' (' + parcels + ' shop)' : '');
    el('total').textContent = money(subtotal + fee);
    return subtotal + fee;
}

function summaryLines() {
    el('lines').hidden = false;
    el('lines').replaceChildren(...rows.map(row => itemLine(row,false)));
    recalculate();
}

async function renderSuccess() {
    await (await import('./pay.js')).showPayment();
}

async function finish(event) {
    event.preventDefault();
    if (busy) return;
    busy = true;
    el('submit').disabled = true;
    el('error').textContent = '';
    try {
        const current = await refresh(rows);
        if (version !== JSON.stringify(cartRows()) || current.some((row,i) => row.quantity > row.available || row.price !== rows[i].price)) {
            throw new Error('Giỏ hàng, giá hoặc tồn kho đã thay đổi. Vui lòng quay lại giỏ hàng để kiểm tra.');
        }
        const fields = Object.fromEntries(new FormData(el('checkout')));
        const placed = await api('/customer/orders', 'POST', {
            ...fields, requestId, expectedTotal: recalculate(),
            items: rows.map(row => ({variantId:row.variantId, quantity:row.quantity}))
        });
        const ordered = new Set(rows.map(row => row.variantId));
        saveCart(cartRows().filter(row => !ordered.has(row.variantId)));
        location.assign('/order-success?order=' + placed.id);
    } catch (error) {
        el('error').textContent = error.message || 'Không thể đặt hàng. Vui lòng thử lại.';
        el('submit').disabled = false;
        busy = false;
    }
}

async function prefill() {
    const addresses = await api('/customer/addresses');
    const preferred = addresses.find(a => a.isDefault) || addresses[0];
    if (!preferred) return;
    const form = el('checkout').elements;
    for (const key of ['receiverName','receiverPhone','province','district','ward','addressDetail']) {
        if (!form[key].value) form[key].value = preferred[key] || '';
    }
}

async function init() {
    const title = cart ? 'Giỏ hàng' : checkout ? 'Thanh toán' : 'Đặt hàng thành công';
    el('current').textContent = title;
    document.title = title + ' | UTECommerce';
    el('back-cart').hidden = cart;
    el('status').textContent = '';
    if (success) {
        await renderSuccess();
        return;
    }
    el('heading').textContent = cart ? 'Giỏ hàng của bạn' : 'Thanh toán đơn hàng';
    el('heading').hidden = false;
    if (checkout && !token()) return toLogin();
    el('status').textContent = 'Đang kiểm tra giá và tồn kho…';
    await syncCart().catch(() => {});
    const items = cartRows();
    version = JSON.stringify(items);
    rows = await refresh(cart ? items : items.filter(row => row.selected));
    el('status').textContent = '';
    el('layout').hidden = false;
    if (cart) {
        el('cart').hidden = false;
        el('next').hidden = false;
        el('next').onclick = () => location.assign('/checkout');
        renderCart();
    } else if (checkout) {
        if (!rows.length || rows.some(row => row.quantity > row.available)) {
            return empty('Chọn sản phẩm còn hàng trước khi thanh toán','/cart','Quay lại giỏ hàng');
        }
        el('checkout').hidden = false;
        el('submit').hidden = false;
        el('back').hidden = false;
        el('checkout').onchange = () => {
            delivery = el('checkout').elements.delivery.value;
            recalculate();
        };
        el('checkout').onsubmit = finish;
        summaryLines();
        prefill().catch(() => {});
    }
}

window.addEventListener('pageshow', event => { if (event.persisted) location.reload(); });
window.addEventListener('storage', event => {
    if (cart && event.key === storageKey('cart')) location.reload();
});
init().catch(() => empty('Chưa thể tải dữ liệu mua sắm',location.pathname,'Thử lại'));
