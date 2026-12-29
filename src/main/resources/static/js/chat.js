import {api, token, toLogin, escapeText, dateTime} from './api.js';

const el = id => document.getElementById(id);
let selected = Number(new URLSearchParams(location.search).get('id')) || null;
const fail = error => el('status').textContent = error.message;

async function threads() {
    const rows = await api('/chat');
    el('threads').innerHTML = rows.map(row => `<button type="button" data-id="${row.id}"
        class="list-group-item list-group-item-action ${row.id === selected ? 'active' : ''}">${escapeText(row.title)}</button>`).join('')
        || '<p>Chưa có hội thoại. Mở trang sản phẩm và chọn “Nhắn tin với shop”.</p>';
}

async function messages() {
    if (!selected) return;
    const id = selected;
    const rows = await api('/chat/' + id + '/messages');
    if (id !== selected) return;
    el('messages').innerHTML = rows.map(m => `<div class="chat-msg ${m.mine ? 'mine' : ''}">
        <div class="chat-bubble">${escapeText(m.content)}</div>
        <small>${m.mine ? '' : escapeText(m.sender) + ' · '}${escapeText(dateTime(m.createdAt))}</small></div>`).join('');
    el('messages').scrollTop = el('messages').scrollHeight;
    el('send').hidden = false;
}

const reload = () => Promise.all([threads(), messages()]).catch(fail);

el('threads').onclick = event => {
    const button = event.target.closest('[data-id]');
    if (!button) return;
    selected = Number(button.dataset.id);
    history.replaceState(null,'','/account/chat?id=' + selected);
    reload();
};
el('send').onsubmit = async event => {
    event.preventDefault();
    const input = el('send').elements.content;
    const content = input.value.trim();
    if (!content) return;
    try {
        await api('/chat/' + selected + '/messages','POST',{content});
        input.value = '';
        el('status').textContent = '';
        await reload();
    } catch (error) { fail(error); }
};
window.addEventListener('live', event => { if (event.detail.type === 'message') reload(); });
window.addEventListener('live-open', reload); // Catch up after a reconnect.

if (token()) reload();
else toLogin();
