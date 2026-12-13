// Owner panel. Plain JavaScript, no libraries, no inline handlers (CSP forbids them).
(() => {
  const $ = (sel, root = document) => root.querySelector(sel);
  const el = (tag, attrs = {}, ...kids) => {
    const n = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (k === 'class') n.className = v;
      else if (k === 'text') n.textContent = v;
      else n.setAttribute(k, v);
    }
    for (const kid of kids) n.append(kid);
    return n;
  };
  const say = (text, bad = false) => {
    const m = $('#msg');
    m.textContent = text;
    m.className = bad ? 'bad' : 'ok';
  };

  async function api(method, path, body) {
    const opts = { method, credentials: 'same-origin', headers: {} };
    if (body !== undefined) {
      opts.headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(body);
    }
    const res = await fetch('/owner/api' + path, opts);
    let data = {};
    try { data = await res.json(); } catch { /* empty body */ }
    if (res.status === 401) showLogin('انتهت الجلسة، سجّل الدخول من جديد.');
    if (!res.ok) throw new Error(data.error || `خطأ ${res.status}`);
    return data;
  }

  function showLogin(note) {
    healthRequestNumber++;
    $('#healthPanel').replaceChildren();
    $('#healthPanel').classList.add('hidden');
    plansRequest++; selectedAccount=undefined; $('#tab-plans').replaceChildren();
    $('#app').classList.add('hidden');
    $('#login').classList.remove('hidden');
    $('#loginMsg').textContent = note || '';
  }

  function showApp(me) {
    $('#login').classList.add('hidden');
    $('#app').classList.remove('hidden');
    $('#who').textContent = `مرحباً، ${me.email}`;
    loadAccounts();
  }

  // ---- login ----------------------------------------------------------------------
  $('#loginForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = new FormData(e.target);
    $('#loginMsg').textContent = '';
    try {
      await api('POST', '/login', {
        email: f.get('email'), password: f.get('password'), code: f.get('code'),
      });
      e.target.reset();
      showApp(await api('GET', '/me'));
    } catch (err) {
      $('#loginMsg').textContent = err.message;
    }
  });

  $('#logout').addEventListener('click', async () => {
    try { await api('POST', '/logout'); } catch { /* already signed out */ }
    showLogin('');
  });

  // ---- tabs -----------------------------------------------------------------------
  document.querySelectorAll('nav button').forEach((b) => b.addEventListener('click', () => {
    document.querySelectorAll('nav button').forEach((x) => x.removeAttribute('aria-current'));
    b.setAttribute('aria-current', 'page');
    const tab = b.dataset.tab;
    $('#tab-plans').classList.toggle('hidden', tab !== 'plans');
    if (tab === 'plans') loadPlans(selectedAccount ? 'account':'trial');
    $('#tab-accounts').classList.toggle('hidden', tab !== 'accounts');
    $('#tab-audit').classList.toggle('hidden', tab !== 'audit');
    $('#tab-routers').classList.toggle('hidden', tab !== 'routers');
    $('#tab-releases').classList.toggle('hidden', tab !== 'releases');
    if (tab === 'releases') loadReleases();
    if (tab === 'audit') loadAudit();
    if (tab === 'routers') loadRouters();
    if (tab === 'accounts') loadAccounts();
  }));

  let selectedAccount, plansRequest = 0;
  async function loadPlans(section = 'trial', selected = 'paid') {
    const run = ++plansRequest;
    const root = $('#tab-plans');
    root.replaceChildren(el('p',{text:'جارٍ تحميل الصلاحيات…'}));
    const button = (text,click,cls='ghost') => {
      const b = el('button',{type:'button',text,class:cls});
      b.addEventListener('click',click);
      return b;
    };
    try {
      const {features,plans,accounts} = await api('GET','/plans');
      if (run !== plansRequest) return;
      const items = Object.entries(features);
      const find = id => plans.find(p=>p.id===id);
      const paid = plans.filter(p=>!['trial','global'].includes(p.id));
      const tabs = el('div',{class:'chips'});
      const box = el('div',{class:'card'});
      const heading = el('h2',{text:'الباقات وصلاحيات المزايا'});
      const hint = el('p',{class:'muted',text:'الإيقاف العام له الأولوية، ثم استثناء العميل، ثم صلاحيات الباقة. لا تُحذف إعدادات الراوتر عند قفل ميزة.'});
      root.replaceChildren(heading,hint,tabs,box);
      for (const [id,label] of Object.entries({trial:'التجربة · ٥ أيام',paid:'باقات الاشتراك',account:'صلاحيات العملاء',global:'الإتاحة العامة'})) {
        const tab = button(label,()=>loadPlans(id));
        tab.setAttribute('aria-pressed',String(id===section)); tabs.append(tab);
      }
      function select(options,value) {
        const s = el('select');
        for (const [v,text] of options) s.append(el('option',{value:v,text}));
        if (value != null) s.value=String(value);
        return s;
      }
      const field = (title,c) => el('label',{class:'pf'},el('span',{text:title}),c);
      function saveButton(label,read) {
        const note = el('div',{role:'status',class:'bad'});
        const save = button(label,async()=>{
          try {
            const body = read();
            save.disabled=true;
            const r = await api('POST','/plans',body);
            if(run!==plansRequest) return;
            say('حُفظت الصلاحيات. يتلقّى التطبيق التغييرات عند المزامنة التالية.');
            await loadPlans(section,r.id || selected);
          } catch(e) { note.textContent=e.message; save.disabled=false; }
        },'');
        box.append(note,save);
      }
      if (section!=='account') {
        const id = section==='paid'?selected:section;
        const p = find(id) || {id:'',revision:0,name:'',days:30,cents:0,flags:[]};
        const name = el('input',{value:p.name,maxlength:60});
        const days = el('input',{type:'number',min:1,max:3650,value:p.days});
        const price = el('input',{type:'number',min:0,step:'0.01',value:(p.cents/100).toFixed(2)});
        if(section==='paid') {
          const pick = select([...paid.map(x=>[x.id,x.name]),['new','＋ إنشاء باقة']],id);
          pick.onchange=()=>loadPlans('paid',pick.value);
          box.append(field('اختر باقة أو أنشئ واحدة',pick),
            el('div',{class:'row'},field('اسم الباقة',name),field('المدة بالأيام',days),field('السعر بالدولار',price)),
            el('p',{class:'muted',text:'السعر مرجعي داخل اللوحة. تعديل المدة يسري عند التجديد ولا يغيّر انتهاء الاشتراكات الحالية.'}));
        } else box.append(el('h2',{text:p.name}),el('p',{class:'muted',text:section==='trial'?'تبدأ التجربة عند تفعيل الحساب الجديد من لوحة المالك.':'إلغاء التحديد يوقف الميزة لجميع الباقات والعملاء.'}));
        const grid=el('div',{class:'pgrid'}), checks=new Map();
        const count=el('strong');
        const update=()=>count.textContent=Array.from(checks.values()).filter(c=>c.checked).length+' من أصل '+items.length+' مفعّلة';
        for(const [k,title] of items) {
          const c=el('input',{type:'checkbox'}); c.checked=p.flags.includes(k); c.onchange=update; checks.set(k,c);
          grid.append(el('label',{class:'pflag'},c,title,section!=='global'&&!find('global').flags.includes(k)?el('small',{class:'bad',text:'موقوفة للجميع'}):''));
        }
        update();
        box.append(el('div',{class:'row'},count,button('تحديد الكل',()=>{for(const c of checks.values()) c.checked=true;update();}),
          button('إلغاء الكل',()=>{for(const c of checks.values()) c.checked=false;update();})),grid);
        saveButton('حفظ المزايا',()=>{
          if(!name.value.trim()||!price.checkValidity()||price.value===''||!Number.isInteger(+days.value)) throw Error('راجع بيانات الباقة');
          return {kind:'plan',id:p.id,revision:p.revision,name:name.value,days:+days.value,cents:Math.round(+price.value*100),
            flags:items.filter(([k])=>checks.get(k).checked).map(([k])=>k)};
        });
        return;
      }
      const a=accounts.find(x=>x.id===selectedAccount) || accounts[0];
      if(!a) {box.textContent='لا توجد حسابات مفعّلة.';return;}
      const clients=select(accounts.map(x=>[x.id,x.network_name+' · '+x.email]),a.id);
      selectedAccount=a.id;
      clients.onchange=()=>{selectedAccount=+clients.value;loadPlans('account');};
      const choices=a.plan==='trial'?[find('trial'),...paid]:paid;
      const pick=select(choices.map(x=>[x.id,x.name]),a.plan||'paid');
      const renew=el('input',{type:'checkbox'});
      renew.checked=!a.licence;
      const summary=el('p',{class:'ok'});
      const search=el('input',{type:'search',placeholder:'ابحث باسم الشبكة أو البريد'});
      search.oninput=()=>{
        const q=search.value.trim().toLowerCase();
        for(const o of clients.options) o.hidden=!o.text.toLowerCase().includes(q);
      };
      box.append(field('البحث عن عميل',search),field('العميل',clients),el('p',{text:a.expires?'ينتهي الاشتراك في '+new Date(a.expires).toLocaleString('ar'):'لا يوجد ترخيص نشط'}),
        field('الباقة',pick),el('label',{class:'pflag'},renew,'إضافة مدة الباقة إلى الاشتراك'),summary,
        el('p',{class:'muted',text:'اترك تاريخ نهاية الاستثناء فارغاً لاستثناء دائم. التوقيت محلي. عند انتهاء الاستثناء تعود صلاحية الباقة.'}));
      const controls=[];
      function preview(){
        const plan=find(pick.value);
        renew.disabled=pick.value==='trial'||!a.licence;
        if(pick.value==='trial') renew.checked=false;
        let total=0;
        for(const {k,choice,until,state} of controls) {
          until.disabled=!choice.value;
          const override=choice.value && (!until.value || Date.parse(until.value)>Date.now());
          const global=find('global').flags.includes(k);
          const ok=global && (override?choice.value==='yes':plan.flags.includes(k));
          if(ok) total++;
          state.textContent=!global?'موقوفة للجميع':ok?'متاحة':'مقفلة';
          state.className=ok?'ok':'bad';
        }
        const date=new Date((a.expires?Date.parse(a.expires):Date.now())+(renew.checked?plan.days*86400000:0));
        summary.textContent='بعد الحفظ · '+total+' مزايا متاحة · حتى '+date.toLocaleString('ar');
      }
      for(const [k,title] of items){
        const r=a.rules[k];
        const choice=select([['','حسب الباقة'],['yes','سماح خاص'],['no','منع خاص']],r?(r.allow?'yes':'no'):'');
        const until=el('input',{type:'datetime-local','aria-label':'نهاية الاستثناء '+title});
        if(r?.until) {const d=new Date(r.until);until.value=new Date(+d-d.getTimezoneOffset()*60000).toISOString().slice(0,16);}
        const state=el('small');
        controls.push({k,choice,until,state});
        choice.onchange=until.onchange=preview;
        box.append(el('div',{class:'row lic'},field(title,choice),until,state));
      }
      pick.onchange=renew.onchange=preview;
      preview();
      saveButton('حفظ صلاحيات العميل',()=>{
        const rules={};
        for(const {k,choice,until} of controls) if(choice.value) {
          rules[k]={allow:choice.value==='yes',until:until.value?new Date(until.value).toISOString():null};
        }
        return {kind:'account',account:a.id,revision:a.revision,licence:a.licence,expires:a.expires,
          plan:pick.value,planRevision:find(pick.value).revision,renew:renew.checked,rules};
      });
    } catch(e) {if(run===plansRequest) root.textContent=e.message;}
  }

  // ---- accounts -------------------------------------------------------------------
  async function loadAccounts() {
    try {
      const rows = await api('GET', '/accounts');
      const box = $('#accounts');
      const state = a => a.disabled ? 'معطّل' : !a.activated_at ? 'بانتظار التفعيل' :
        a.licences.some(l=>l.active) ? 'مرخّص' : 'بلا ترخيص فعّال';
      const search = $('#accountSearch'), filter = $('#accountState');
      $('#overview').replaceChildren(...Array.from(filter.options, o =>
        el('div', {}, o.value || 'إجمالي الحسابات', el('strong', {text: rows.filter(a=>!o.value || state(a)===o.value).length}))));
      function draw() {
        const q = search.value.trim().toLowerCase();
        const list = rows.filter(a => (!filter.value || state(a)===filter.value) &&
          [a.id,a.email,a.phone,a.network_name,a.full_name,...a.licences.map(l=>l.serial)].join(' ').toLowerCase().includes(q));
        $('#matches').textContent = list.length + ' نتيجة';
        let visible = 0;
        box.replaceChildren();
        const more = el('button',{text:'عرض المزيد'});
        more.onclick = () => {
          more.remove();
          for (const a of list.slice(visible,visible+30)) box.append(accountCard(a));
          visible += 30;
          if (visible < list.length) box.append(more);
        };
        more.onclick();
      }
      search.oninput = filter.onchange = draw;
      draw();
    } catch (err) {
      say(err.message, true);
    }
  }

  function accountCard(a) {
    const head = el('div', { class: 'row', style: 'justify-content:space-between' },
      el('div', {},
        el('h2', { text: `${a.network_name} — ${a.full_name}` }),
        el('div', { class: 'muted', text: `${a.email} · ${a.phone} · #${a.id}` }),
      ),
      el('div', { class: 'row' },
        disableButton(a),
      ),
    );

    const card = el('div', { class: 'card' }, head);
    if (a.disabled) card.append(el('p', { class: 'bad', text: 'الحساب معطّل' }));
    if (!a.activated_at) {
      const act = el('button', { text: 'تفعيل الحساب · ٥ أيام تجريبية للحساب الجديد' });
      act.addEventListener('click', async () => {
        try {
          await api('POST', `/accounts/${a.id}/activate`);
          say('تم تفعيل الحساب');
          loadAccounts();
        } catch (err) { say(err.message, true); }
      });
      card.append(el('div', { class: 'row' }, el('p', { class: 'bad', text: 'بانتظار التفعيل: فعّله بعد التأكد من هويته' }), act));
    }

    if (!a.licences.length) {
      card.append(el('p', { class: 'muted', text: 'لا توجد تراخيص بعد.' }));
    }
    for (const l of a.licences) card.append(licenceRow(l));

    if (a.activated_at) {
      const edit=el('button',{text:'الباقة والصلاحيات',class:'ghost'});
      edit.onclick=()=>{selectedAccount=a.id; $('nav [data-tab="plans"]').click();};
      card.append(edit);
    }
    if (!a.licences.length && a.activated_at) card.append(addLicenceForm(a.id));
    card.append(resetPasswordForm(a.id));
    const panel = el('details');
    const content = el('div');
    panel.append(el('summary', { text: 'ملف العميل وسجل الإجراءات' }), content);
    panel.addEventListener('toggle', async () => {
      if (!panel.open) return;
      content.textContent = 'جارٍ التحميل…';
      try {
        const url = '/accounts/' + a.id;
        const data = await api('GET', url);
        content.replaceChildren();
        const line = text => el('div', {text});
        const stamp = ts => ts ? when(ts) : '—';
        const record = (...children) => el('div',{class:'record'}, ...children);
        content.append(record(line('التسجيل ' + stamp(a.created_at) + ' · التفعيل ' + stamp(a.activated_at)),
          line('الباقة الحالية · ' + (data.plan || 'لا توجد باقة فعالة')),
          line('صلاحيات الباقة · ' + (data.permissions.join('، ') || 'لا توجد صلاحيات'))));
        content.append(record(el('strong',{text:'الأجهزة المسجّلة · ' + data.devices.length}),
          ...data.devices.map(d=>line(d.name+' · أضيف في '+stamp(d.created_at)+' · آخر نشاط '+stamp(d.last_seen))),
          line('اتصالات VPN المسجلة · '+data.peers.length),
          ...data.peers.map(p=>line(p.tunnel_ip+' · '+(p.on_hub?'مضاف إلى المركزي':'غير مضاف')+' · '+stamp(p.created_at)))));
        if (!data.routers.length) content.append(el('p', { text: 'لا يوجد راوتر مسجل' }));
        for (const r of data.routers) {
          content.append(el('div', { class: 'row' },
            el('strong', { text: r.name + ' · ' + (r.serial || r.id) }),
            el('span', { class: r.online ? 'ok' : 'bad', text: r.online ? 'متصل' : 'غير متصل' }),
            el('span', { text: 'آخر ظهور ' + (r.last_seen ? when(r.last_seen) : '—')  }), historyButton(r), backupsButton(r)));
          content.append(record(line('عنوان النفق '+r.tunnel_ip+' · زمن الاستجابة '+(r.latency_ms == null?'—':r.latency_ms+' ms')),
            line('المعالج والذاكرة · '+healthCell(r)), line('آخر فحص للنسخ · '+stamp(r.backup_checked_at)),
            ...['rsc','backup'].map(kind=>{
              const b=r.archives.find(x=>x.kind===kind);
              return line(kind.toUpperCase()+' · '+(b ? b.copies+' نسخة · '+(b.bytes/1048576).toFixed(2)+' MiB · آخر نسخة '+stamp(b.latest) : 'لا توجد نسخ'));
            })));
        }
        const log = el('ol', { class: 'activity-list' });
        const appendEvents = events => { for (const e of events) log.append(el('li', {
          text: [when(e.at), e.actor === 'app' ? 'التطبيق' : e.actor, e.actor === 'app' ? '' : e.action, e.detail].filter(Boolean).join(' · '),
        }));
        };
        appendEvents(data.activity);
        const del = el('button', { class: 'danger', text: 'حذف الحساب نهائياً' });
        del.onclick = async () => {
          if (!confirm('سيُحذف الحساب والتراخيص والنسخ والسجل نهائياً. قد تبقى بيانات في نسخ الخادم الدورية حتى استبدالها. متابعة؟')) return;
          const email = prompt('اكتب بريد الحساب لتأكيد الحذف: ' + a.email);
          if (email === null) return;
          if (email.trim() !== a.email) return say('البريد غير مطابق', true);
          del.disabled = true;
          try {
            await api('DELETE', url, { confirm: true, email: email.trim() });
            $('#backupPanel').classList.add('hidden');
            say('تم حذف الحساب');
            await loadAccounts();
          } catch (err) { say(err.message, true); del.disabled = false; }
        };
        const query = el('input',{type:'search',placeholder:'بحث في السجل المعروض','aria-label':'بحث في سجل العميل'});
        query.oninput = () => {
          for (const li of log.children) li.hidden = !li.textContent.toLowerCase().includes(query.value.trim().toLowerCase());
        };
        const older = el('button',{class:'ghost',text:'إجراءات أقدم'});
        const title = el('h3');
        let cursor = data.activity.at(-1)?.id;
        function refresh() {
          title.textContent = 'سجل الإجراءات ('+ log.children.length +' من '+data.total+')';
          older.hidden = !cursor || log.children.length >= data.total;
          query.oninput();
        }
        older.onclick = async () => {
          older.disabled=true;
          try {
            const next=await api('GET',url+'?before='+cursor);
            appendEvents(next.activity);
            cursor=next.activity.at(-1)?.id;
            refresh();
          } catch(err) { say(err.message,true); }
          finally { older.disabled=false; }
        };
        refresh();
        content.append(title,query,log,older,del);
      } catch (err) { content.textContent = err.message; }
    });
    card.append(panel);
    return card;
  }

  function disableButton(a) {
    const b = el('button', { class: 'ghost', text: a.disabled ? 'تفعيل الحساب' : 'تعطيل الحساب' });
    b.addEventListener('click', async () => {
      try {
        await api('POST', `/accounts/${a.id}/disabled`, { disabled: !a.disabled });
        say(a.disabled ? 'تم تفعيل الحساب' : 'تم تعطيل الحساب');
        loadAccounts();
      } catch (err) { say(err.message, true); }
    });
    return b;
  }

  function licenceRow(l) {
    const state = l.active ? 'نشط' : 'منتهٍ أو موقوف';
    const days = el('input', { name: 'days', type: 'number', min: '1', max: '3650', value: '30', placeholder: 'أيام', style: 'flex:0 0 90px' });
    const btn = el('button', { text: 'تمديد نفس الباقة' });
    btn.addEventListener('click', async () => {
      try {
        const r = await api('POST', `/licences/${l.id}/extend`, { days: Number(days.value) });
        say(`تم التمديد حتى ${new Date(r.expires_at).toLocaleDateString('ar')}`);
        loadAccounts();
      } catch (err) { say(err.message, true); }
    });
    return el('div', { class: 'lic row' },
      el('div', { style: 'flex:1 1 200px' },
        el('div', {}, l.serial ? el('code', { text: l.serial }) : el('span', { class: 'muted', text: 'بانتظار إضافة الراوتر من التطبيق' }), ' — ', el('span', { class: l.active ? 'ok' : 'bad', text: state })),
        el('div', { class: 'muted', text: `ينتهي: ${new Date(l.expires_at).toLocaleString('ar')}` }),
      ),
      days, btn,
    );
  }

  function addLicenceForm(accountId) {
    const days = el('input', { name: 'days', type: 'number', min: '0', max: '3650', value: '5', placeholder: 'أيام التجربة', style: 'flex:0 0 120px' });
    const btn = el('button', { type: 'button', text: 'إضافة ترخيص' });
    btn.addEventListener('click', async () => {
      try {
        await api('POST', `/accounts/${accountId}/licences`, { days: Number(days.value) });
        say('أُضيف الترخيص. يضيف العميل راوتره بالسيريال من التطبيق.');
        loadAccounts();
      } catch (err) { say(err.message, true); }
    });
    return el('div', { class: 'lic row' }, el('strong', { text: 'ترخيص جديد (راوتر واحد)' }), days, btn);
  }

  function resetPasswordForm(accountId) {
    const pass = el('input', { type: 'password', placeholder: 'كلمة مرور جديدة', autocomplete: 'new-password' });
    const btn = el('button', { class: 'ghost', type: 'button', text: 'إعادة تعيين كلمة المرور' });
    btn.addEventListener('click', async () => {
      try {
        const r = await api('POST', `/accounts/${accountId}/password`, { password: pass.value });
        pass.value = '';
        say(r.message);
      } catch (err) { say(err.message, true); }
    });
    return el('div', { class: 'lic row' }, pass, btn);
  }

  $('#newAccount').addEventListener('submit', async (e) => {
    e.preventDefault();
    const f = new FormData(e.target);
    try {
      await api('POST', '/accounts', {
        full_name: f.get('full_name'), email: f.get('email'), phone: f.get('phone'),
        network_name: f.get('network_name'), password: f.get('password'),
      });
      e.target.reset();
      say('تم إنشاء الحساب. أضف له ترخيصاً بسيريال الراوتر.');
      loadAccounts();
    } catch (err) { say(err.message, true); }
  });

  // ---- audit ----------------------------------------------------------------------
  async function loadAudit() {
    try {
      const rows = await api('GET', '/audit');
      const body = $('#auditRows');
      body.replaceChildren(...rows.map((r) => el('tr', {},
        el('td', { text: new Date(r.at).toLocaleString('ar') }),
        el('td', { text: r.actor }),
        el('td', { text: r.action }),
        el('td', { text: r.detail ?? '' }),
      )));
    } catch (err) { say(err.message, true); }
  }

  // ---- routers ----------------------------------------------------------------------
  function deleteRouterButton(r) {
    const btn = el('button', { class: 'ghost', text: 'حذف' });
    let armed = false;
    let resetTimer = null;
    btn.addEventListener('click', async () => {
      if (!armed) {
        armed = true;
        btn.textContent = 'اضغط للتأكيد';
        btn.classList.add('bad');
        resetTimer = setTimeout(() => { armed = false; btn.textContent = 'حذف'; btn.classList.remove('bad'); }, 4000);
        return;
      }
      clearTimeout(resetTimer);
      btn.disabled = true;
      try {
        await api('DELETE', `/routers/${r.id}`);
        say(`حُذف الراوتر ${r.serial ?? r.id}`);
        loadRouters();
      } catch (err) {
        say(err.message, true);
        btn.disabled = false;
        armed = false;
        btn.textContent = 'حذف';
        btn.classList.remove('bad');
      }
    });
    return btn;
  }

  let healthRequestNumber=0;
  function historyButton(router) {
    const button=el('button',{class:'ghost',text:'سجل الاتصال'});
    button.onclick=async()=>{
      if ($("#tab-routers").classList.contains("hidden")) $("nav button[data-tab=routers]").click();
      const panel=$('#healthPanel');
      const request=++healthRequestNumber;
      panel.classList.remove('hidden');
      panel.textContent='جارٍ تحميل القياسات…';
      panel.scrollIntoView({block:'start'});
      try {
        const h=await api('GET','/routers/'+router.id+'/health');
        if(request!==healthRequestNumber) return;
        const close=el('button',{class:'ghost',text:'إغلاق'});
        close.onclick=()=>{panel.classList.add('hidden'); panel.replaceChildren();};
        const title=el('h2',{text:'سجل الاتصال · '+router.network_name+' · '+router.serial});
        const labels=['Google','الخادم','البوابة','الوجهة الرابعة'];
        const status=h.pending?'بانتظار أول قياس':!h.enabled?'غير مفعّلة':h.stale?'لم تصل قياسات حديثة':'تصل القياسات';
        const summary=el('p',{class:h.stale?'bad':'ok',text:status+' · '+h.count+' دقيقة مسجلة خلال ٢٤ ساعة'});
        const view=el('div',{class:'table-wrap'});
        const tabs=el('div',{class:'chips'});
        const hourly=el('button',{text:'آخر ٢٤ ساعة',class:'ghost'});
        const daily=el('button',{text:'ملخص ٣٠ يوماً',class:'ghost'});
        tabs.append(hourly,daily);
        const fmt=v=>v==null?'—':(v.ms==null?'بلا رد':v.ms+' ms')+' · '+v.loss+'%';
        function render(day){
          hourly.setAttribute('aria-pressed',String(!day)); daily.setAttribute('aria-pressed',String(day));
          const table=el('table'), body=el('tbody');
          const row=(tag,arr)=>el('tr',{},...arr.map(text=>el(tag,{text})));
          table.append(row('th',day?['اليوم UTC','الوجهة','الحزم المرسلة','الزمن والفقد']:['وقت القياس التقريبي',...labels,'عنوان الرابعة']),body);
          view.replaceChildren(table);
          const data=day?h.daily:h.rows;
          if(!data.length) {view.textContent='لا توجد عينات في هذه الفترة.';return;}
          let index=0;
          const more=el('button',{class:'ghost',text:'عرض المزيد'});
          function append(){
            for(const r of data.slice(index,index+60)) {
              body.append(row('td',day?[new Date(r.at).toISOString().slice(0,10),r.label||labels[r.destination],r.sent,fmt(r)]:
                [new Date(r.at).toLocaleString('ar'),...r.values.map(fmt),r.target||'—']));
            }
            index+=60;
            if(index>=data.length) more.remove();
          }
          more.onclick=append; view.append(more); append();
        }
        hourly.onclick=()=>render(false);daily.onclick=()=>render(true);
        panel.replaceChildren(el('div',{class:'row'},title,close),summary,tabs,
          el('p',{class:'muted',text:'— تعني أن القياس غير متاح. الدقائق التي لم تصل إلى الخادم لا تُحسب فقداً للحزم.'}),view);
        render(false);
      } catch(e) {if(request===healthRequestNumber) panel.textContent=e.message;}
    };
    return button;
  }
  function healthCell(r) {
    const parts = [];
    if (r.cpu != null) parts.push(`${r.cpu}%`);
    if (r.mem_free_kb != null && r.mem_total_kb > 0) {
      const usedPct = 100 - Math.round((r.mem_free_kb * 100) / r.mem_total_kb);
      parts.push(`ذاكرة ${usedPct}%`);
    }
    return parts.length ? parts.join(' · ') : '—';
  }

  async function loadRouters() {
    try {
      const rows = await api('GET', '/routers');
      const body = $('#routerRows');
      body.replaceChildren(...rows.map((r) => el('tr', {},
        el('td', {}, el('span', { class: r.online ? 'ok' : 'bad', text: r.online ? 'متصل' : 'غير متصل' })),
        el('td', {}, el('code', { text: r.serial ?? '—' })),
        el('td', {}, el('div', { text: r.network_name }), el('div', { class: 'muted', text: r.email })),
        el('td', {}, el('code', { text: r.tunnel_ip })),
        el('td', { text: r.last_seen ? new Date(r.last_seen).toLocaleString('ar') : 'لم يتصل بعد' }),
        el('td', { text: r.latency_ms != null ? `${r.latency_ms} ms` : '—' }),
        el('td', { text: healthCell(r) }),
        el('td', {}, el('div', { class: 'row' }, historyButton(r), backupsButton(r), deleteRouterButton(r))),
      )));
    } catch (err) { say(err.message, true); }
  }

  // ---- app releases ------------------------------------------------------------------
  let releaseMaxBytes = 100 * 1024 * 1024;
  const mb = (n) => (n < 1048576 ? `${Math.max(1, Math.round(n / 1024))} KB` : `${(n / 1048576).toFixed(1)} MB`);

  function armedButton(label, confirmLabel, action) {
    const btn = el('button', { class: 'ghost', text: label });
    let armed = false;
    let timer = null;
    const reset = () => { armed = false; btn.textContent = label; btn.classList.remove('bad'); btn.disabled = false; };
    btn.addEventListener('click', async () => {
      if (!armed) {
        armed = true;
        btn.textContent = confirmLabel;
        btn.classList.add('bad');
        timer = setTimeout(reset, 4000);
        return;
      }
      clearTimeout(timer);
      btn.disabled = true;
      try { await action(); } catch (err) { say(err.message, true); reset(); }
    });
    return btn;
  }

  async function loadReleases() {
    $('#stableLink').textContent = `${location.origin}/download/app.apk`;
    try {
      const data = await api('GET', '/releases');
      releaseMaxBytes = data.max_bytes;
      const body = $('#releaseRows');
      if (!data.releases.length) {
        body.replaceChildren(el('tr', {}, el('td', { colspan: '7', class: 'muted', text: 'لم يُرفع أي إصدار بعد.' })));
        return;
      }
      body.replaceChildren(...data.releases.map((r) => {
        const actions = el('div', { class: 'row' });
        if (!r.active) {
          actions.append(armedButton('تعيين كحالي', 'اضغط للتأكيد', async () => {
            await api('POST', `/releases/${r.id}/activate`);
            say(`الإصدار ${r.version_name} هو الحالي الآن`);
            loadReleases();
          }));
          actions.append(armedButton('حذف', 'اضغط للتأكيد', async () => {
            await api('DELETE', `/releases/${r.id}`);
            say(`حُذف الإصدار ${r.version_name}`);
            loadReleases();
          }));
        }
        return el('tr', {},
          el('td', {}, el('strong', { text: r.version_name }), el('div', { class: 'muted', text: `code ${r.version_code}` }),
            r.notes ? el('div', { class: 'muted', text: r.notes }) : ''),
          el('td', { text: new Date(r.created_at).toLocaleString('ar') }),
          el('td', { text: mb(r.size) }),
          el('td', { text: String(r.downloads) }),
          el('td', {}, el('span', { class: r.active ? 'badge ok' : 'badge muted', text: r.active ? 'نشط' : 'مؤرشف' })),
          el('td', {}, el('code', { title: r.sha256, text: r.sha256.slice(0, 16) + '…' })),
          el('td', {}, actions),
        );
      }));
    } catch (err) { say(err.message, true); }
  }

  $('#releaseForm').addEventListener('submit', (e) => {
    e.preventDefault();
    const form = e.target;
    const f = new FormData(form);
    const file = f.get('apk');
    if (!file || !file.size) return say('اختر ملف APK أولاً', true);
    if (!/\.apk$/i.test(file.name)) return say('الملف يجب أن يكون بصيغة .apk', true);
    if (file.size > releaseMaxBytes) return say(`الملف أكبر من الحد المسموح (${mb(releaseMaxBytes)})`, true);

    const query = new URLSearchParams({
      version_name: String(f.get('version_name')).trim(),
      version_code: String(f.get('version_code')).trim(),
      notes: String(f.get('notes') ?? '').trim(),
    });
    const bar = $('#releaseProgress');
    const state = $('#releaseState');
    const submit = $('#releaseSubmit');
    const finish = () => { submit.disabled = false; bar.classList.add('hidden'); };

    submit.disabled = true;
    bar.value = 0;
    bar.classList.remove('hidden');
    state.textContent = 'جارٍ الرفع…';

    // fetch cannot report upload progress, so this one request uses XMLHttpRequest.
    const xhr = new XMLHttpRequest();
    xhr.open('POST', `/owner/api/releases?${query}`);
    xhr.withCredentials = true;
    xhr.setRequestHeader('Content-Type', 'application/vnd.android.package-archive');
    xhr.upload.addEventListener('progress', (ev) => {
      if (!ev.lengthComputable) return;
      bar.value = (ev.loaded * 100) / ev.total;
      state.textContent = ev.loaded >= ev.total ? 'جارٍ فحص الملف…' : `${Math.round(bar.value)}%`;
    });
    xhr.addEventListener('load', () => {
      finish();
      let data = {};
      try { data = JSON.parse(xhr.responseText); } catch { /* not JSON */ }
      if (xhr.status === 401) return showLogin('انتهت الجلسة، سجّل الدخول من جديد.');
      if (xhr.status !== 201) { state.textContent = ''; return say(data.error || `فشل الرفع (${xhr.status})`, true); }
      state.textContent = '';
      form.reset();
      say(`نُشر الإصدار ${data.version_name}. SHA-256: ${data.sha256}`);
      loadReleases();
    });
    xhr.addEventListener('error', () => { finish(); state.textContent = ''; say('انقطع الاتصال أثناء الرفع، حاول مرة أخرى.', true); });
    xhr.send(file);
  });

  // ---- router backups: list, pick two, compare --------------------------------------
  const REASON = { first: 'أول نسخة', config_change: 'تغيّر في الإعدادات', scheduled: 'نسخة مجدولة', manual: 'يدوية' };
  const CATEGORY = {
    users: 'المستخدمون', passwords: 'كلمات المرور', interfaces: 'الواجهات', firewall: 'Firewall', ip_pools: 'IP Pools',
    hotspot: 'Hotspot', pppoe: 'PPPoE', routes: 'Routes', network: 'الشبكة', wireless: 'اللاسلكي',
    queues: 'السرعات', system: 'النظام', other: 'أخرى',
  };
  const bk = { router: null, list: [], from: null, to: null, cats: new Set(), allCats: {} };
  const when = (iso) => new Date(iso).toLocaleString('ar');
  const kb = (n) => (n < 1048576 ? `${Math.max(1, Math.round(n / 1024))} KB` : `${(n / 1048576).toFixed(1)} MB`);

  function changeText(s) {
    if (!s) return '—';
    if (!s.total) return 'لا فرق في الإعدادات';
    const parts = [];
    if (s.added) parts.push(`+${s.added}`);
    if (s.removed) parts.push(`−${s.removed}`);
    if (s.modified) parts.push(`~${s.modified}`);
    const cats = Object.keys(s.categories ?? {}).filter((k) => k !== 'passwords').map((k) => CATEGORY[k] ?? k);
    return `${parts.join(' ')}${cats.length ? ` · ${cats.join('، ')}` : ''}`;
  }

  function backupsButton(r) {
    const b = el('button', { class: 'ghost', text: 'النسخ' });
    b.addEventListener('click', () => openBackups(r));
    return b;
  }

  async function openBackups(r) {
    try {
      const data = await api('GET', `/routers/${r.id}/backups`);
      if ($('#tab-routers').classList.contains('hidden')) $('nav button[data-tab="routers"]').click();
      bk.router = r;
      bk.list = data.backups;
      bk.cats = new Set();
      const rscs = bk.list.filter((x) => x.kind === 'rsc');
      bk.to = rscs[0]?.id ?? null;
      bk.from = rscs[1]?.id ?? null;
      $('#backupTitle').textContent = `نسخ الراوتر ${r.serial ?? r.id} — ${r.network_name}`;
      $("#archivePolicy").textContent = "حد الاحتفاظ · RSC "+data.keep+" · BACKUP "+data.keep_binary+" · آخر فحص "+(data.checked_at ? when(data.checked_at) : "—");
      $('#backupPanel').classList.remove('hidden');
      renderBackupList();
      $('#diffBox').replaceChildren();
      if (bk.from && bk.to) await runCompare();
      else if (!bk.list.length) $('#diffBox').append(el('p', { class: 'muted', text: 'لا توجد نسخ بعد. يرفع الراوتر نسخته تلقائياً بعد التسجيل بالسكربت.' }));
      else $('#diffBox').append(el('p', { class: 'muted', text: 'تلزم نسختان (RSC) على الأقل للمقارنة.' }));
      $('#backupPanel').scrollIntoView({ behavior: 'smooth', block: 'start' });
    } catch (err) { say(err.message, true); }
  }

  function renderBackupList() {
    const radio = (name, id, checked, onPick) => {
      const i = el('input', { type: 'radio', name, style: 'flex:0 0 auto' });
      i.checked = checked;
      i.addEventListener('change', () => { onPick(id); bk.cats = new Set(); });
      return i;
    };
    $('#backupRows').replaceChildren(...bk.list.map((b) => {
      const isRsc = b.kind === 'rsc';
      return el('tr', {},
        el('td', {}, isRsc ? radio('bkfrom', b.id, b.id === bk.from, (id) => { bk.from = id; }) : ''),
        el('td', {}, isRsc ? radio('bkto', b.id, b.id === bk.to, (id) => { bk.to = id; }) : ''),
        el('td', { text: when(b.created_at) }),
        el('td', { text: isRsc ? 'RSC' : 'Backup' }),
        el('td', {}, el('div', { text: REASON[b.reason] ?? b.reason }), b.note ? el('div', { class: 'muted', text: b.note }) : ''),
        el('td', { text: changeText(b.summary) }),
        el('td', { text: kb(b.size) }),
        el('td', {}, el('a', { href: `/owner/api/routers/${bk.router.id}/backups/${b.id}`, text: 'تنزيل' })),
      );
    }));
  }

  $('#compareBtn').addEventListener('click', () => { bk.cats = new Set(); runCompare(); });
  $('#backupClose').addEventListener('click', () => $('#backupPanel').classList.add('hidden'));

  async function runCompare() {
    if (!bk.from || !bk.to) return say('اختر نسختين للمقارنة', true);
    if (bk.from === bk.to) return say('اختر نسختين مختلفتين', true);
    const q = new URLSearchParams({ from: bk.from, to: bk.to });
    if (bk.cats.size) q.set('category', [...bk.cats].join(','));
    try {
      const d = await api('GET', `/routers/${bk.router.id}/backups/diff?${q}`);
      if (!bk.cats.size) bk.allCats = d.summary.categories;
      renderDiff(d, q);
    } catch (err) { say(err.message, true); }
  }

  function renderDiff(d, q) {
    const box = $('#diffBox');
    const s = d.summary;
    const head = el('div', { style: 'margin-top:12px' },
      el('h2', { text: `من ${when(d.from.created_at)} إلى ${when(d.to.created_at)}` }),
      el('div', {},
        el('span', { class: 'ok', text: `+${s.added} مضاف` }), '  ',
        el('span', { class: 'bad', text: `−${s.removed} محذوف` }), '  ',
        el('span', { text: `~${s.modified} معدّل` }), '  ',
        el('span', { class: 'muted', text: `· ${s.sections.length} قسم` }),
      ),
    );

    // Category filter: the chips come from the unfiltered counts, so they stay put while one is selected.
    const chips = el('div', { class: 'chips noprint' });
    for (const [key, c] of Object.entries(bk.allCats)) {
      const chip = el('button', { class: 'ghost', type: 'button', 'aria-pressed': String(bk.cats.has(key)), text: `${CATEGORY[key] ?? key} (${c.added + c.removed + c.modified})` });
      chip.addEventListener('click', () => { if (bk.cats.has(key)) bk.cats.delete(key); else bk.cats.add(key); runCompare(); });
      chips.append(chip);
    }

    const csv = new URLSearchParams(q);
    csv.set('format', 'csv');
    const tools = el('div', { class: 'row noprint' },
      el('a', { href: `/owner/api/routers/${bk.router.id}/backups/diff?${csv}`, text: 'تصدير إلى Excel (CSV)' }),
      (() => { const b = el('button', { class: 'ghost', type: 'button', text: 'طباعة / حفظ PDF' }); b.addEventListener('click', () => window.print()); return b; })(),
    );

    const body = el('div', {});
    if (!d.sections.length) body.append(el('p', { class: 'muted', text: 'لا توجد فروقات في هذه الفئة.' }));
    if (d.truncated) body.append(el('p', { class: 'bad', text: 'النتيجة كبيرة، عُرض جزء منها فقط. استخدم فلتر الفئات لتضييقها.' }));
    const mark = { added: '+', removed: '−', modified: '~' };
    for (const sec of d.sections) {
      body.append(el('div', { class: 'sec-title' }, el('code', { text: sec.section }), ' ', el('span', { class: 'muted', text: CATEGORY[sec.category] ?? sec.category })));
      for (const c of sec.changes) {
        if (c.type === 'modified') {
          body.append(el('div', { class: 'chg chg-modified' }, el('span', { class: 'mark', text: '~' }),
            // The Arabic label sits in its own element: mixed in one block with the LTR line it scrambles the order.
            el('div', { style: 'min-width:0;flex:1 1 auto' },
              el('div', { class: 'pair' }, el('span', { class: 'lbl', text: 'قبل' }), el('div', { class: 'line', text: c.old })),
              el('div', { class: 'pair' }, el('span', { class: 'lbl', text: 'بعد' }), el('div', { class: 'line', text: c.text })),
              c.secret_changed ? el('div', { class: 'muted', text: 'تغيّرت كلمة سر أو مفتاح (القيمة غير معروضة)' }) : '')));
        } else {
          body.append(el('div', { class: `chg chg-${c.type}` }, el('span', { class: 'mark', text: mark[c.type] }), el('div', { class: 'line', text: c.text })));
        }
      }
    }
    box.replaceChildren(head, chips, tools, body);
  }

  // ---- start: is there already a session? ------------------------------------------
  api('GET', '/me').then(showApp).catch(() => showLogin(''));
})();
