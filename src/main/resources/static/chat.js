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
    el("flag").close();
    menu(false);
    for (const id of ['home','room','wait','offline']) el(id).hidden = page !== id;
    el('notice').textContent = '';
    score(30,0);
    el('play').textContent = '开始挑战';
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
            presence();
            el('status').textContent = '已连接';
            el('status').classList.add('ready');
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
            const code = e.regionSource === 'proxy' ? e.peerCountryCode : '';
            const country = /^[A-Z]{2}$/.test(code) ? (Intl.DisplayNames ? new Intl.DisplayNames(['zh-CN'], {type:'region'}).of(code) : code) : null;
            el('peer').textContent = country ? (country === code ? code : country + ' · ' + code) : '地区未知';
            el('log').replaceChildren();
            el('stamp').textContent = '今天 ' + clock();
            el('msg').value = '';
            el('room').classList.remove('done');
            el('again').hidden = el('ended').hidden = true;
            el('form').hidden = el('actions').hidden = false;
            resizeInput();
            if (matchMedia('(pointer:fine)').matches) el('msg').focus();
            break;
        case 'chat.message': {
            if (chat !== e.chatId) return;
            const bubble = document.createElement('div');
            bubble.textContent = e.text;
            bubble.className = e.senderId === user ? 'bubble mine' : 'bubble';
            if (e.senderId === user) el('notice').textContent = '';
            bubble.title = clock();
            const previous = el('log').lastElementChild;
            if (previous && previous.className === bubble.className) previous.classList.add('grouped');
            const history = el('history');
            const follow = e.senderId === user || history.scrollHeight - history.scrollTop - history.clientHeight < 70;
            el('log').append(bubble);
            if (follow) history.scrollTop = history.scrollHeight;
            break;
        }
        case 'report.received':
            if (chat === e.chatId) el('notice').textContent = '举报已提交，等待审核';
            break;
        case 'chat.ended':
            if (chat !== e.chatId) return;
            el('flag').close();
            chat = null;
            if (pending === 'next') {
                pending = null;
                show('wait');
            } else if (pending) reset();
            else {
                attempt = null;
                menu(false);
                el('room').classList.add('done');
                el('form').hidden = el('actions').hidden = true;
                el('again').hidden = el('ended').hidden = false;
                el('history').scrollTop = el('history').scrollHeight;
                el('msg').value = '';
            }
            break;
        case 'error':
            if (['INVALID_REPORT','REPORT_LIMIT','REPORT_FAILED'].includes(e.code)) {
                if (chat === e.chatId) el('notice').textContent = e.code === 'REPORT_LIMIT'
                    ? '请勿重复举报，其他会话请间隔 30 秒' : '举报未提交，请稍后重试';
                return;
            }
            if (e.code === 'RATE_LIMITED') {
                if (chat && chat === e.chatId) el('notice').textContent = '发送过快，这条消息未发送，请稍后重试';
                return;
            }
            if (pending || !chat) socket.close();
            else el('notice').textContent = '操作失败 · ' + e.code;
    }
}
function connect() {
    reset();
    el('start').disabled = true;
    el('status').classList.remove('ready');
    el('status').textContent = '正在连接';
    socket = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    socket.onmessage = receive;
    socket.onclose = event => {
        clearInterval(heartbeat);
        chat = attempt = pending = null;
        el('status').textContent = '已断开';
        el('offline').querySelector('p').textContent = event.reason === 'ADMISSION_DENIED'
            ? '当前网络连接受限，请关闭多余页面或稍后重试' : '检查网络后重新开始匹配';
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
function clock() {
    return new Date().toLocaleTimeString('zh-CN', {hour:'2-digit', minute:'2-digit', hour12:false});
}
function menu(open) {
    el('report').hidden = el('leave').hidden = !open;
    el('more').setAttribute('aria-expanded', String(open));
}
el('report').onclick = () => {
    if (chat && !pending) el('flag').showModal();
};
el('dismissFlag').onclick = () => el('flag').close();
el('submitFlag').onclick = () => {
    el('flag').close();
    if (chat && !pending) send('chat.report', {chatId:chat,reason:el('reason').value});
};
el('more').onclick = () => menu(el('leave').hidden);
document.addEventListener('click', e => {
    if (e.target !== el('more')) menu(false);
});
document.addEventListener('keydown', e => {
    if (e.key === 'Escape' && !el('leave').hidden) {
        menu(false);
        el('more').focus();
    }
});
el('start').onclick = el('next').onclick = el('rematch').onclick = match;
el('back').onclick = () => { if (!attempt) reset(); };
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
const input = el('msg');
function resizeInput() {
    input.style.height = 'auto';
    input.style.height = input.scrollHeight + 'px';
    el('send').disabled = !input.value.trim();
}
input.oninput = resizeInput;
input.onkeydown = event => {
    if (event.key !== 'Enter' || event.shiftKey || event.isComposing || event.keyCode === 229) return;
    event.preventDefault();
    if (!event.repeat) el('form').requestSubmit();
};
function viewport() {
    const v = window.visualViewport;
    if (!v) return;
    document.body.style.setProperty('--height', v.height + 'px');
    document.body.style.setProperty('--top', v.offsetTop + 'px');
}
window.visualViewport?.addEventListener('resize', viewport);
window.visualViewport?.addEventListener('scroll', viewport);
viewport();
el('form').onsubmit = event => {
    event.preventDefault();
    const text = el('msg').value.trim();
    if (!pending && chat && text && send('chat.send', {chatId:chat,text})) {
        input.value = '';
        resizeInput();
        input.focus({preventScroll:true});
    }
};
function move() {
    for (const axis of ['left','top']) {
        const r = Math.random();
        el('dot').style[axis] = 'calc(' + r*100 + '% - ' + r*50 + 'px)';
    }
}
function score(left, value) {
    const label = document.createElement('span');
    label.textContent = left > 0 ? '剩余 ' + left + ' 秒' : '本局结束';
    el('score').replaceChildren(label, value + ' 分');
}
function tick() {
    const left = Math.ceil((deadline - performance.now()) / 1000);
    score(left, points);
    if (left <= 0) {
        stopGame();
        el('play').textContent = '再玩一局';
    }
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

async function presence() {
    if (document.hidden || el('home').hidden) return;
    try {
        const response = await fetch('/api/online',{cache:'no-store'});
        const {online} = await response.json();
        el('online').textContent = Number.isInteger(online) ? online + ' 个在线连接' : '';
    } catch { el('online').textContent = ''; }
}
setInterval(presence, 15000);
document.addEventListener('visibilitychange', presence);
