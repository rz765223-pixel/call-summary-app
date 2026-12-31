import test from 'node:test'; import assert from 'node:assert/strict'; import fs from 'node:fs'; import os from 'node:os'; import path from 'node:path'; import { createRequire } from 'node:module';
const q = createRequire(import.meta.url), R = q('../src/lib/remind.js'), F = q('../src/lib/files.js'), L = q('../src/lib/links.js'), store = q('../src/lib/store.js');
const o = (r, t, w, p) => ({ r: String(r), t, w, p: p || '', n: '' });
test('תזכורת מצלצלת פעם אחת, שוב אחרי דחייה, ולא אחרי 12 שעות', () => {
  const now = 1e12, a = o(5, 'א', now - 1000), l = [a, o(6, 'ב', now + 5000), o(7, 'ישן', now - 13 * 36e5)];
  assert.deepEqual(R.due(l, {}, {}, now), [a]); const shown = { [R.key(a)]: a.w }; assert.equal(R.due(l, shown, {}, now).length, 0);
  const sn = { [R.key(a)]: now + 6e5 }; assert.equal(R.due(l, shown, sn, now).length, 0); assert.deepEqual(R.due(l, shown, sn, now + 6e5).map(x => x.r), ['5', '6']);
});
test('שעות שקט ושבת', () => {
  const s = { night: true, nf: '22:00', nt: '07:00', sat: true, sf: '15:00', st: '20:00', remNight: true }, d = (day, h) => new Date(2027, 0, 3 + day, h);   // 3.1.2027 = יום ראשון
  assert.ok(R.hush(s, d(1, 23))); assert.ok(R.hush(s, d(1, 6))); assert.ok(!R.hush(s, d(1, 12))); assert.ok(!R.hush(s, d(1, 23), true)); assert.ok(R.hush({ ...s, remNight: false }, d(1, 23), true));
  assert.ok(R.hush(s, d(5, 16), true)); assert.ok(R.hush(s, d(6, 12), true)); assert.ok(!R.hush(s, d(6, 21), true)); assert.ok(!R.hush(s, d(5, 12))); assert.ok(!R.hush({}, d(6, 12)));
});
test('רשימה מהשרת לא דורסת שינוי שעוד לא נשלח', () => {
  const m = R.merge([o(5, 'א', 1), o(6, 'ב', 2)], [o(5, 'א', 9, '050'), o(6, 'ב', 2, '051'), o(-3, 'חדש', 4)], ['5']);
  assert.deepEqual(m.map(x => [x.r, x.w, x.p]), [['6', 2, '051'], ['5', 9, '050'], ['-3', 4, '']]);
});
test('תיקיית הקלטות: רק קבצי קול חדשים שסיימו להיכתב', () => {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'bm')), now = Date.now() + 120000; fs.mkdirSync(path.join(d, 'zoom'));
  for (const f of ['a.mp3', 'b.txt', 'zoom/c.m4a', '.x.mp3']) fs.writeFileSync(path.join(d, f), 'x'); fs.writeFileSync(path.join(d, 'empty.mp3'), '');
  const r = F.scan(d, now - 200000, {}, now); assert.deepEqual(r.map(x => x.name).sort(), ['a.mp3', 'c.m4a']);
  assert.equal(F.scan(d, now - 200000, { [r[0].id]: 1 }, now).length, 1); assert.equal(F.scan(d, now, {}, now).length, 0); assert.equal(F.scan(d, 0, {}, Date.now()).length, 0);
});
test('קישורים: רק סוגים מותרים, ווואטסאפ לתוכנה במחשב', () => {
  for (const u of ['https://a.b', 'tel:050', 'mailto:a@b']) assert.ok(L.allowed(u)); for (const u of ['file:///c:/x', 'javascript:1', 'ms-msdt:x', 'C:\\x.exe', '']) assert.ok(!L.allowed(u));
  assert.equal(L.whatsapp('https://wa.me/972501234567?text=%D7%A9%D7%9C%D7%95%D7%9D'), 'whatsapp://send?phone=972501234567&text=%D7%A9%D7%9C%D7%95%D7%9D'); assert.equal(L.whatsapp('https://x.com/1'), null);
});
test('שמירה: נשמר, מוצפן, ומשתחזר מקובץ פגום', () => {
  const f = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'bm')), 's.json'), safe = { isEncryptionAvailable: () => true, encryptString: s => Buffer.from([...s].reverse().join('')), decryptString: b => [...b.toString()].reverse().join('') };
  const s = store(f, safe); s.setConn({ u: 'U', k: 'secret' }); s.set({ a: 1 }); assert.ok(!fs.readFileSync(f, 'utf8').includes('secret')); s.set({ b: 2 });
  fs.writeFileSync(f, '{broken'); const t = store(f, safe); assert.deepEqual(t.conn(), { u: 'U', k: 'secret' }); assert.equal(t.get('a'), 1);
});
