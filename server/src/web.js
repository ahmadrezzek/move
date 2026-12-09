/** Public marketing site and platform owner sign-in page. */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { currentRelease, download } from './releases.js';

const here = dirname(fileURLToPath(import.meta.url));
const UI = join(here, 'web-ui');
const htmlHeaders = () => ({
  'Content-Type': 'text/html; charset=utf-8',
  'Content-Security-Policy': "default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
  'Referrer-Policy': 'strict-origin-when-cross-origin',
  'Cache-Control': 'no-cache',
});

const esc = (v) => String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

/** Public links from config. Only https links are shown. */
function siteLinks(cfg, english) {
  const apk = /^https:\/\//.test(cfg.apkUrl ?? '') ? cfg.apkUrl : '';
  const wa = /^\d{8,15}$/.test(cfg.ownerWhatsapp ?? '') ? cfg.ownerWhatsapp : '';
  const apkBlock = apk
    ? `<a class="btn" href="${esc(apk)}" rel="noopener">${english ? 'Download ARAM-TEK' : 'تحميل تطبيق ARAM-TEK'}</a>`
    : `<span class="btn disabled" aria-disabled="true">${english ? 'Download coming soon' : 'تحميل التطبيق قريباً'}</span>`;
  const waBlock = wa
    ? `<a class="btn ghost" href="https://wa.me/${esc(wa)}" rel="noopener">${english ? 'Chat on WhatsApp' : 'تواصل معنا عبر واتساب'}</a>`
    : (english ? 'Contact details coming soon' : 'معلومات التواصل قريباً');
  return { apkBlock, waBlock };
}

export function createWebRoutes(cfg, db) {
  return function handleWeb(req, res, parts, method) {
    if (method !== 'GET') return false;

    if (parts.join('/') === 'download/app.apk') return download(db, cfg, res);
    const english = new URL(req.url, 'http://localhost').searchParams.get('lang') === 'en';
    if (parts.length === 0) {
      const copy = cfg.siteCopy[english ? 'en' : 'ar'];
      const labels = english
        ? { privacy: 'Privacy policy', terms: 'Terms of use', refunds: 'Refund policy' }
        : { privacy: 'سياسة الخصوصية', terms: 'شروط الاستخدام', refunds: 'سياسة استرداد الأموال' };
      const policies = Object.entries(labels).map(([key, label]) =>
        `<details class="card"><summary>${label}</summary><p>${esc(copy[key] || (english ? 'Pending publication' : 'بانتظار النشر'))}</p></details>`
      ).join('');
      const plans = copy.plans || (english ? 'Contact us for current prices.' : 'تواصل معنا لمعرفة الأسعار الحالية.');
      const release = currentRelease(db);
      const { apkBlock, waBlock } = siteLinks(cfg, english);
      const html = readFileSync(join(UI, english ? 'landing-en.html' : 'landing.html'), 'utf8')
        .replace('{{APK_BLOCK}}', () => release
          ? `<a class="btn" href="/download/app.apk">${english ? 'Download app' : 'تحميل التطبيق'} · ${esc(release.name)}</a>
            <small dir="ltr">SHA-256 <code>${release.digest}</code></small>`
          : apkBlock)
        .replace('{{WA_BLOCK}}', () => waBlock)
        .replace('{{PLANS}}', () => `<p class="copy">${esc(plans)}</p>`)
        .replace('{{POLICIES}}', () => policies);
      res.writeHead(200, htmlHeaders());
      res.end(html);
      return true;
    }
    if (parts.length === 1 && parts[0] === 'login') {
      res.writeHead(200, htmlHeaders());
      res.end(readFileSync(join(UI, english ? 'login-en.html' : 'login.html')));
      return true;
    }

    if (parts.length !== 2 || parts[0] !== 'web') return false;
    const file = parts[1];
    const contentType = { 'site.css': 'text/css', 'login.js': 'text/javascript' };
    if (!Object.hasOwn(contentType, file)) return false;
    res.writeHead(200, {
      'Content-Type': `${contentType[file]}; charset=utf-8`,
      'Cache-Control': 'no-cache',
      'X-Content-Type-Options': 'nosniff',
    });
    res.end(readFileSync(join(UI, file)));
    return true;
  };
}
