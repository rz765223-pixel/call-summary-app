// לוגיקת התזכורות – זהה ל-native/Remind.java באנדרואיד. בלי Electron, כדי שאפשר לבדוק לבד.
const LATE = 12 * 36e5, SNOOZE = 10 * 6e4, KEEP = 3 * 864e5;
const key = o => o.w + '|' + o.t;
const at = (o, snooze) => snooze[key(o)] || o.w;
/** מה שהגיע זמנו ועוד לא הוצג */
const due = (list, shown, snooze, now) => list.filter(o => { const a = at(o, snooze); return a <= now && now - a < LATE && shown[key(o)] !== a; });
/** רשימה מהשרת: לא דורסת משימות שיש להן שינוי במחשב שעוד לא נשלח (hold, או מזהה זמני שלילי) */
function merge(server, local, hold) {
  const h = new Set(hold.map(String)), mine = {};
  local.forEach(l => { mine[l.r] = l; });
  return server.filter(o => !h.has(String(o.r))).map(o => (!o.p && mine[o.r] ? { ...o, p: mine[o.r].p, n: mine[o.r].n } : o))
    .concat(local.filter(l => String(l.r).startsWith('-') || h.has(String(l.r))));
}
/** מה שסומן "בוצע" לא חוזר, גם אם הרשימה שהגיעה עוד לא יודעת על זה */
const without = (list, done) => list.filter(o => !done[key(o)]);
function prune(m, now) { for (const k of Object.keys(m)) if (now - m[k] > KEEP) delete m[k]; }
/** שעות שקט מ"צלצול והקראה" (כמו native/Quiet.java). בלילה תזכורות מצלצלות אם נבחר כך, ובשבת אף פעם לא */
function hush(o, d, reminder) {
  const m = d.getHours() * 60 + d.getMinutes(), w = d.getDay(), min = (s, x) => { const p = /^(\d+):(\d+)$/.exec(s || ''); return p ? p[1] * 60 + +p[2] : x; };
  if (o.sat && (w === 5 && m >= min(o.sf, 900) || w === 6 && m < min(o.st, 1200))) return true;
  if (!o.night || reminder && o.remNight !== false) return false;
  const a = min(o.nf, 1320), b = min(o.nt, 420); return a > b ? m >= a || m < b : m >= a && m < b;
}
module.exports = { hush, SNOOZE, key, at, due, merge, without, prune };
