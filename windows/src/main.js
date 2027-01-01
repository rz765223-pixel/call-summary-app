// BizMind ל-Windows: חלון, מגש המערכת, תזכורות, התראות, העלאת הקלטות, הקלטת פגישות ועדכון אוטומטי.
// המסכים עצמם מגיעים מהשרת (כמו באנדרואיד), ולכן שדרוג של המסכים לא דורש התקנה מחדש.
const { app, BrowserWindow, Tray, Menu, Notification, ipcMain, protocol, net, session, shell, dialog, globalShortcut, powerMonitor, screen, safeStorage, desktopCapturer, clipboard, nativeImage } = require('electron');
const path = require('node:path'), fs = require('node:fs'), { pathToFileURL } = require('node:url');
const R = require('./lib/remind'), F = require('./lib/files'), L = require('./lib/links'), makeStore = require('./lib/store');

const APPDIR = path.join(__dirname, '..', 'app'), ORIGIN = 'app://bizmind/', NAME = 'BizMind';
const icon = path.join(APPDIR, 'icon.png');
if (process.env.BIZMIND_DATA) app.setPath('userData', process.env.BIZMIND_DATA);   // לבדיקות אוטומטיות
app.setAppUserModelId('com.aibiz.callsummary.windows');
protocol.registerSchemesAsPrivileged([{ scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } }]);

let S, win = null, bell = null, rec = null, tray = null, quitting = false;
const log = (...a) => { try { fs.appendFileSync(path.join(app.getPath('userData'), 'bizmind.log'), new Date().toISOString() + ' ' + a.map(x => x && x.stack || String(x)).join(' ') + '\n'); } catch { } };
process.on('uncaughtException', e => log('uncaught', e));
process.on('unhandledRejection', e => log('unhandled', e));

if (!app.requestSingleInstanceLock()) app.quit();
else {
  app.on('second-instance', () => show());
  app.whenReady().then(start).catch(e => { log('start', e); dialog.showErrorBox(NAME, 'התוכנה לא הצליחה להיפתח.\n' + e.message); app.exit(1); });
}

/* ================= הפעלה ================= */
function start() {
  const logf = path.join(app.getPath('userData'), 'bizmind.log');
  try { if (fs.statSync(logf).size > 1e6) fs.renameSync(logf, logf + '.old'); } catch { }
  S = makeStore(path.join(app.getPath('userData'), 'state.json'), safeStorage);
  protocol.handle('app', q => {
    const f = path.normalize(decodeURIComponent(new URL(q.url).pathname)).replace(/^[\\/]+/, '') || 'index.html', p = path.join(APPDIR, f);
    if (!p.startsWith(APPDIR + path.sep)) return new Response('', { status: 404 });
    return net.fetch(pathToFileURL(p).toString());
  });
  const ses = session.defaultSession;
  const mine = u => String(u || '').startsWith(ORIGIN) || String(u || '') === 'app://bizmind';
  // רק המסכים שלנו, ורק מה שצריך: מיקרופון, הקלטת פגישה והעתקה
  const PERM = ['media', 'display-capture', 'clipboard-sanitized-write', 'clipboard-read', 'fullscreen', 'speaker-selection'];
  ses.setPermissionRequestHandler((wc, perm, cb, d) => cb(PERM.includes(perm) && mine(wc.getURL()) && !(d.mediaTypes || []).includes('video')));
  ses.setPermissionCheckHandler((wc, perm, origin) => PERM.includes(perm) && (mine(origin) || !!wc && mine(wc.getURL())));
  // הקריאות לשרת יוצאות מכתובת פנימית (app://) שגוגל לא מכיר. מסירים אותה מהבקשה, ומתירים למסכים לקרוא את התשובה
  const G = { urls: ['https://script.google.com/*', 'https://script.googleusercontent.com/*'].concat(process.env.BIZMIND_DATA ? ['http://127.0.0.1/*'] : []) };
  ses.webRequest.onBeforeSendHeaders(G, (d, cb) => { const h = d.requestHeaders; for (const k of Object.keys(h)) if (/^(origin|referer)$/i.test(k)) delete h[k]; cb({ requestHeaders: h }); });
  ses.webRequest.onHeadersReceived(G, (d, cb) => { const h = d.responseHeaders || {}; for (const k of Object.keys(h)) if (/^access-control-allow-origin$/i.test(k)) delete h[k]; h['Access-Control-Allow-Origin'] = ['*']; cb({ responseHeaders: h }); });
  // הקול של המחשב (המשתתפים בפגישה) – רק לחלון ההקלטה
  ses.setDisplayMediaRequestHandler((q, cb) => {
    if (!rec || !q.frame || !q.frame.url.startsWith(ORIGIN + 'recorder.html')) { cb({}); return; }
    desktopCapturer.getSources({ types: ['screen'], thumbnailSize: { width: 1, height: 1 } })
      .then(s => (s[0] ? cb({ video: s[0], audio: process.platform === 'win32' ? 'loopback' : undefined }) : cb({})), e => { log('capture', e); cb({}); });
  });
  Menu.setApplicationMenu(null);
  if (S.get('first', true)) { S.set({ first: false, background: true, notify: true, hotkey: 'Control+Shift+Space' }); autostart(true); }
  makeTray(); makeWin(!process.argv.includes('--hidden')); hotkey();
  setInterval(tick, 10000); setInterval(() => scanFolder().catch(e => log('scan', e)), 60000);
  setInterval(cloud, 10 * 60000); setTimeout(cloud, 8000);
  powerMonitor.on('resume', () => { tick(); setTimeout(cloud, 15000); });
  setTimeout(() => pump(), 5000);
  updater();
  app.on('before-quit', ev => {
    if (rec && !quitting) { ev.preventDefault(); show(); dialog.showMessageBox(rec, { type: 'warning', message: 'יש הקלטה פעילה', detail: 'קודם מסיימים את ההקלטה, ואחר כך אפשר לצאת.', buttons: ['הבנתי'] }); return; }
    quitting = true;
  });
  app.on('window-all-closed', () => { if (!S.get('background', true)) app.quit(); });
  app.on('will-quit', () => globalShortcut.unregisterAll());
}

/* ================= החלון ================= */
const prefs = pre => ({ preload: path.join(__dirname, pre || 'preload.js'), contextIsolation: true, sandbox: true, nodeIntegration: false, spellcheck: true, autoplayPolicy: 'no-user-gesture-required' });
function guard(w) {
  w.webContents.setWindowOpenHandler(({ url }) => { open(url); return { action: 'deny' }; });
  w.webContents.on('will-navigate', (ev, url) => { if (!url.startsWith(ORIGIN)) { ev.preventDefault(); open(url); } });
}
function makeWin(visible) {
  const b = S.get('bounds', { width: 1240, height: 860 }), on = b.x === undefined || screen.getAllDisplays().some(d => { const a = d.workArea; return b.x < a.x + a.width - 80 && b.x + b.width > a.x + 80 && b.y >= a.y - 20 && b.y < a.y + a.height - 80; });
  win = new BrowserWindow({ ...(on ? b : { width: b.width, height: b.height }), minWidth: 380, minHeight: 520, show: false, title: NAME, icon, backgroundColor: '#f6f6f4', webPreferences: prefs() });
  if (S.get('max', false)) win.once('show', () => win.maximize());
  guard(win);
  win.webContents.on('before-input-event', keys);
  win.webContents.on('context-menu', ctx);
  win.webContents.on('did-finish-load', () => win.webContents.setZoomLevel(S.get('zoom', 0)));
  win.webContents.on('render-process-gone', (ev, d) => { log('renderer', d.reason); if (d.reason !== 'clean-exit') win.reload(); });
  win.on('page-title-updated', ev => ev.preventDefault());
  let t; const keep = () => { clearTimeout(t); t = setTimeout(() => { if (win && !win.isDestroyed() && !win.isMinimized()) S.set({ max: win.isMaximized(), bounds: win.getNormalBounds() }); }, 500); };
  win.on('resize', keep); win.on('move', keep);
  win.on('close', ev => {
    if (quitting || !S.get('background', true)) return;
    ev.preventDefault(); win.hide();
    if (!S.get('toldTray', false)) { S.set({ toldTray: true }); toast(NAME + ' ממשיך לעבוד ברקע', 'כך התזכורות מצלצלות גם כשהחלון סגור. כדי לפתוח שוב: לחיצה על הסמל ליד השעון.', () => show()); }
  });
  win.on('closed', () => { win = null; if (!S.get('background', true) && !rec) app.quit(); });
  win.on('hide', () => send('pause')); win.on('minimize', () => send('pause'));
  win.on('show', () => send('resume')); win.on('restore', () => send('resume'));
  if (visible) win.once('ready-to-show', () => win.show());
  win.loadURL(ORIGIN + 'index.html');
}
function show() { if (!win) { makeWin(true); return; } if (win.isMinimized()) win.restore(); win.show(); win.focus(); }
function send(ev, d) { for (const w of [win, rec]) if (w && !w.isDestroyed()) w.webContents.send('ev', ev, d); }
/** פעולה במסך: אם החלון עוד נטען, היא מחכה עד שהוא מוכן */
let ready = false, waiting = [];
function act(name, d) { show(); if (ready) win.webContents.send('ev', 'act', { name, d }); else waiting.push({ name, d }); }

function zoom(z) { z = Math.max(-3, Math.min(4, z)); S.set({ zoom: z }); if (win) win.webContents.setZoomLevel(z); }
// לפי מיקום המקש ולא לפי האות, כדי שיעבוד גם כשהמקלדת בעברית
function keys(ev, i) {
  if (i.type !== 'keyDown') return;
  const c = i.control && !i.alt, hit = f => { ev.preventDefault(); f(); };
  if (i.code === 'F5' || c && !i.shift && i.code === 'KeyR') hit(() => send('act', { name: 'reload' }));
  else if (i.code === 'F11') hit(() => win.setFullScreen(!win.isFullScreen()));
  else if (c && !i.shift && i.code === 'KeyF') hit(() => send('act', { name: 'search' }));
  else if (c && !i.shift && i.code === 'KeyN') hit(() => send('act', { name: 'add' }));
  else if (c && !i.shift && i.code === 'KeyP') hit(() => win.webContents.print({}, () => { }));
  else if (c && !i.shift && i.code === 'Comma') hit(() => send('act', { name: 'settings' }));
  else if (c && /^(Equal|NumpadAdd)$/.test(i.code)) hit(() => zoom(S.get('zoom', 0) + .5));
  else if (c && /^(Minus|NumpadSubtract)$/.test(i.code)) hit(() => zoom(S.get('zoom', 0) - .5));
  else if (c && /^(Digit0|Numpad0)$/.test(i.code)) hit(() => zoom(0));
  else if (i.alt && !i.control && i.code === 'ArrowRight') hit(() => send('back'));
  else if (c && i.shift && i.code === 'KeyI') hit(() => win.webContents.toggleDevTools());
}
function ctx(ev, p) {
  const m = [];
  (p.dictionarySuggestions || []).slice(0, 4).forEach(s => m.push({ label: s, click: () => win.webContents.replaceMisspelling(s) }));
  if (m.length) m.push({ type: 'separator' });
  if (p.isEditable) m.push({ label: 'גזירה', role: 'cut', enabled: p.editFlags.canCut });
  if (p.isEditable || p.selectionText) m.push({ label: 'העתקה', role: 'copy', enabled: p.editFlags.canCopy });
  if (p.isEditable) m.push({ label: 'הדבקה', role: 'paste' }, { label: 'בחירת הכול', role: 'selectAll' });
  if (/^https?:|^mailto:|^tel:/i.test(p.linkURL)) m.push({ label: 'העתקת הקישור', click: () => clipboard.writeText(p.linkURL.replace(/^(mailto|tel):/i, '')) });
  if (m.length) Menu.buildFromTemplate(m).popup({ window: win });
}
async function open(u) {
  if (!L.allowed(u)) { log('blocked link', String(u).slice(0, 60)); return { ok: false }; }
  const wa = L.whatsapp(u);
  if (wa && app.getApplicationNameForProtocol('whatsapp://')) u = wa;
  if (/^tel:/i.test(u)) {
    // אין תוכנה שמחייגת במחשב? המספר מועתק, כדי שאפשר יהיה לחייג מהטלפון
    const n = decodeURIComponent(u.slice(4)); clipboard.writeText(n);
    if (!app.getApplicationNameForProtocol('tel://')) { send('toast', 'המספר ' + n + ' הועתק. כדי לחייג מהמחשב צריך לחבר את הטלפון בתוכנה "קישור לטלפון" של Windows.'); return { ok: true }; }
    send('toast', 'נפתחת תוכנת החיוג. המספר ' + n + ' גם הועתק.');
  }
  try { await shell.openExternal(u); return { ok: true }; } catch (e) { log('open', e); send('toast', 'לא נמצאה במחשב תוכנה שפותחת את הקישור.'); return { ok: false }; }
}

/* ================= מגש המערכת, קיצור מקלדת, הפעלה עם Windows ================= */
function makeTray() {
  tray = new Tray(nativeImage.createFromPath(icon).resize({ width: 32, height: 32, quality: 'best' }));
  tray.setToolTip(NAME); tray.on('click', () => show()); trayMenu();
}
function trayMenu() {
  if (!tray) return;
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: 'פתיחת ' + NAME, click: () => show() },
    { label: 'משימה חדשה במשפט אחד', click: () => act('quick') },
    { type: 'separator' },
    { label: rec ? 'הקלטה פעילה – הצגת החלון' : 'הקלטת פגישה', click: () => recorder() },
    { label: 'העלאת קובץ הקלטה…', click: () => { show(); pickUpload().then(r => r && send('toast', r)); } },
    { type: 'separator' },
    { label: 'הגדרות', click: () => act('settings') },
    { label: 'יציאה', click: () => app.quit() }
  ]));
}
function hotkey() {
  globalShortcut.unregisterAll(); const k = S.get('hotkey', '');
  if (!k) return true;
  try { return globalShortcut.register(k, () => act('quick')); } catch { return false; }
}
const loginArgs = { args: ['--hidden'] };
function autostart(on) { if (process.platform === 'win32' && app.isPackaged) app.setLoginItemSettings({ openAtLogin: on, ...loginArgs }); else S.set({ autostartDev: on }); }
function autostartOn() { return process.platform === 'win32' && app.isPackaged ? app.getLoginItemSettings(loginArgs).openAtLogin : S.get('autostartDev', false); }

/* ================= מול השרת ================= */
async function post(fn, args, ms) {
  const c = S.conn(); if (!c) throw new Error('המחשב עוד לא מחובר');
  const r = await net.fetch(c.u, { method: 'POST', headers: { 'Content-Type': 'text/plain;charset=utf-8' }, body: JSON.stringify({ k: c.k, fn, args: args || [] }), signal: AbortSignal.timeout(ms || 90000) });
  let j; try { j = await r.json(); } catch { throw new Error('השרת לא ענה כמו שצריך (' + r.status + ')'); }
  if (!j.ok) { const e = new Error(j.err || 'שגיאה'); e.server = true; e.auth = !!j.auth; throw e; }
  return j.r;
}
/** בלי צליל: שעות שקט, שבת, ובזמן הקלטת פגישה */
const quiet = reminder => !!recFile || R.hush(S.get('sound', {}), new Date(), reminder);
function toast(title, body, fn) {
  if (!Notification.isSupported()) return;
  const n = new Notification({ title, body: body || '', icon, silent: quiet(false) }); if (fn) n.on('click', fn);
  live.add(n); const off = () => live.delete(n); n.on('close', off); n.on('failed', (e, er) => { log('notification', er); off(); }); n.show();
}
const live = new Set();   // בלי זה Windows "שוכח" את ההתראה, ולחיצה עליה לא עושה כלום
let clouding = false;
/** פעם ב-10 דקות: "בוצע" שמחכה לשליחה, תזכורות שנקבעו במכשיר אחר, ושיחות שסוכמו */
async function cloud() {
  if (clouding || !S.conn()) return; clouding = true;
  try { await flush(); await pullReminders(); await news(); } catch (e) { if (e.server) log('cloud', e.message); }
  finally { clouding = false; }
}
async function news() {
  if (!S.get('notify', true)) return;
  const since = S.get('newsSince', 0), r = await post('appCallNews', [since]); if (!r) return;
  let max = since || r.now || Date.now();
  if (since) for (const x of r.items || []) {
    max = Math.max(max, x.t || 0);
    const n = x.tasks || 0;
    toast(x.title || 'שיחה' + (x.who ? ' עם ' + x.who : '') + (n ? ' · ' + (n === 1 ? 'משימה אחת חדשה' : n + ' משימות חדשות') : ''), x.summary || '', () => act(n ? 'wait' : 'calls'));
  }
  S.set({ newsSince: max });
}

/* ================= תזכורות ================= */
let bellH = 150;
const rem = () => ({ list: S.get('remList', []), shown: S.get('remShown', {}), snooze: S.get('remSnooze', {}), done: S.get('remDone', {}) });
function setReminders(list, hold) {
  const o = { remList: R.without(list, S.get('remDone', {})) }; if (hold) o.remHold = hold; S.set(o);
  // תזכורת פתוחה של משימה שנסגרה במכשיר אחר יורדת מהמסך
  const have = new Set(o.remList.map(R.key)), was = S.get('remOn', []), on = was.filter(x => have.has(R.key(x)));
  if (on.length !== was.length) { S.set({ remOn: on }); drawBell(false); }
  tick();
}
async function pullReminders() { const s = await post('appReminders', []); if (Array.isArray(s)) setReminders(R.merge(s, S.get('remList', []), S.get('remHold', []))); }
function tick() {
  if (!S) return;
  const r = rem(), now = Date.now(), d = R.due(r.list, r.shown, r.snooze, now);
  if (!d.length) return;
  const on = S.get('remOn', []).filter(x => !d.some(y => R.key(y) === R.key(x)));
  d.forEach(o => { r.shown[R.key(o)] = R.at(o, r.snooze); on.unshift(o); });
  R.prune(r.shown, now); R.prune(r.snooze, now);
  S.set({ remShown: r.shown, remSnooze: r.snooze, remOn: on.slice(0, 30) }); drawBell(true);
}
/** חלון תזכורת קטן מעל כל החלונות, בפינה. נשאר עד שמגיבים */
function drawBell(ring) {
  const mute = quiet(true);
  const on = S.get('remOn', []);
  if (!on.length) { if (bell) bell.close(); return; }
  const a = screen.getPrimaryDisplay().workArea, w = 440, h = Math.min(a.height - 40, bellH);
  const pos = { x: a.x + a.width - w - 16, y: a.y + a.height - h - 16, width: w, height: h };
  if (bell) { bell.setBounds(pos); bell.webContents.send('ev', 'bell', { on, ring, mute }); if (ring) bell.showInactive(); return; }
  bell = new BrowserWindow({ ...pos, show: false, frame: false, maximizable: false, minimizable: false, alwaysOnTop: true, skipTaskbar: true, title: 'תזכורת', icon, backgroundColor: '#ffffff', webPreferences: prefs() });
  bell.setAlwaysOnTop(true, 'screen-saver'); guard(bell);
  bell.webContents.on('did-finish-load', () => { bell.webContents.send('ev', 'bell', { on: S.get('remOn', []), ring, mute }); bell.showInactive(); });
  bell.on('closed', () => { bell = null; });
  bell.loadURL(ORIGIN + 'remind.html');
}
async function bellAct(what, k) {
  const o = S.get('remOn', []).find(x => R.key(x) === k); if (!o) return;
  if (what === 'call') { open('tel:' + String(o.p).replace(/[^\d+*]/g, '')); return; }
  const now = Date.now(), up = { remOn: S.get('remOn', []).filter(x => R.key(x) !== k) };
  if (what === 'later') up.remSnooze = { ...S.get('remSnooze', {}), [k]: now + R.SNOOZE };
  if (what === 'done') {
    const d = { ...S.get('remDone', {}), [k]: now }; R.prune(d, now);
    up.remDone = d; up.remActs = S.get('remActs', []).concat({ r: o.r, t: o.t }); up.remList = R.without(S.get('remList', []), d);
  }
  S.set(up); drawBell(false);
  if (what === 'open') act('task', o.r);
  if (what === 'done') flush().catch(() => { });
}
let flushing = null;
/** "בוצע" שנלחץ בתזכורת. נשמר במחשב עד שהשרת אישר, גם בלי אינטרנט */
function flush() {
  return flushing || (flushing = (async () => {
    let any = false;
    for (let a; (a = S.get('remActs', [])[0]);) {
      try { await post('appRemindDone', [Number(a.r), a.t]); } catch (e) { if (!e.server || e.auth) throw e; log('done', e.message); }
      S.set({ remActs: S.get('remActs', []).slice(1) }); any = true;
    }
    if (any) send('act', { name: 'load' });
  })().finally(() => { flushing = null; }));
}

/* ================= העלאת הקלטות ================= */
let pumping = false;
const queue = () => S.get('queue', []);
const say = m => { S.set({ lastRun: Date.now(), lastMsg: m }); send('status', status()); };
function enqueue(x) { S.set({ queue: queue().filter(q => q.path !== x.path).concat(x) }); pump(); }
/** תור: קובץ יוצא ממנו רק אחרי שהשרת קיבל אותו. בלי אינטרנט הוא מחכה */
async function pump() {
  if (pumping || !S.conn() || !queue().length) return; pumping = true;
  try {
    for (let q; (q = queue()[0]);) {
      let buf; try { buf = await fs.promises.readFile(q.path); } catch { S.set({ queue: queue().slice(1) }); say('הקובץ "' + q.name + '" כבר לא נמצא במחשב'); continue; }
      say('מעלה את "' + q.name + '"…');
      try { await post('appUploadRecording', [q.name, buf.toString('base64'), q.meta], 6 * 60000); }
      catch (e) {
        if (!e.server || e.auth) { say(e.auth ? 'המחשב לא מחובר. צריך מפתח חדש' : 'אין חיבור. "' + q.name + '" שמור ויישלח לבד'); return; }
        const tries = (q.tries || 0) + 1, rest = queue().slice(1);
        // שגיאה של השרת: עוד שני ניסיונות בסוף התור, ואז מוותרים ואומרים. הקלטת פגישה נשארת במחשב
        S.set({ queue: tries < 3 ? rest.concat({ ...q, tries }) : rest, failed: tries < 3 ? S.get('failed', []) : S.get('failed', []).concat({ ...q, tries: 0, err: e.message }).slice(-20) });
        log('upload', q.name, e.message); say('"' + q.name + '" לא עלה: ' + e.message);
        if (tries >= 3) toast('הקלטה לא עלתה', q.name + '\n' + e.message, () => act('settings'));
        else if (!rest.length) return;
        continue;
      }
      S.set({ queue: queue().slice(1), count: S.get('count', 0) + 1 }); say('"' + q.name + '" עלה. הסיכום יגיע בדקות הקרובות');
      if (q.own) fs.promises.unlink(q.path).catch(() => { });
      send('uploaded', { name: q.name });
    }
  } finally { pumping = false; }
}
let scanning = false;
async function scanFolder(manual) {
  if (scanning) return; scanning = true;
  try {
    const dir = S.get('folder', ''); let n = 0;
    if (S.get('enabled', false) && dir) {
      if (!fs.existsSync(dir)) { if (manual) say('התיקייה לא נמצאת. צריך לבחור אותה שוב'); return; }
      const seen = S.get('seen', {}), files = F.scan(dir, S.get('since', 0), seen, Date.now());
      for (const f of files) {
        seen[f.id] = Date.now(); n++;
        if (f.size > F.MAX) { say('"' + f.name + '" גדול מ-25MB ולכן לא הועלה'); continue; }
        S.set({ queue: queue().concat({ path: f.path, name: f.name, meta: { modified: Math.round(f.modified) } }) });
      }
      if (n) S.set({ seen });
    }
    if (manual && !n && !queue().length) say('אין הקלטות חדשות');
  } finally { scanning = false; }
  pump(); if (manual) cloud();
}
async function pickUpload() {
  const r = await dialog.showOpenDialog(win, { title: 'בחירת הקלטה', buttonLabel: 'העלאה', properties: ['openFile', 'multiSelections'], filters: [{ name: 'הקלטות', extensions: ['mp3', 'm4a', 'aac', 'wav', 'ogg', 'opus', 'flac', 'amr', '3gp'] }] });
  return r.canceled || !r.filePaths.length ? '' : uploadFiles(r.filePaths);
}
function uploadFiles(list) {
  let ok = 0, msg = '';
  for (const p of list) {
    let s; try { s = fs.statSync(p); } catch { continue; }
    const name = path.basename(p);
    if (!F.AUDIO.test(name)) { msg = '"' + name + '" הוא לא קובץ הקלטה מתאים. אפשר: mp3, m4a, wav, ogg, aac, flac, opus, amr.'; continue; }
    if (s.size > F.MAX) { msg = '"' + name + '" גדול מ-25MB. צריך לקצר אותו או לשמור כ-mp3.'; continue; }
    enqueue({ path: p, name, meta: { modified: Math.round(s.mtimeMs), manual: true } }); ok++;
  }
  return msg || (ok === 1 ? 'ההקלטה נשלחת. הסיכום יגיע בדקות הקרובות.' : ok + ' הקלטות נשלחות. הסיכומים יגיעו בדקות הקרובות.');
}

/* ================= הקלטת פגישה ================= */
const recDir = () => { const d = path.join(app.getPath('userData'), 'recordings'); fs.mkdirSync(d, { recursive: true }); return d; };
let recFile = null;
function recorder() {
  if (rec) { rec.show(); rec.focus(); return; }
  rec = new BrowserWindow({ width: 440, height: 470, show: false, resizable: false, maximizable: false, alwaysOnTop: true, title: 'הקלטת פגישה', icon, backgroundColor: '#ffffff', webPreferences: { ...prefs(), backgroundThrottling: false } });
  guard(rec); rec.setMenuBarVisibility(false);
  rec.once('ready-to-show', () => rec.show());
  rec.on('close', ev => {
    if (!recFile || quitting) return;
    ev.preventDefault();
    dialog.showMessageBox(rec, { type: 'question', message: 'ההקלטה עוד פעילה', detail: 'כדי לשמור אותה לוחצים "סיום ושמירה" בחלון.', buttons: ['חזרה להקלטה', 'מחיקת ההקלטה'], defaultId: 0, cancelId: 0 })
      .then(r => { if (r.response === 1) { const f = recFile; recFile = null; fs.promises.unlink(f).catch(() => { }); rec.close(); } });
  });
  rec.on('closed', () => { rec = null; recFile = null; trayMenu(); if (!win && !S.get('background', true)) app.quit(); });
  rec.loadURL(ORIGIN + 'recorder.html'); trayMenu();
}
/** הקלטות שנשארו אחרי כיבוי פתאומי: כל מה שהוקלט עד אותו רגע שמור */
function orphans() {
  const q = new Set(queue().concat(S.get('failed', [])).map(x => x.path));
  return fs.readdirSync(recDir()).filter(f => /^\d+-\w+\.mp3$/.test(f)).map(f => path.join(recDir(), f)).filter(p => p !== recFile && !q.has(p) && fs.statSync(p).size > 8000)
    .map(p => ({ path: p, date: Number(path.basename(p, '.mp3').split('-')[0]) || fs.statSync(p).mtimeMs, mb: Math.round(fs.statSync(p).size / 104857.6) / 10 }));
}
// לכל קובץ: לאיזו פגישה הוא שייך ואיזה חלק הוא. השרת מאחד לפי זה פגישה ארוכה לסיכום אחד. נשמר גם אם המחשב נכבה באמצע
let meet = null;
function meetOf(p, last, title) { const all = { ...S.get('meets', {}) }, m = all[p]; delete all[p]; S.set({ meets: all }); return m ? { mid: m.mid, part: m.part, last, title } : undefined; }
function recUpload(p, title, date, last, plain) {
  // שם נקי: בלי תאריך או מספר ארוך, כדי שהשרת יזהה שזו פגישה ולא שיחת טלפון
  const t = String(title || '').replace(/[\\/:*?"<>|]+/g, ' ').replace(/\d{4}-\d{2}-\d{2}/g, '').replace(/\d[\d\- ]{6,}\d/g, '').replace(/\s+/g, ' ').trim().slice(0, 50) || 'במחשב';
  enqueue({ path: p, name: 'פגישה ' + t + '.mp3', own: true, meta: { date, modified: date, manual: true, meet: meetOf(p, last, String(plain || t)) } });
}

/* ================= מצב והגדרות ================= */
function status() {
  return { win: true, enabled: S.get('enabled', false), hasFolder: !!S.get('folder', ''), folder: S.get('folder', ''), lastRun: S.get('lastRun', 0), lastMsg: S.get('lastMsg', ''), count: S.get('count', 0), queue: queue().length,
    failed: S.get('failed', []), notify: S.get('notify', true), notifyPerm: true, autostart: autostartOn(), background: S.get('background', true), hotkey: S.get('hotkey', ''), orphans: orphans(), version: app.getVersion(), update: upd };
}

/* ================= עדכון אוטומטי ================= */
let upd = { state: '' }, au = null;
function updater() {
  if (!app.isPackaged) return;
  au = require('electron-updater').autoUpdater; au.autoDownload = true; au.autoInstallOnAppQuit = true; au.logger = { info() { }, debug() { }, warn: m => log('upd', m), error: m => log('upd', m) };
  const set = o => { upd = o; send('update', upd); };
  au.on('update-available', i => set({ state: 'down', v: i.version, pc: 0 }));
  au.on('download-progress', p => set({ ...upd, state: 'down', pc: Math.round(p.percent) }));
  au.on('update-downloaded', i => set({ state: 'ready', v: i.version }));
  au.on('update-not-available', () => set({ state: 'none' }));
  au.on('error', e => { log('upd', e); set({ state: 'err' }); });
  const go = () => { if (upd.state !== 'ready' && upd.state !== 'down') au.checkForUpdates().catch(() => { }); };
  setTimeout(go, 20000); setInterval(go, 6 * 36e5);
}

/* ================= הבקשות מהמסכים ================= */
const API = {
  ready() { ready = true; const w = waiting; waiting = []; w.forEach(x => win.webContents.send('ev', 'act', x)); return { conn: !!S.conn() }; },
  status,
  setConn(c) {
    const was = S.conn();
    if (!c) { S.setConn(null); S.set({ remList: [], remHold: [], remOn: [], remActs: [], queue: [], failed: [], newsSince: 0 }); drawBell(false); return status(); }
    if (!/^https:\/\/script\.google\.com\//.test(c.u) && !process.env.BIZMIND_DATA) throw new Error('כתובת לא מתאימה');
    if (!was || was.u !== c.u || was.k !== c.k) { S.setConn({ u: String(c.u), k: String(c.k) }); if (was && was.u !== c.u) S.set({ remList: [], remHold: [], remOn: [], remActs: [], newsSince: 0 }); setTimeout(cloud, 1500); pump(); }
    return status();
  },
  open: u => open(u),
  async pickFolder() {
    const r = await dialog.showOpenDialog(win, { title: 'תיקיית ההקלטות', buttonLabel: 'בחירת התיקייה', properties: ['openDirectory'] });
    if (!r.canceled && r.filePaths[0]) S.set({ folder: r.filePaths[0], since: Date.now(), seen: {}, enabled: true, lastMsg: 'מעכשיו, כל הקלטה חדשה בתיקייה תעלה לבד' });
    return status();
  },
  enable(o) { S.set({ enabled: !!o.on }); if (o.on) S.set({ since: Date.now() }); return status(); },
  async syncNow() { await scanFolder(true); return status(); },
  pickUpload,
  // קובץ שנגרר לחלון מגיע בתוכן שלו, ונשמר כאן עד שהוא עולה
  async dropped(o) {
    if (!F.AUDIO.test(o.name)) return uploadFilesMsg(o.name);
    if (o.data.byteLength > F.MAX) return '"' + o.name + '" גדול מ-25MB. צריך לקצר אותו או לשמור כ-mp3.';
    const p = path.join(recDir(), 'drop-' + Date.now() + '-' + Math.random().toString(36).slice(2, 7) + path.extname(o.name).toLowerCase());
    await fs.promises.writeFile(p, Buffer.from(o.data));
    enqueue({ path: p, name: path.basename(o.name), own: true, meta: { modified: Math.round(o.modified || Date.now()), manual: true } });
    return 'ההקלטה "' + o.name + '" נשלחת. הסיכום יגיע בדקות הקרובות.';
  },
  set(o) {
    if ('notify' in o) S.set({ notify: !!o.notify, newsSince: 0 });
    if ('background' in o) S.set({ background: !!o.background });
    if ('autostart' in o) autostart(!!o.autostart);
    if ('hotkey' in o) { const was = S.get('hotkey', ''); S.set({ hotkey: String(o.hotkey) }); if (!hotkey()) { S.set({ hotkey: was }); hotkey(); throw new Error('הקיצור הזה תפוס על ידי תוכנה אחרת'); } }
    return status();
  },
  clearFailed() { S.set({ failed: [] }); return status(); },
  retryFailed() { const f = S.get('failed', []); S.set({ failed: [] }); f.forEach(x => enqueue(x)); return status(); },
  sound(o) { S.set({ sound: o || {} }); },
  remSet(o) { setReminders(o.list || [], o.hold || []); return { notif: true, exact: true }; },
  bell(o) { return bellAct(o.what, o.k); },
  bellSize(h) { h = Math.max(110, Math.min(560, Math.ceil(Number(h) || 0))); if (h !== bellH) { bellH = h; if (bell) drawBell(false); } },
  recorder() { recorder(); },
  recStart(o) { recFile = path.join(recDir(), Date.now() + '-' + Math.random().toString(36).slice(2, 6) + '.mp3'); fs.writeFileSync(recFile, ''); meet = o && o.next && meet ? { mid: meet.mid, part: meet.part + 1 } : { mid: 'pc' + Date.now().toString(36) + Math.random().toString(36).slice(2, 8), part: 1 }; S.set({ meets: { ...S.get('meets', {}), [recFile]: meet } }); return recFile; },
  recChunk(u8) { if (!recFile) return false; fs.appendFileSync(recFile, Buffer.from(u8)); return true; },
  recSave(o) { const p = recFile; if (!p) return; recFile = null; recUpload(p, o.title, o.date, !o.next, o.plain); if (o.next) return API.recStart({ next: true }); },
  recDrop() { const p = recFile; recFile = null; if (p) meetOf(p); if (p) fs.promises.unlink(p).catch(() => { }); },
  recClose() { if (rec) rec.close(); },
  orphan(o) { const x = orphans().find(y => y.path === o.path); if (!x) return status(); if (o.del) { fs.unlinkSync(x.path); meetOf(x.path); } else recUpload(x.path, o.title || 'שלא הסתיימה', x.date, true); return status(); },
  async clip() { const t = String(await clipboard.readText()); return /https:\/\/script\.google\.com\/\S+\/exec/.test(t) && /\b[0-9a-f]{64}\b/i.test(t) ? t : ''; },
  clipClear() { clipboard.clear(); },
  update() { if (!au) return { state: 'none' }; if (upd.state === 'ready' || upd.state === 'down') return upd; return au.checkForUpdates().then(() => upd, () => ({ state: 'err' })); },
  install() { if (rec) throw new Error('קודם מסיימים את ההקלטה'); if (au && upd.state === 'ready') { quitting = true; au.quitAndInstall(true, true); } },
  speech() { return shell.openExternal('ms-settings:speech'); },
  mic() { return shell.openExternal('ms-settings:privacy-microphone'); }
};
const uploadFilesMsg = n => '"' + n + '" הוא לא קובץ הקלטה מתאים. אפשר: mp3, m4a, wav, ogg, aac, flac, opus, amr.';
ipcMain.handle('api', async (ev, name, arg) => {
  if (!ev.senderFrame || !ev.senderFrame.url.startsWith(ORIGIN) || !Object.hasOwn(API, name)) throw new Error('לא מורשה');
  try { return { ok: true, r: await API[name](arg) }; } catch (e) { return { ok: false, err: e.message }; }
});
