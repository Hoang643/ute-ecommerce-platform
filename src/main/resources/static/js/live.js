// One socket per page. Pages listen for "live" events; notifications also appear in the header.
import {announce} from './site.js';

let delay = 1000;

function connect() {
    const access = sessionStorage.getItem('ute-access');
    if (!access) return;
    const socket = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    socket.onopen = () => {
        socket.send(access);
        delay = 1000;
        window.dispatchEvent(new Event('live-open'));
    };
    socket.onmessage = event => {
        const message = JSON.parse(event.data);
        if (message.type === 'notification') announce(message.data.title + ' — ' + message.data.content);
        window.dispatchEvent(new CustomEvent('live', {detail:message}));
    };
    socket.onclose = event => {
        if (event.code === 1008) return; // The server rejected the session.
        setTimeout(connect, delay);
        delay = Math.min(delay * 2, 30000);
    };
}

connect();
