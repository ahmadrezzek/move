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
    if (res.status === 401) location.replace('/login');
    if (!res.ok) throw new Error(data.error || `خطأ ${res.status}`);
    return data;
  }

  function showApp(me) {
    $('#app').classList.remove('hidden');
    $('#who').textContent = `مرحباً، ${me.email}`;
    loadAccounts();
  }

  $('#logout').addEventListener('click', async () => {
    try {
      await api('POST', '/logout');
      location.replace('/login');
    } catch (err) {
      say(err.message, true);
    }
  });

  // ---- tabs -----------------------------------------------------------------------
  document.querySelectorAll('nav button').forEach((b) => b.addEventListener('click', () => {
    document.querySelectorAll('nav button').forEach((x) => x.removeAttribute('aria-current'));
    b.setAttribute('aria-current', 'page');
    const tab = b.dataset.tab;
    $('#tab-accounts').classList.toggle('hidden', tab !== 'accounts');
    $('#tab-audit').classList.toggle('hidden', tab !== 'audit');
    $('#tab-routers').classList.toggle('hidden', tab !== 'routers');
    $('#tab-releases').classList.toggle('hidden', tab !== 'releases');
    if (tab === 'releases') loadReleases();
    if (tab === 'audit') loadAudit();
    if (tab === 'routers') loadRouters();
    if (tab === 'accounts') loadAccounts();
  }));

  async function loadReleases() {
    try {
      const rows = await api('GET', '/releases');
      const list = $('#releases');
      list.replaceChildren();
      if (!rows.length) list.textContent = 'لم يُنشر أي إصدار بعد.';
      for (const row of rows) {
        const card = el('article', { class: 'card' },
          el('h3', { text: row.name + ' · ' + row.code + (row.active ? ' · الحالي' : ' · مؤرشف') }),
          el('p', { text: [new Date(row.created).toLocaleString('ar'), row.size + ' بايت', row.downloads + ' تنزيل'].join(' · ') }),
          el('p', { text: row.notes }),
          el('code', { text: 'SHA-256 ' + row.digest }));
        const actions = el('div', { class: 'row' });
        if (row.active) {
          actions.append(el('a', { href: '/download/app.apk', text: 'تنزيل الإصدار الحالي' }));
        } else {
          for (const remove of [false, true]) {
            const button = el('button', { text: remove ? 'حذف' : 'تعيين كإصدار حالي' });
            button.onclick = async () => {
              if (remove && !confirm('حذف الإصدار ' + row.name + ' نهائياً؟')) return;
              button.disabled = true;
              try {
                const path = '/releases/' + row.id + (remove ? '' : '/activate');
                await api(remove ? 'DELETE' : 'POST', path);
                say(remove ? 'حُذف الإصدار' : 'تم تحديث رابط التنزيل');
                await loadReleases();
              } catch (err) {
                say(err.message, true);
                button.disabled = false;
              }
            };
            actions.append(button);
          }
        }
        card.append(actions);
        list.append(card);
      }
    } catch (err) { say(err.message, true); }
  }

  $('#publish').onsubmit = (event) => {
    event.preventDefault();
    const form = event.target;
    const data = new FormData(form);
    const file = data.get('apk');
    const metadata = { filename: file.name, name: data.get('version'), code: Number(data.get('code')), notes: data.get('notes') };
    if (file.size > 100 * 1024 * 1024) return say('الملف يتجاوز 100 ميغابايت', true);
    const request = new XMLHttpRequest();
    request.open('POST', '/owner/api/releases');
    request.responseType = 'json';
    request.setRequestHeader('X-APK-Metadata', encodeURIComponent(JSON.stringify(metadata)));
    const button = form.querySelector('button');
    button.disabled = true;
    say('جارٍ الرفع والتحقق من الملف…');
    $('#progress').value = 0;
    request.upload.onprogress = e => {
      if (e.lengthComputable) $('#progress').value = 100 * e.loaded / e.total;
    };
    request.onloadend = () => {
      button.disabled = false;
      if (request.status === 401) return location.replace('/login');
      if (request.status !== 201) return say(request.response?.error || 'تعذّر نشر الإصدار', true);
      form.reset();
      say('تم نشر الإصدار');
      loadReleases();
    };
    request.send(file);
  };

  // ---- accounts -------------------------------------------------------------------
  async function loadAccounts() {
    try {
      const rows = await api('GET', '/accounts');
      const box = $('#accounts');
      box.replaceChildren();
      if (!rows.length) box.append(el('p', { class: 'muted', text: 'لا توجد حسابات بعد.' }));
      for (const a of rows) box.append(accountCard(a));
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
      const act = el('button', { text: 'تفعيل الحساب' });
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

    const notify = el('button', { class: 'ghost', text: 'إشعار داخل التطبيق' });
    notify.onclick = async () => {
      const message = prompt('نص الإشعار إلى ' + a.email)?.trim();
      if (!message) return;
      if (message.length > 500) return say('الحد الأقصى 500 حرف', true);
      try {
        await api('POST', '/accounts/' + a.id + '/notifications', { message });
        say('تمت إضافة الإشعار إلى صندوق العميل');
      } catch (error) { say(error.message, true); }
    };
    const snapshots = el('div', {});
    const browse = el('button', { class: 'ghost', text: 'نسخ الراوتر وUBNT' });
    browse.onclick = async () => {
      try {
        const rows = await api('GET', '/accounts/' + a.id + '/snapshots');
        snapshots.replaceChildren();
        const files = await api('GET', '/accounts/' + a.id + '/files');
        if (!rows.length && !files.length) snapshots.textContent = 'لا توجد نسخ محفوظة';
        for (const file of files) {
          snapshots.append(el('p', {}, el('a', {
            href: '/owner/api/accounts/' + a.id + '/files/' + file.id,
            text: [file.kind, file.source, file.created, file.size + ' B'].join(' · '),
          })));
        }
        for (const row of rows) {
          snapshots.append(el('p', {}, el('a', {
            href: '/owner/api/accounts/' + a.id + '/snapshots/' + row.id,
            text: [row.serial, row.created, row.reason].join(' · '),
          })));
        }
      } catch (error) { say(error.message, true); }
    };
    const erase = el('button', { class: 'ghost bad', text: 'حذف الحساب' });
    erase.onclick = async () => {
      if (!confirm('سيُحذف حساب ' + a.email + ' وكل بياناته على الخادم نهائياً. هل أنت متأكد؟')) return;
      const confirmation = prompt('اكتب DELETE لتأكيد الحذف');
      if (confirmation !== 'DELETE') return;
      erase.disabled = true;
      try {
        await api('DELETE', '/accounts/' + a.id, { email: a.email, confirm: confirmation });
        say('تم حذف الحساب وبياناته من الخادم');
      } catch (error) { say(error.message, true); }
      await loadAccounts();
    };
    card.append(el('div', { class: 'row' }, browse, notify, erase), snapshots);
    card.append(addLicenceForm(a.id));
    card.append(resetPasswordForm(a.id));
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
    const btn = el('button', { text: 'تمديد' });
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
    const days = el('input', { name: 'days', type: 'number', min: '0', max: '3650', value: '14', placeholder: 'أيام التجربة', style: 'flex:0 0 120px' });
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
        el('td', {}, deleteRouterButton(r)),
      )));
    } catch (err) { say(err.message, true); }
  }

  // ---- start: is there already a session? ------------------------------------------
  api('GET', '/me').then(showApp).catch((err) => {
    $('#app').classList.remove('hidden');
    say(err.message, true);
  });
})();
