// לאן מותר לפתוח קישור מתוך המסכים. כל השאר נחסם.
const OK = /^(https?|mailto|tel|sms|whatsapp):/i;
const allowed = u => OK.test(String(u || ''));
/** wa.me → תוכנת וואטסאפ שבמחשב (אם היא מותקנת) */
function whatsapp(u) {
  let x; try { x = new URL(u); } catch { return null; }
  if (!/^(wa\.me|api\.whatsapp\.com)$/i.test(x.hostname)) return null;
  const num = (x.searchParams.get('phone') || x.pathname.replace(/^\/+/, '')).replace(/\D/g, ''), text = x.searchParams.get('text') || '';
  if (!num && !text) return null;
  return 'whatsapp://send?' + [num && 'phone=' + num, text && 'text=' + encodeURIComponent(text)].filter(Boolean).join('&');
}
module.exports = { allowed, whatsapp };
