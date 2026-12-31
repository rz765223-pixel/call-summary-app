// איזה קבצים מעלים מתיקיית ההקלטות. אותם סוגים ואותה מגבלה כמו באנדרואיד.
const fs = require('node:fs'), path = require('node:path');
const AUDIO = /\.(aac|mp3|m4a|wav|ogg|flac|amr|opus|3gp)$/i, MAX = 25 * 1024 * 1024, MIN_AGE = 60000;
/** קבצים חדשים בתיקייה ובתת-תיקיות (שתי רמות: Zoom למשל פותח תיקייה לכל פגישה) */
function scan(dir, since, seen, now, depth = 2) {
  let out = [], list;
  try { list = fs.readdirSync(dir, { withFileTypes: true }); } catch { return out; }
  for (const e of list) {
    if (e.name.startsWith('.') || e.name.startsWith('~')) continue;
    const p = path.join(dir, e.name);
    if (e.isDirectory()) { if (depth > 0) out = out.concat(scan(p, since, seen, now, depth - 1)); continue; }
    if (!e.isFile() || !AUDIO.test(e.name)) continue;
    let s; try { s = fs.statSync(p); } catch { continue; }
    // קובץ שהועתק למחשב שומר לפעמים תאריך ישן, ולכן בודקים גם מתי נוצר כאן
    const t = Math.max(s.mtimeMs, s.birthtimeMs || 0), id = p + '|' + s.size;
    if (t <= since || seen[id] || !s.size || now - s.mtimeMs < MIN_AGE) continue;
    out.push({ id, path: p, name: e.name, size: s.size, modified: s.mtimeMs, t });
  }
  return out.sort((a, b) => a.t - b.t);
}
module.exports = { AUDIO, MAX, scan };
