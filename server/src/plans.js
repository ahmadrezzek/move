import { randomUUID } from 'node:crypto';

export const additions = {
  localDns:'توجيه DNS المحلي',whatsapp:'استثناء واتساب',pubg:'استثناء ببجي',testSpeed:'استثناء قياس السرعة',testBlock:'حظر قياس السرعة',
  family:'الحماية العائلية',antiShare:'منع مشاركة الهوتسبوت',queueOrder:'ترتيب طوابير الهوتسبوت'
};
const finance = { ledgerCloud:'مزامنة السجل المالي واستعادته', ledgerCorrect:'عكس الحركات المالية', routerExpiry:'جدولة انتهاء الاشتراك على الراوتر' };
export const features = {
  ...finance,
  ...additions,
  broadband:'مشتركو البرودباند والسرعات', hotspot:'الهوتسبوت والبطاقات', billing:'الدفعات',
  sales:'تقارير المبيعات', network:'القطاعات والمستقبلات', reports:'تقارير المشتركين',
  health:'مؤشرات جودة الشبكة', alerts:'شاشة الإشعارات', vpn:'الدخول الخارجي VPN',
  backups:'عرض وتنزيل نسخ الخادم', free:'فتح السرعة', dhcp:'حماية DHCP'
};
const all = Object.keys(features);
export function initPlans(db) {
  db.exec(`CREATE TABLE IF NOT EXISTS feature_plans (
    id TEXT PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, days INTEGER NOT NULL,
    cents INTEGER NOT NULL, flags TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 1);
    CREATE TABLE IF NOT EXISTS feature_overrides (
    account_id INTEGER PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
    rules TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 1);`);
  const seed = db.prepare('INSERT OR IGNORE INTO feature_plans(id,name,days,cents,flags) VALUES(?,?,?,?,?)');
  seed.run('trial','الفترة التجريبية',5,0,JSON.stringify(all));
  seed.run('paid','الاشتراك الأساسي',30,0,JSON.stringify(all));
  seed.run('global','الإتاحة العامة',0,0,JSON.stringify(all));
  // Seed once on upgrades. Never grant new features to custom plans implicitly.
  db.exec('CREATE TABLE IF NOT EXISTS feature_versions(version INTEGER PRIMARY KEY)');
  db.exec('BEGIN IMMEDIATE');
  try {
    if(db.prepare('INSERT OR IGNORE INTO feature_versions VALUES(43)').run().changes) {
      for(const row of db.prepare("SELECT id,flags FROM feature_plans WHERE id IN ('global','trial','paid')").all()) {
        const flags = JSON.parse(row.flags);
        const keys = Object.keys(additions);
        const standard = all.filter(k=>!keys.includes(k) && !(k in finance)).every(k=>flags.includes(k));
        if(row.id==='global' || standard) db.prepare('UPDATE feature_plans SET flags=? WHERE id=?')
          .run(JSON.stringify([...new Set([...flags,...keys])]),row.id);
      }
    }
    if(db.prepare('INSERT OR IGNORE INTO feature_versions VALUES(50)').run().changes) {
      for(const row of db.prepare("SELECT id,flags FROM feature_plans WHERE id IN ('global','trial','paid')").all()) {
        const flags=JSON.parse(row.flags);
        if(all.filter(k=>!(k in finance)).every(k=>flags.includes(k)))
          db.prepare('UPDATE feature_plans SET flags=?, revision=revision+1 WHERE id=?').run(JSON.stringify(all),row.id);
      }
    }
    db.exec('COMMIT');
  } catch(e) {db.exec('ROLLBACK');throw e;}
}
const unpack = p => ({...p,flags:JSON.parse(p.flags)});
export function plans(db) {
  return db.prepare('SELECT * FROM feature_plans ORDER BY rowid').all().map(unpack);
}
export function policy(db,id,now = new Date().toISOString()) {
  const lic = db.prepare("SELECT id,plan,expires_at FROM licences WHERE account_id=? AND status='active' AND expires_at>? ORDER BY (plan='trial'),expires_at DESC,id DESC LIMIT 1").get(id,now);
  const find = key => db.prepare('SELECT * FROM feature_plans WHERE id=?').get(key);
  const plan = unpack((lic && lic.plan !== 'global' && find(lic.plan)) || find('paid'));
  const global = unpack(find('global'));
  const row = db.prepare('SELECT * FROM feature_overrides WHERE account_id=?').get(id);
  const rules = JSON.parse(row?.rules ?? '{}');
  const transitions = {};
  const allowed = all.filter(k => {
    if (!lic || !global.flags.includes(k)) return false;
    const r = rules[k];
    if (!r || (r.until && r.until <= now)) return plan.flags.includes(k);
    if (r.until && r.until < lic.expires_at) transitions[k] = {at:r.until,allow:plan.flags.includes(k)};
    return r.allow;
  });
  return { licence:lic?.id ?? null, expires:lic?.expires_at ?? null, plan:lic ? plan.id : null,
    name:lic ? plan.name : '', rules, revision:row?.revision ?? 0, allowed, transitions };
}

export function changePlan(db, body, audit) {
  const bad = error => ({error});
  if (!body || typeof body !== 'object') return bad('بيانات غير صحيحة');
  if (body.kind === 'plan') {
    const {flags,days,cents,revision} = body;
    const id = body.id === '' ? randomUUID() : body.id;
    if (typeof id !== 'string') return bad('معرّف غير صالح');
    const old = db.prepare('SELECT * FROM feature_plans WHERE id=?').get(id);
    if ((body.id && !old) || (old?.revision ?? 0) !== revision) return bad('تغيّرت الباقة. حدّث الصفحة');
    const name = typeof body.name === 'string' ? body.name.trim() : '';
    if (!name || name.length > 60 || db.prepare('SELECT 1 FROM feature_plans WHERE name=? AND id<>?').get(name,id)) return bad('اختر اسماً مختلفاً للباقة');
    if (!Number.isInteger(days) || days < (id==='global'?0:1) || days>3650 || !Number.isInteger(cents) || cents<0 || cents>100000000 ||
        !Array.isArray(flags) || !flags.every(k=>all.includes(k))) return bad('راجع المدة والسعر والمزايا');
    if (['trial','global'].includes(id) && (days!==old.days || cents!==0 || name!==old.name)) return bad('إعداد ثابت');
    db.prepare(`INSERT INTO feature_plans(id,name,days,cents,flags) VALUES(?,?,?,?,?)
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,days=excluded.days,cents=excluded.cents,flags=excluded.flags,revision=revision+1`)
      .run(id,name,days,cents,JSON.stringify([...new Set(flags)]));
    audit(null,'plan.save',JSON.stringify({id,name,days,cents,flags}));
    return {id};
  }
  const {account,revision,rules,plan,renew} = body;
  if (body.kind!=='account' || !Number.isSafeInteger(account) || !db.prepare('SELECT 1 FROM accounts WHERE id=? AND activated_at IS NOT NULL').get(account))
    return bad('اختر حساباً مفعلاً');
  const prev = policy(db,account);
  if (prev.revision!==revision || prev.licence!==body.licence || prev.expires!==body.expires) return bad('تغيّر الحساب. حدّث الصفحة');
  if (!rules || Array.isArray(rules) || typeof rules!=='object' || typeof renew!=='boolean') return bad('صلاحيات غير صالحة');
  const clean = {};
  for (const [k,r] of Object.entries(rules)) {
    if (!all.includes(k) || typeof r?.allow !== 'boolean' || (r.until !== null && (typeof r.until!=='string' ||
        !Number.isFinite(Date.parse(r.until)) || new Date(r.until).toISOString()!==r.until))) return bad('راجع الاستثناء والتاريخ');
    clean[k]={allow:r.allow,until:r.until};
  }
  const item = typeof plan==='string' && db.prepare("SELECT * FROM feature_plans WHERE id=? AND id!='global'").get(plan);
  if (!item || item.revision!==body.planRevision || (plan==='trial' && (renew || prev.plan!=='trial'))) return bad('اختر باقة متاحة. التجربة تُمنح مرة واحدة');
  if (!prev.licence && !renew) return bad('يتطلب الحساب اشتراكاً جديداً');
  const now = new Date().toISOString();
  const expires = renew ? new Date((prev.expires ? Date.parse(prev.expires) : Date.now())+item.days*86400000).toISOString() : prev.expires;
  if (prev.licence) db.prepare('UPDATE licences SET plan=?,expires_at=? WHERE id=? AND account_id=?').run(plan,expires,prev.licence,account);
  else {
    const last = db.prepare('SELECT id FROM licences WHERE account_id=? ORDER BY serial IS NOT NULL DESC,id DESC LIMIT 1').get(account);
    if (last) db.prepare("UPDATE licences SET plan=?,status='active',starts_at=?,expires_at=? WHERE id=?").run(plan,now,expires,last.id);
    else db.prepare("INSERT INTO licences(account_id,plan,status,starts_at,expires_at,created_at) VALUES(?,?,'active',?,?,?)").run(account,plan,now,expires,now);
  }
  db.prepare(`INSERT INTO feature_overrides(account_id,rules) VALUES(?,?)
    ON CONFLICT(account_id) DO UPDATE SET rules=excluded.rules,revision=revision+1`).run(account,JSON.stringify(clean));
  audit(account,'plan.assign',JSON.stringify({plan,expires,rules:clean}));
  return {account};
}
