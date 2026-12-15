'use strict';
const $ = id => document.getElementById(id);
let token, expiry, page = 0, generation = 0, version = 0;
const reasons = {spam:'垃圾广告',abuse:'骚扰辱骂',fraud:'疑似诈骗',other:'其他'};
const stamp = ms => new Date(ms).toLocaleString('zh-CN',{hour12:false});
function lock() {
    token = null;
    clearTimeout(expiry);
    generation++;
    page = 0;
    $('login').hidden = false;
    $('dashboard').hidden = $('logout').hidden = true;
    for (const id of ['rows','chart','overview','health','total','counts','since','sync','error']) $(id).replaceChildren();
}
async function api(path, body = {}) {
    const current = generation;
    const headers = {'Content-Type':'application/json'};
    if (token) headers.Authorization = 'Bearer ' + token;
    const response = await fetch('/'+path,{method:'POST',headers,body:JSON.stringify(body),cache:'no-store'});
    const result = await response.json();
    if (current !== generation) throw Error('会话已切换');
    if (!response.ok) {
        if (response.status === 401) lock();
        throw Error(({401:'密钥无效或登录已过期',429:'请两秒后重试',409:'记录已处理或该网络已被封禁'})[response.status] || '服务暂不可用');
    }
    return result;
}
function append(parent,tag,text,cls='') {
    const node = document.createElement(tag);
    node.textContent = text;
    node.className = cls;
    parent.append(node);
    return node;
}
function plot(t) {
    const svg = $('chart');
    svg.replaceChildren();
    const max = Math.max(1,...t.series);
    function shape(tag,attrs,text='') {
        const node = document.createElementNS(svg.namespaceURI,tag);
        for(const [k,v] of Object.entries(attrs)) node.setAttribute(k,v);
        node.textContent=text;
        svg.append(node);
        return node;
    }
    for (const y of [20,80,140]) shape('line',{x1:0,x2:600,y1:y,y2:y,stroke:'#e6edf6'});
    t.series.forEach((n,i)=>{
        const h = 120*n/max;
        const date = new Date((t.hour-23+i)*3600000);
        const bar = shape('rect',{x:i*25+4,y:140-h,width:17,height:Math.max(2,h),rx:3,fill:n?'#2681fc':'#dbe6f4'});
        const label = document.createElementNS(svg.namespaceURI,'title');
        label.textContent=date.getHours()+' 时 · '+n+' 条';
        bar.append(label);
        if (i%4===0 || i===23) shape('text',{x:i*25+12,y:166,'text-anchor':'middle',fill:'#627595','font-size':12},date.getHours()+'时');
        if(n) shape('text',{x:i*25+12,y:134-h,'text-anchor':'middle','font-size':11,fill:'#30486a'},n>999?Math.round(n/1000)+'k':n);
    });
}
function render({traffic:t,review:r}) {
    $('sync').textContent='每 5 秒更新 · '+new Date().toLocaleTimeString();
    $('overview').replaceChildren();
    for(const [k,v] of [['在线连接',t.online],['等待匹配',t.waiting],['聊天中 · 组',t.rooms],['转发消息 · 条',t.messages]]) {
        const box=append($('overview'),'div','');
        append(box,'small',k);append(box,'b',v.toLocaleString());
    }
    plot(t);
    $('since').textContent='统计自本次启动 '+stamp(t.started)+'，此前时段无数据';
    $('health').replaceChildren();
    for(const [k,v] of [['累计连接 / 配对',t.connections+' / '+t.matches],['先入队者平均等待',t.matches?t.waitMs.toFixed(1)+' ms':'—'],['业务错误 / 其中限流',t.errors+' / '+t.limited],['拒绝连接',t.refused],['超时回收',t.expired],['发送队列溢出',t.overflow]]) {
        append($('health'),'dt',k);append($('health'),'dd',v);
    }
    $('counts').textContent=r.pending+' 待审核 · '+r.bans+' 封禁中';
    $('total').textContent='共 '+r.total+' 条 · 第 '+(page+1)+' 页';
    $('prev').disabled=!page;
    $('next').disabled=(page+1)*30>=r.total;
    $('rows').replaceChildren();
    if (!r.items.length) append(append($('rows'),'tr',''),'td','暂无举报记录','empty').colSpan=6;
    for(const row of r.items) {
        const tr = append($('rows'),'tr','');
        const active=row.state==='ban' && row.expires>Date.now();
        const status=active?'封禁至 '+stamp(row.expires):({open:'待审核',ban:'已到期',release:'已解封',dismiss:'已驳回'})[row.state];
        for(const value of ['#'+row.id,stamp(row.created),row.target,reasons[row.reason],status]) append(tr,'td',value);
        const cell=append(tr,'td','');
        function action(label,kind) {
            const button=append(cell,'button',label,kind==='ban'?'danger':'');
            button.onclick=async()=>{
                if(!confirm('举报 #'+row.id+' · 确认'+label+'？'+(kind==='ban'?'同一出口 IP 的所有连接将立即断开，包括可能共用网络的举报人。':''))) return;
                button.disabled=true;
                try{await api('decide',{id:row.id,action:kind});await refresh()}
                catch(e){$('error').textContent=e.message;button.disabled=false}
            };
        }
        if(row.state==='open'){action('驳回','dismiss');action('封禁 24 小时','ban')}
        if(active) action('解除封禁','release');
    }
}
async function refresh() {
    if(!token)return;
    const request=++version;
    try {
        const data=await api('stats',{page});
        if(request===version && token) {render(data);$('error').textContent=''}
    } catch(e){$('error').textContent=e.message}
}
$('login').onsubmit=async e=>{
    e.preventDefault();
    const key=$('key').value.trim();
    $('key').value='';
    try{
        const session=await api('login',{key});
        token=session.token;
        expiry=setTimeout(lock,1800000);
        $('login').hidden=true;
        $('dashboard').hidden=$('logout').hidden=false;
        await refresh();
    }catch(e){$('error').textContent=e.message}
};
$('logout').onclick=async()=>{const result=api('logout');lock();await result.catch(()=>{})};
$('prev').onclick=()=>{page=Math.max(0,page-1);refresh()};
$('next').onclick=()=>{page++;refresh()};
window.addEventListener('pagehide',lock);
setInterval(()=>{if(!document.hidden)refresh()},5000);
