(() => {
    'use strict';
    function start() {
        let root = document.getElementById('ci-management');
        if (!root || root.dataset.ready) return;
        const filters = {};
        let busy = false;
        function show(text) {
            root.querySelector('.ci-message').textContent = text;
        }
        async function save(form, value) {
            if (busy) return;
            const body = new URLSearchParams(new FormData(form));
            const operation = body.get('ciAction');
            const endpoint = new URL(form.getAttribute('action'),location.href);
            if (endpoint.origin!==location.origin || !endpoint.pathname.endsWith('/plugins/servlet/myplugin-ci/admin')) {
                show('管理请求地址异常，请刷新后重试。');
                return;
            }
            const jiraToken = document.querySelector('meta[name="ajs-atl-token"]')?.content;
            if (jiraToken) body.set('atl_token',jiraToken);
            if (value) body.set('value',value);
            const abort = new AbortController();
            const timeout = setTimeout(()=>abort.abort(),operation==='sync'?60000:15000);
            busy = true;
            root.setAttribute('aria-busy','true');
            show(operation==='sync'?'正在同步 Jenkins Job…':'正在保存…');
            console.info('[Plugin FOR Jenkins] POST',operation,endpoint.pathname);
            try {
                const result = await fetch(endpoint,{
                    method:'POST',body,signal:abort.signal,
                    headers:{'X-CI-Fragment':'1'},credentials:'same-origin'
                });
                const trace = result.headers.get('X-CI-Trace');
                console.info('[Plugin FOR Jenkins]',operation,result.status,trace || 'no plugin trace',
                    {redirected:result.redirected});
                if (!result.ok) {
                    const details = trace ? await result.json().catch(()=>({})) : {};
                    const reason = details.error || (trace ? '插件处理失败' : '未收到插件标识，请检查 Jira 登录状态和请求拦截日志');
                    throw Error('HTTP '+result.status+' · '+reason+(trace?' · 请求号 '+trace:''));
                }
                const doc = new DOMParser().parseFromString(await result.text(),'text/html');
                const updated = doc.getElementById('ci-management');
                if (!updated) throw Error('未收到管理内容，请刷新页面检查登录状态。');
                const positions = Array.from(root.querySelectorAll('.ci-items'),list=>list.scrollTop);
                const open = new Set(Array.from(root.querySelectorAll('details[open]'),d=>d.dataset.editor));
                root.replaceWith(updated);
                root = updated;
                root.querySelectorAll('details').forEach(d=>{d.open=open.has(d.dataset.editor);});
                bind();
                root.querySelectorAll('.ci-items').forEach((list,i)=>{list.scrollTop=positions[i] || 0;});
            } catch (error) {
                console.warn('[Plugin FOR Jenkins]',operation,error.message);
                show(error.name==='AbortError'?'请求超时，保存结果未知，请刷新核对。':error.message);
            } finally {
                clearTimeout(timeout);
                busy = false;
                root.removeAttribute('aria-busy');
            }
        }
        function typeEditor(editor) {
            const labels = Array.from(editor.querySelectorAll('label'));
            if (!labels.length) return;
            const lists = document.createElement('div');
            lists.className = 'ci-types';
            editor.querySelector('p').after(lists);
            let dragged = null;
            const groups = ['隐藏','显示'].map((title,index)=>{
                const group = document.createElement('div');
                const heading = document.createElement('strong');
                heading.textContent = title;
                group.append(heading);
                lists.append(group);
                group.ondragover = e=>{
                    if (!dragged) return;
                    e.preventDefault();
                    group.classList.add('ci-over');
                };
                group.ondragleave = ()=>group.classList.remove('ci-over');
                group.ondrop = e=>{
                    if (!dragged) return;
                    e.preventDefault();
                    e.stopPropagation();
                    group.classList.remove('ci-over');
                    dragged.querySelector('input').checked = index===1;
                    group.append(dragged);
                };
                return group;
            });
            for (const label of labels) {
                const box = label.querySelector('input');
                const move = ()=>groups[Number(box.checked)].append(label);
                move();
                box.onchange = move;
                label.draggable = true;
                label.ondragstart = e=>{
                    e.stopPropagation();
                    dragged = label;
                    e.dataTransfer.setData('text/plain',label.textContent);
                };
                label.ondragend = ()=>{
                    dragged = null;
                    groups.forEach(g=>g.classList.remove('ci-over'));
                };
            }
        }
        function bind() {
            root.dataset.ready = 'true';
            root.querySelectorAll('details[data-editor^="types-"]').forEach(typeEditor);
            root.addEventListener('submit',event=>{
                const submitter = event.submitter;
                if (!submitter) return;
                event.preventDefault();
                save(event.target,submitter.value);
            });
            for (const board of root.querySelectorAll('.ci-board')) {
                const kind = board.dataset.kind;
                const search = board.querySelector('input[type=search]');
                const cards = Array.from(board.querySelectorAll('form')).filter(f=>f.querySelector('.ci-label'));
                const columns = board.querySelectorAll('section');
                let dragging = null;
                function filter() {
                    filters[kind] = search.value;
                    const term = search.value.trim().toLowerCase();
                    for (const card of cards) {
                        card.hidden = !card.querySelector('.ci-label').textContent.toLowerCase().includes(term);
                    }
                    for (const column of columns) {
                        column.querySelector('.aui-badge').textContent = column.querySelectorAll('form:not([hidden]) .ci-label').length;
                    }
                }
                search.hidden = false;
                search.value = filters[kind] || '';
                search.addEventListener('input',filter);
                filter();
                for (const card of cards) {
                    card.draggable = true;
                    card.addEventListener('toggle',()=>{
                        card.draggable = !card.querySelector('details[open]');
                    },true);
                    card.ondragstart = event=>{
                        if (busy) {event.preventDefault();return;}
                        dragging = card;
                        event.dataTransfer.effectAllowed='move';
                        event.dataTransfer.setData('text/plain',card.querySelector('.ci-label').textContent);
                        card.classList.add('ci-moving');
                    };
                    card.ondragend = ()=>{
                        dragging=null;
                        card.classList.remove('ci-moving');
                        columns.forEach(column=>column.classList.remove('ci-over'));
                    };
                }
                for (const column of columns) {
                    column.ondragover = event=>{
                        if (!dragging || column.contains(dragging)) return;
                        event.preventDefault();
                        event.dataTransfer.dropEffect='move';
                        column.classList.add('ci-over');
                    };
                    column.ondragleave = event=>{
                        if (!column.contains(event.relatedTarget)) column.classList.remove('ci-over');
                    };
                    column.ondrop = event=>{
                        event.preventDefault();
                        column.classList.remove('ci-over');
                        if (dragging && !column.contains(dragging)) save(dragging,column.dataset.target);
                    };
                }
            }
        }
        bind();
    }
    if (document.readyState==='loading') document.addEventListener('DOMContentLoaded',start);
    else start();
})();
