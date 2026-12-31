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
module.exports = { SNOOZE, key, at, due, merge, without, prune };
