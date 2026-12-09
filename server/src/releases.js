import { createHash, randomUUID } from 'node:crypto';
import { createWriteStream, createReadStream, openSync, rmSync, existsSync } from 'node:fs';
import { mkdir } from 'node:fs/promises';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { pipeline } from 'node:stream/promises';

const check = promisify(execFile);
const validator = fileURLToPath(new URL('./check_apk.py', import.meta.url));
const limit = 100 * 1024 * 1024;

export function currentRelease(db) {
  return db.prepare('SELECT * FROM releases WHERE active=1').get();
}

export function download(db, cfg, res) {
  const release = currentRelease(db);
  if (!release) return false;
  const path = join(cfg.apkDir, release.file);
  let fd;
  try {
    fd = openSync(path, 'r');
  } catch {
    res.writeHead(503).end();
    return true;
  }
  res.writeHead(200, {
    'Content-Type': 'application/vnd.android.package-archive',
    'Content-Disposition': 'attachment; filename="app.apk"',
    'Content-Length': release.size,
    'X-Content-Type-Options': 'nosniff',
    'Cache-Control': 'no-store',
    'X-SHA256': release.digest,
  });
  res.once('finish', () => db.prepare('UPDATE releases SET downloads=downloads+1 WHERE id=?').run(release.id));
  pipeline(createReadStream(path, { fd }), res).catch(() => res.destroy());
  return true;
}

function change(db, operation) {
  db.exec('BEGIN IMMEDIATE');
  try {
    operation();
    db.exec('COMMIT');
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  }
}

export async function releases(db, cfg, req, parts, reply, log, authorized) {
  if (req.method === 'GET' && parts.length === 3) {
    return reply(200, db.prepare('SELECT id,name,code,notes,created,size,digest,downloads,active FROM releases ORDER BY code DESC').all());
  }
  if (req.method === 'POST' && parts.length === 3) {
    let metadata;
    try {
      metadata = JSON.parse(decodeURIComponent(req.headers['x-apk-metadata']));
    } catch {
      return reply(400, { error: 'بيانات الإصدار غير صالحة' });
    }
    const { name, code, notes = '', filename } = metadata ?? {};
    if (!Number.isSafeInteger(code) || code < 1 || code > 2100000000 ||
        typeof name !== 'string' || !name.trim() || name.length > 80 ||
        typeof notes !== 'string' || notes.length > 1500 || !/\.apk$/i.test(filename)) {
      return reply(400, { error: 'تحقق من اسم الإصدار ورقمه وامتداد APK' });
    }
    const size = Number(req.headers['content-length']);
    if (!Number.isSafeInteger(size) || size < 1 || size > limit) return reply(413, { error: 'الحد الأقصى 100 ميغابايت' });
    await mkdir(cfg.apkDir, { recursive: true, mode: 0o700 });
    const file = randomUUID() + '.apk';
    const path = join(cfg.apkDir, file);
    let published = false;
    try {
      const hash = createHash('sha256');
      req.on('data', chunk => hash.update(chunk));
      await pipeline(req, createWriteStream(path, { flags: 'wx', mode: 0o600 }));
      try {
        await check('python3', ['-I', validator, path], { timeout: 20000 });
      } catch (error) {
        if (error.code === 'ENOENT') throw error;
        return reply(400, { error: 'أرشيف APK تالف أو يفتقد AndroidManifest.xml' });
      }
      if (!authorized()) return reply(401, { error: 'انتهت الجلسة' });
      change(db, () => {
        if (db.prepare('SELECT 1 FROM releases WHERE code>=?').get(code)) return;
        db.exec('UPDATE releases SET active=0 WHERE active=1');
        db.prepare('INSERT INTO releases(name,code,notes,created,size,digest,file,active) VALUES(?,?,?,?,?,?,?,1)')
          .run(name.trim(), code, notes, new Date().toISOString(), size, hash.digest('hex'), file);
        log('apk.publish', String(code));
      });
      published = !!db.prepare('SELECT 1 FROM releases WHERE file=?').get(file);
      return published ? reply(201, { code }) : reply(409, { error: 'اختر رقم إصدار أعلى من جميع الإصدارات المحفوظة' });
    } finally {
      if (!published) rmSync(path, { force: true });
    }
  }
  const activate = req.method === 'POST' && parts.length === 5 && parts[4] === 'activate';
  const remove = req.method === 'DELETE' && parts.length === 4;
  if (!activate && !remove) return reply(404, { error: 'not found' });
  const row = db.prepare('SELECT * FROM releases WHERE id=?').get(parts[3]);
  if (!row) return reply(404, { error: 'الإصدار غير موجود' });
  if (row.active) return reply(409, { error: 'الإصدار الحالي محمي' });
  const path = join(cfg.apkDir, row.file);
  if (activate && !existsSync(path)) return reply(409, { error: 'ملف الإصدار مفقود' });
  change(db, () => {
    if (activate) {
      db.exec('UPDATE releases SET active=0 WHERE active=1');
      db.prepare('UPDATE releases SET active=1 WHERE id=?').run(row.id);
    } else {
      db.prepare('DELETE FROM releases WHERE id=? AND active=0').run(row.id);
    }
    log(activate ? 'apk.activate' : 'apk.delete', String(row.code));
  });
  if (remove) rmSync(path, { force: true });
  return reply(200, { code: row.code });
}
