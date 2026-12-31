// שמירה במחשב: קובץ אחד, נכתב בשלמותו או בכלל לא. המפתח מוצפן בהצפנה של Windows (רק המשתמש הזה יכול לקרוא).
const fs = require('node:fs');
module.exports = function store(file, safe) {
  let d = {};
  for (const f of [file, file + '.bak']) { try { d = JSON.parse(fs.readFileSync(f, 'utf8')); break; } catch { } }
  const write = () => { const s = JSON.stringify(d); fs.writeFileSync(file + '.tmp', s); try { fs.copyFileSync(file, file + '.bak'); } catch { } fs.renameSync(file + '.tmp', file); };
  const enc = () => { try { return safe && safe.isEncryptionAvailable(); } catch { return false; } };
  return {
    get: (k, def) => (d[k] === undefined ? def : d[k]),
    set(o) { Object.assign(d, o); write(); },
    conn() { const c = d.conn; if (!c) return null; try { return { u: c.u, k: c.e ? safe.decryptString(Buffer.from(c.e, 'base64')) : c.k }; } catch { return null; } },
    setConn(c) {
      if (!c) { delete d.conn; write(); return; }
      d.conn = enc() ? { u: c.u, e: safe.encryptString(c.k).toString('base64') } : { u: c.u, k: c.k }; write();
    }
  };
};
