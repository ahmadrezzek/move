import {sha256} from './util.js';
// Accept only operation identifiers and an optional subscriber label. Never upload raw log messages.
import { additions } from './plans.js';
const addonActions = Object.fromEntries(Object.entries(additions).flatMap(([key,title])=>[
  [key+'On','تفعيل '+title], [key+'Off','إلغاء '+title], [key+'Error','تعذر تعديل '+title]
]));
const actions = {
  router_down:'انقطاع الراوتر',router_up:'عودة اتصال الراوتر',
  deviceOpen: "فتح الوصول المؤقت لجهاز", deviceClose: "إغلاق الوصول المؤقت لجهاز",
  ...addonActions,
  undo: 'تراجع', extension: 'تعديل التمديد', dishPassword: 'تغيير كلمة مرور الصحن',
  wireless: 'تعديل الشبكة اللاسلكية', add: 'إضافة مشترك', link: 'ربط صحن',
  packageSave: 'حفظ باقة', packageRemove: 'حذف باقة', scriptOn: 'تثبيت سكربت البطاقات',
  scriptOff: 'إزالة سكربت البطاقات', validity: 'تفعيل الصلاحية', monitorOn: 'تفعيل مراقبة الانتهاء',
  monitorOff: 'إيقاف مراقبة الانتهاء', cardsRemove: 'حذف بطاقات', cardsCreate: 'إنشاء بطاقات',
  bypassSave: 'حفظ تخطي الدخول', bypassRemove: 'إزالة تخطي الدخول', guardAdd: 'إضافة حماية DHCP',
  guardRemove: 'إزالة حماية DHCP', paid: 'تسجيل دفعة', unpaid: 'إلغاء دفعة', disable: 'تعطيل مشترك',
  enable: 'تفعيل مشترك', speed: 'تغيير السرعة', delete: 'حذف مشترك', bulk: 'تعديل جماعي',
};
const fields = new Set(['id', 'time', 'action', 'subscriber']);
function valid(e) {
  return e && Object.keys(e).every(k => fields.has(k)) &&
    typeof e.id === 'string' && /^[a-f0-9-]{36}$/.test(e.id) &&
    Number.isSafeInteger(e.time) && e.time > 0 && e.time <= Date.now() + 86400000 &&
    typeof e.action === 'string' && Object.hasOwn(actions, e.action) &&
    typeof e.subscriber === 'string' && e.subscriber.length <= 100 && !/[\x00-\x1f]/.test(e.subscriber);
}

export function saveEvents(db, account, events) {
  if (!Array.isArray(events) || !events.length || events.length > 50) return null;
  events=events.map(e=>e && ['router_up','router_down'].includes(e.kind) && Number.isSafeInteger(e.time) && Object.keys(e).length===2
    ? {id:sha256(e.kind+'@'+e.time).slice(0,36),action:e.kind,time:e.time,subscriber:''} : e);
  if (!events.every(valid)) return null;
  const insert = db.prepare('INSERT INTO app_events(account_id,event_id) VALUES (?,?) ON CONFLICT DO NOTHING');
  const log = db.prepare('INSERT INTO audit(at,account_id,actor,action,detail) VALUES (?,?,?,?,?)');
  let stored = 0;
  db.exec('BEGIN IMMEDIATE');
  try {
    for (const e of events) {
      if (!insert.run(account.id, e.id).changes) continue;
      log.run(new Date(e.time).toISOString(), account.id, 'app', 'app.' + e.action,
        [actions[e.action], e.subscriber].filter(Boolean).join(' — '));
      // Subscriber-only activity keeps the 24-hour policy. Coalesce recent configuration edits.
      if ((Object.hasOwn(addonActions,e.action) || ['packageSave','packageRemove','scriptOn','scriptOff','validity','monitorOn','monitorOff',
        'bypassSave','bypassRemove','guardAdd','guardRemove'].includes(e.action)) &&
        Math.abs(Date.now() - e.time) < 600000) {
        db.prepare(`INSERT OR REPLACE INTO backup_requests(router_id,action,requested_at)
          SELECT id,?,? FROM routers WHERE account_id=?`).run(actions[e.action], new Date().toISOString(), account.id);
      }
      stored++;
    }
    db.exec('COMMIT');
    return { stored };
  } catch (e) {
    db.exec('ROLLBACK');
    throw e;
  }
}
