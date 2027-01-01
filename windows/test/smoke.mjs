// בדיקת התוכנה עצמה מול שרת דמה: חיבור, מסכים, תזכורת, העלאה, הקלטת פגישה וניתוק.
// BIZMIND_EXE = לבדוק את התוכנה הבנויה. BIZMIND_UI = קובץ מסכים מלא (אחרת מסך קטן לבדיקה).
import { _electron } from 'playwright-core'; import http from 'node:http'; import fs from 'node:fs'; import os from 'node:os'; import path from 'node:path'; import assert from 'node:assert/strict'; import { fileURLToPath } from 'node:url';
const W = path.join(path.dirname(fileURLToPath(import.meta.url)), '..'), OUT = path.join(W, 'test-out'), KEY = 'a'.repeat(64), calls = [];
fs.mkdirSync(OUT, { recursive: true });
const UI = process.env.BIZMIND_UI ? fs.readFileSync(process.env.BIZMIND_UI, 'utf8') : `<!DOCTYPE html><html dir="rtl"><head><style>:root{--head:#306573;--card:#fff;--acc:#306573;--line:#ddd;--ink:#222}.bnav{position:fixed;bottom:0;left:0;right:0;display:flex}</style></head><body><main id="main"><h1>משימות</h1><input id="i"></main><nav class="bnav"><button class="tab on">משימות</button></nav>
<script>var DATA=null,VIEW='tasks',log=[];google.script.run.withSuccessHandler(function(d){DATA=JSON.parse(d);}).appData();function x10Quick(){log.push('quick')}function x62Go(r){log.push('task'+r);return true}function x41Back(){log.push('back');return true}function load(){log.push('load')}</script></body></html>`;
const data = process.env.BIZMIND_DATA_JSON ? fs.readFileSync(process.env.BIZMIND_DATA_JSON, 'utf8') : JSON.stringify({ tasks: [] });
let down = false, last = {}, seq = 0, origins = [];
let reminders = [];
const srv = http.createServer((q, s) => { let b = ''; q.on('data', c => b += c).on('end', () => {
  if (down) { q.socket.destroy(); return; } if (q.headers.origin) origins.push(q.headers.origin); if (q.url === '/exec') { s.writeHead(302, { Location: '/echo' + ++seq }); last[seq] = b; s.end(); return; } b = last[q.url.slice(5)];   // כמו Apps Script: POST ואז הפניה
  const H = { 'Content-Type': 'application/json' }; 
  const r = JSON.parse(b || '{}'); calls.push(r); const send = o => { s.writeHead(200, H); s.end(JSON.stringify(o)); };
  if (r.k !== KEY) return send({ ok: false, err: 'המכשיר לא מחובר', auth: true });
  const R = { __hello: () => ({ server: '1.3', brand: {}, updateUrl: '' }), __ui: () => ({ html: UI, v: '1' }), appData: () => data, appReminders: () => reminders, appRemindDone: () => ({ ok: true }), appCallNews: () => ({ now: Date.now(), items: [] }), appUploadRecording: a => ({ ok: true, name: a[0] }), dzData: () => process.env.BIZMIND_DZ || '{}' }[r.fn];
  send({ ok: true, r: R ? R(r.args) : null }); }); });
await new Promise(ok => srv.listen(0, '127.0.0.1', ok)); const URL_ = `http://127.0.0.1:${srv.address().port}/exec`;
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'bizmind-')), env = { ...process.env, BIZMIND_DATA: dir }, exe = process.env.BIZMIND_EXE;
const flags = ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', ...(process.platform === 'linux' ? ['--no-sandbox'] : [])];
const app = await _electron.launch(exe ? { executablePath: exe, args: flags, env } : { args: [W, ...flags], env });
const until = async (f, t = 20000, m = String(f)) => { const e = Date.now() + t; for (;;) { const r = await f(); if (r) return r; if (Date.now() > e) throw new Error('לא קרה בזמן: ' + m); await new Promise(o => setTimeout(o, 100)); } };
const winOf = n => until(() => app.windows().find(w => w.url().includes(n)), 20000, 'חלון ' + n), step = t => console.log('✓', t);
let code = 0;
try {
  const w = await winOf('index.html'); await w.waitForSelector('#sConnect.on'); await w.screenshot({ path: OUT + '/1-connect.png' });
  assert.equal(await w.evaluate(() => typeof window.Capacitor + typeof window.appVoice), 'undefinedundefined'); assert.equal(await w.evaluate(() => typeof require), 'undefined'); step('מסך חיבור');
  await app.evaluate(({ clipboard }, k) => clipboard.writeText('https://script.google.com/macros/s/TEST/exec\n' + k), KEY); await until(() => w.evaluate(k => document.getElementById('iKey').value === k && /TEST\/exec$/.test(document.getElementById('iUrl').value), KEY)); step('זיהוי שתי השורות שהועתקו');
  await w.evaluate(([u, k]) => { localStorage.setItem('cs_conn', JSON.stringify({ u, k })); location.reload(); }, [URL_, KEY]);
  await until(() => w.evaluate(() => { const f = document.getElementById('ui'); return f.style.display === 'block' && f.contentWindow.DATA && !!f.contentDocument.getElementById('wCss'); }).catch(() => 0)); await w.waitForTimeout(1500);
  await w.screenshot({ path: OUT + '/2-main.png' });
  assert.equal(await w.evaluate(() => document.getElementById('ui').contentDocument.querySelectorAll('.bnav .w-only').length), 3); step('המסכים נטענו, סרגל צד');
  if (process.env.BIZMIND_UI) for (const v of ['home', 'open', 'calls', 'contacts', 'narrow', 'quick']) {
    if (v === 'narrow') await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(480, 860));
    if (v === 'quick') { await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(1240, 860)); await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].webContents.send('ev', 'act', { name: 'add' })); }
    else await w.evaluate(x => { const u = document.getElementById('ui').contentWindow; if (x !== 'narrow') { if (x === 'home') window.WIN.back(); u.x63To(x); } }, v); await w.waitForTimeout(1200); await w.screenshot({ path: OUT + '/v-' + v + '.png' }); if (v === 'quick') await w.keyboard.press('Escape');
  }
  const st = JSON.parse(fs.readFileSync(path.join(dir, 'state.json'), 'utf8')); assert.equal(st.conn.u, URL_); step('החיבור נשמר בתוכנה' + (st.conn.e ? ' (מוצפן)' : ''));
  // תזכורת: מצלצלת בחלון נפרד, "בוצע" נשלח לשרת
  const now = Date.now(); await w.evaluate(n => window.appRemind([{ r: '7', t: 'להתקשר ל<b>דוד</b>', w: n - 1000, p: '0501234567', n: 'דוד כהן' }, { r: '8', t: 'לשלוח הצעת מחיר', w: n - 500, p: '', n: '' }], []), now);
  const b = await winOf('remind.html'); await b.waitForSelector('.r'); assert.equal(await b.locator('.r').count(), 2); assert.equal(await b.locator('b').nth(1).innerText(), 'להתקשר ל<b>דוד</b>'); await b.waitForTimeout(300); await b.screenshot({ path: OUT + '/3-remind.png' });
  await b.locator('.r').nth(1).locator('[data-w=done]').click(); await until(() => calls.some(c => c.fn === 'appRemindDone' && c.args[0] === 7)); await b.locator('[data-w=later]').click(); await until(() => !app.windows().some(x => x.url().includes('remind.html')));
  assert.ok(Object.values(JSON.parse(fs.readFileSync(path.join(dir, 'state.json'), 'utf8')).remSnooze)[0] > now + 5e5); step('תזכורת: צלצול, בוצע, עוד 10 דקות');
  // גרירת קובץ, קודם בלי רשת ואז עם
  down = true; const msg = await w.evaluate(() => window.BizWin.call('dropped', { name: 'דוד כהן.mp3', modified: 1, data: new Uint8Array(500) })); assert.match(msg, /נשלחת/); await w.waitForTimeout(800);
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'state.json'), 'utf8')).queue.length, 1); down = false; await w.evaluate(() => window.BizWin.call('syncNow'));
  const up = await until(() => calls.find(c => c.fn === 'appUploadRecording')); assert.equal(up.args[0], 'דוד כהן.mp3'); assert.equal(Buffer.from(up.args[1], 'base64').length, 500); step('העלאה: מחכה בלי רשת ונשלחת כשחוזרת');
  assert.match(await w.evaluate(() => window.BizWin.call('dropped', { name: 'x.exe', data: new Uint8Array(5) })), /לא קובץ הקלטה/);
  // הקלטת פגישה
  await w.evaluate(() => window.BizWin.call('recorder')); const r = await winOf('recorder.html'); await r.waitForSelector('#go'); await r.screenshot({ path: OUT + '/4-rec.png' });
  await r.click('#go'); await r.waitForSelector('#s2:not([hidden])', { timeout: 20000 }); await r.fill('#title', 'משה כהן, הצעת מחיר'); await r.waitForTimeout(3500); await r.evaluate(() => roll(X)); await r.waitForTimeout(3500); await r.screenshot({ path: OUT + '/5-rec.png' });
  console.log('  מקורות:', await r.evaluate(() => Object.keys(X.an).map(k => ({ 1: 'מיקרופון', 2: 'קול המחשב' })[k]).join(' + ')), '| הודעה:', await r.locator('#err').innerText() || 'אין');
  await r.click('#stop'); await r.waitForSelector('#s3:not([hidden])'); const m = await until(() => calls.filter(c => c.fn === 'appUploadRecording')[2]), m1 = calls.filter(c => c.fn === 'appUploadRecording')[1];
  const mp3 = Buffer.from(m.args[1], 'base64'); assert.equal(m1.args[0], 'פגישה משה כהן, הצעת מחיר חלק 1.mp3'); assert.equal(m.args[0], 'פגישה משה כהן, הצעת מחיר חלק 2.mp3');
  const [a, z] = [m1.args[2].meet, m.args[2].meet]; assert.equal(a.mid, z.mid); assert.deepEqual([a.part, a.last, z.part, z.last, z.title], [1, false, 2, true, 'משה כהן, הצעת מחיר']); assert.ok(mp3.length > 8000, 'גודל ' + mp3.length); assert.equal(mp3[0], 0xff); fs.writeFileSync(OUT + '/meeting.mp3', mp3); await r.click('#bye').catch(() => { }); step('הקלטת פגישה: ' + mp3.length + ' בייטים של mp3');
  assert.deepEqual(origins, []); step('השרת לא רואה כתובת פנימית');
  // הגדרות, Esc, וסגירה לרקע
  await w.evaluate(() => showSettings()); await w.waitForSelector('#wKey'); await w.waitForTimeout(400); await w.screenshot({ path: OUT + '/6-settings.png' }); await w.keyboard.press('Escape'); assert.equal(await w.evaluate(() => document.getElementById('sSet').classList.contains('on')), false); step('הגדרות ו-Esc');
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows().find(x => x.webContents.getURL().includes('index')).close()); assert.equal(await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows().find(x => x.webContents.getURL().includes('index')).isVisible()), false); step('סגירת החלון משאירה את התוכנה ברקע');
  w.on('dialog', d => d.accept()); await w.evaluate(() => { disconnect(); }); await until(() => !JSON.parse(fs.readFileSync(path.join(dir, 'state.json'), 'utf8')).conn); step('ניתוק מוחק את המפתח');
  const lg = path.join(dir, 'bizmind.log'); if (fs.existsSync(lg)) console.log('יומן:\n' + fs.readFileSync(lg, 'utf8'));
} catch (e) { code = 1; console.log('::error::' + e.message.replace(/\n/g, ' ')); console.error(e); const lg = path.join(dir, 'bizmind.log'); if (fs.existsSync(lg)) console.log(fs.readFileSync(lg, 'utf8')); for (const [i, x] of app.windows().entries()) await x.screenshot({ path: OUT + '/fail-' + i + '.png' }).catch(() => { }); }
await app.evaluate(({ app }) => app.exit(0)).catch(() => { }); srv.close(); process.exit(code);
