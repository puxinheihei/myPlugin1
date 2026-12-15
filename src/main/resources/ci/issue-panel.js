(() => {
    'use strict';
    if (window.myPluginCiScan) {
        window.myPluginCiScan();
        return;
    }
    const selector = '.myplugin-ci-panel';
    const panels = new Map();
    function mount(root) {
        const main = root.querySelector('.ci-details'), notice = root.querySelector('.ci-notice');
        function meta(name) {
            const tag = document.querySelector('meta[name="'+name+'"]');
            return tag ? tag.content : '';
        }
        const issueId = root.dataset.issueId || meta('ajs-issue-id');
        if (!/^\d+$/.test(issueId)) {
            main.textContent = '未能读取当前 Issue 编号，请刷新问题。';
            return;
        }
        const context = window.AJS && typeof window.AJS.contextPath==='function'
            ? window.AJS.contextPath() : meta('ajs-context-path');
        const endpoint = (root.dataset.root || context + '/plugins/servlet/myplugin-ci') + '/panel?id=' + issueId;
        const warning = root.querySelector('.ci-script-warning');
        if (warning) warning.remove();
        console.info('[Plugin FOR Jenkins] issue panel mounted',issueId);

        const categories = ['集成','集成与测试','其他'];
        let busy = false, editing = false, previous = '';
        const el = (tag, text, cls) => {
            const node = document.createElement(tag);
            if (text != null) node.textContent = text;
            if (cls) node.className = cls;
            return node;
        };
        function button(title, fn, primary) {
            const node = el('button',title,primary ? 'aui-button aui-button-primary' : 'aui-button aui-button-link');
            node.type = 'button';
            node.onclick = fn;
            return node;
        }
        function row(...children) {
            const node = el('div',null,'ci-row');
            node.append(...children);
            return node;
        }
        function select(labels, value) {
            const node = el('select');
            for (const label of labels) node.add(new Option(label,label));
            node.value = value;
            return node;
        }
        async function request(action,key='',value='') {
            if (busy) return;
            busy = true;
            const controller = new AbortController();
            const timeout = setTimeout(()=>controller.abort(),20000);
            if (action) notice.textContent = '正在处理…';
            try {
                const body = action ? new URLSearchParams({action,key,value}) : undefined;
                const token = meta('ajs-atl-token');
                if (body && token) body.set('atl_token',token);
                const response = await fetch(endpoint,{
                    credentials:'same-origin',redirect:'error',
                    signal:controller.signal,
                    method:action ? 'POST':'GET',
                    headers:{'X-CI-Request':'1'},
                    body
                });
                const raw = await response.text();
                let data;
                try { data = JSON.parse(raw); } catch { throw Error('请检查 Jira 登录状态或刷新页面'); }
                if (!response.ok) throw Error((data.error || '操作失败')+' · HTTP '+response.status+' · '+(response.headers.get('X-CI-Trace') || ''));
                if (editing && !action) return;
                if (action) editing = false;
                if (action || previous !== raw) {
                    editing = false;
                    main.replaceChildren();
                    panel(data);
                    previous = raw;
                }
                notice.textContent = '';
            } catch (e) {
                console.warn('[Plugin FOR Jenkins] issue panel',issueId,e.message);
                notice.textContent = e.name==='AbortError'?'构建记录请求超时':e.message;
                notice.append(button('重新读取',()=>request()));
            } finally { clearTimeout(timeout); busy = false; }
        }
        function panel(data) {
            const active = data.runs.filter(r=>r.phase!=='DONE');
            const mine = active.some(r=>r.mine);
            const controls = row(el('span','任务：','ci-key'),el('span',data.job || '尚未绑定','ci-value'));
            if (data.job) controls.append(el('b',data.category || '未添加或已移出'));
            main.append(controls);
            const actions = row();
            if (data.can) {
                const build = button(mine?'已提交':'触发构建',()=>request('build',data.job),true);
                build.disabled = mine;
                actions.append(build);
            } else if (data.category) main.append(el('small','触发需要编辑问题和添加评论权限'));
            if (data.edit && !active.length) actions.append(button('配置 Job',()=>{
                editing = true;
                const jobs = select([''],'');
                jobs.options[0].text = '不绑定';
                for (const category of categories) {
                    const group = el('optgroup');
                    group.label = category;
                    for (const name of Object.keys(data.jobs)) {
                        if (data.jobs[name]===category) group.append(new Option(name,name));
                    }
                    if (group.children.length) jobs.append(group);
                }
                jobs.value = data.category ? data.job : '';
                actions.replaceChildren(el('small','此绑定对当前 Issue 的所有用户生效'),jobs,
                    button('保存',()=>request('bind',data.job,jobs.value),true),
                    button('取消',()=>{editing=false;previous='';request();}));
            }));
            if (active.length) actions.append(el('small',active.length+' 个未完成 · 绑定已锁定'));
            main.append(actions);
            if (data.edit && !Object.keys(data.jobs).length) main.append(el('p','请联系管理员同步并添加 Job'));
            const statuses = {WAIT:'本地排队',SENDING:'提交待确认',QUEUE:'Jenkins 排队',RUNNING:'构建中'};
            const preference = 'ci.mine.'+issueId;
            const mineOnly = sessionStorage.getItem(preference)==='yes';
            if (!data.runs.length) return;
            main.append(button(mineOnly?'查看全部构建':'只看我的构建',()=>{
                sessionStorage.setItem(preference,mineOnly?'no':'yes');
                main.replaceChildren();
                editing=false;
                panel(data);
            }));
            const records = data.runs.filter(r=>!mineOnly || r.mine);
            if (!records.length) main.append(el('small',' 暂无构建记录'));
            for (const r of [...records.filter(r=>r.phase!=='DONE'),...records.filter(r=>r.phase==='DONE').slice(0,10)]) {
                const item = el('article');
                const line = row(el('span',r.name),el('b',r.result || statuses[r.phase],
                    r.result ? (r.result==='SUCCESS'?'good':'bad'):''));
                if (r.number) line.append(el('span','#'+r.number));
                item.append(line,el('small',new Date(r.time).toLocaleString()+' · '+r.job));
                item.title = r.id;
                if (r.error) {
                    item.append(el('p',r.error+' · '+r.id,'bad'));
                    if (data.admin && r.phase!=='DONE') item.append(button('核对后解除阻塞',()=>{
                        editing = true;
                        const confirmRow = row(el('small','请确认 Jenkins 中已无此请求。解除只会继续队列，不会取消构建。'),
                            button('确认解除',()=>request('release','',r.id)),
                            button('取消',()=>{editing=false;main.replaceChildren();panel(data);}));
                        item.lastElementChild.replaceWith(confirmRow);
                    }));
                }
                main.append(item);
            }
        }
        request();
        panels.set(root,()=>{if (!editing && !document.hidden) request();});
    }

    function scan() {
        for (const root of panels.keys()) if (!root.isConnected) panels.delete(root);
        document.querySelectorAll(selector).forEach(root=>{
            if (!panels.has(root)) mount(root);
        });
    }
    function start() {
        scan();
        new MutationObserver(changes=>{
            for (const change of changes) {
                for (const node of change.addedNodes) {
                    if (node.nodeType===1 && (node.matches(selector) || node.querySelector(selector))) {
                        scan();
                        return;
                    }
                }
            }
        }).observe(document.body,{childList:true,subtree:true});
        setInterval(()=>{
            for (const [root,refresh] of panels) {
                if (root.isConnected) refresh();
                else panels.delete(root);
            }
        },8000);
    }
    window.myPluginCiScan = scan;
    if (document.readyState==='loading') document.addEventListener('DOMContentLoaded',start);
    else start();
})();
