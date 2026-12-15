'use strict';
const el = id => document.getElementById(id);
let socket, heartbeat, user, attempt, chat, pending, timer, points, deadline;
function stopGame() {
    clearInterval(timer);
    timer = null;
    el('board').hidden = true;
    el('play').hidden = false;
}
function show(page) {
    stopGame();
    for (const id of ['home','room','wait','offline']) el(id).hidden = page !== id;
    el('notice').textContent = '';
    el('score').textContent = '等的时候，试试 30 秒反应挑战';
    if (page !== 'room') {
        el('log').replaceChildren();
        el('msg').value = '';
    }
}
function send(type, data = {}) {
    if (socket.readyState !== WebSocket.OPEN) return false;
    socket.send(JSON.stringify({type, ...data}));
    return true;
}
function reset() {
    attempt = chat = pending = null;
    show('home');
}
function receive({data}) {
    const e = JSON.parse(data);
    switch (e.type) {
        case 'connection.ready':
            user = e.userId;
            el('status').textContent = '● 已连接';
            el('start').disabled = false;
            heartbeat = setInterval(() => send('ping'), 10000);
            break;
        case 'match.waiting':
            if (attempt === e.attemptId && !pending && !chat) show('wait');
            break;
        case 'match.cancelled':
            if (attempt === e.attemptId) reset();
            break;
        case 'match.found':
            if (attempt !== e.attemptId) return;
            chat = e.chatId;
            if (pending === 'cancel') return;
            show('room');
            el('peer').textContent = '搭档 · ' + (e.peerCountryCode || '未知') + '（模拟）';
            el('log').replaceChildren();
            el('msg').value = '';
            el('form').hidden = el('leave').hidden = false;
            el('next').textContent = '下一位';
            el('msg').focus();
            break;
        case 'chat.message': {
            if (chat !== e.chatId) return;
            const bubble = document.createElement('div');
            bubble.textContent = e.text;
            if (e.senderId === user) bubble.className = 'mine';
            el('log').append(bubble);
            bubble.scrollIntoView({block:'nearest'});
            break;
        }
        case 'chat.ended':
            if (chat !== e.chatId) return;
            chat = null;
            if (pending === 'next') {
                pending = null;
                show('wait');
            } else if (pending) reset();
            else {
                attempt = null;
                el('peer').textContent = '对方已离开';
                el('form').hidden = el('leave').hidden = true;
                el('next').textContent = '再次匹配';
                el('msg').value = '';
            }
            break;
        case 'error':
            if (pending || !chat) socket.close();
            else el('notice').textContent = '操作失败 · ' + e.code;
    }
}
function connect() {
    reset();
    el('start').disabled = true;
    el('status').textContent = '正在连接';
    socket = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    socket.onmessage = receive;
    socket.onclose = () => {
        clearInterval(heartbeat);
        chat = attempt = pending = null;
        el('status').textContent = '已断开';
        show('offline');
    };
}
function match() {
    if (pending || (attempt && !chat)) return;
    attempt = Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-');
    if (chat) {
        pending = 'next';
        send('chat.next', {chatId:chat, attemptId:attempt});
    } else send('match.start', {attemptId:attempt});
}
el('start').onclick = el('next').onclick = match;
el('retry').onclick = connect;
el('cancel').onclick = () => {
    if (pending) return;
    pending = 'cancel';
    stopGame();
    send('match.cancel', {attemptId:attempt});
};
el('leave').onclick = () => {
    if (pending || !chat) return;
    pending = 'leave';
    send('chat.leave', {chatId:chat});
};
el('form').onsubmit = event => {
    event.preventDefault();
    const text = el('msg').value.trim();
    if (!pending && chat && text && send('chat.send', {chatId:chat,text})) el('msg').value = '';
};
function move() {
    for (const axis of ['left','top']) {
        const r = Math.random();
        el('dot').style[axis] = 'calc(' + r*100 + '% - ' + r*50 + 'px)';
    }
}
function tick() {
    const left = Math.ceil((deadline - performance.now()) / 1000);
    el('score').textContent = (left > 0 ? '点击蓝色目标 · 剩余 ' + left + ' 秒' : '本局结束') + ' · ' + points + ' 分';
    if (left <= 0) stopGame();
}
el('play').onclick = () => {
    if (pending || timer || el('wait').hidden) return;
    points = 0;
    deadline = performance.now() + 30000;
    el('board').hidden = false;
    el('play').hidden = true;
    const round = attempt;
    const handle = timer = setInterval(() => {
        if (timer === handle && round === attempt) tick();
    }, 100);
    move();
    tick();
};
el('dot').onclick = () => {
    if (!timer || performance.now() >= deadline) return;
    points++;
    move();
    tick();
};
connect();
