// Platform owner sign-in.
(() => {
  const english = document.documentElement.lang === 'en';
  const form = document.getElementById('form');
  const msg = document.getElementById('msg');
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    msg.textContent = '';
    const f = new FormData(form);
    const btn = form.querySelector('button[type=submit]');
    btn.disabled = true;
    try {
      const res = await fetch('/owner/api/login', {
        method: 'POST',
        credentials: 'same-origin',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ email: f.get('email'), password: f.get('password'), code: f.get('code') || '' }),
      });
      if (res.status === 429) throw new Error(english ? 'Too many attempts. Try again later.' : 'محاولات كثيرة، حاول لاحقاً.');
      if (!res.ok) throw new Error(english ? 'Check your sign-in details and authenticator code.' : 'تعذّر تسجيل الدخول. تحقّق من البيانات ورمز المصادقة.');
      location.assign('/owner');
    } catch (err) {
      msg.textContent = err.message;
      btn.disabled = false;
    }
  });
})();
