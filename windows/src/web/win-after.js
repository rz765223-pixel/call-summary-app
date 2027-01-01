/* נטען אחרי המעטפת: מה ששונה במחשב – הגדרות, סרגל צד, קיצורי מקלדת, גרירת קבצים, עדכון */
(function(){
  var B = window.BizWin, W = window.WIN, ST = {}, UP = { state: '' };
  try { delete window.Capacitor; } catch(e){}          // המסכים מזהים לפי זה טלפון או טאבלט, וכאן מחשב
  delete window.appVoice; window.appVoice = undefined;   // הכתבה: מיקרופון המחשב, והתמלול בשרת
  function ui(){ return frame.contentWindow; }
  function E(s){ return String(s == null ? '' : s).replace(/[&<>"]/g, function(c){ return { '&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;' }[c]; }); }
  function fail(e){ toast(String(e && e.message || e)); }

  /* ---------- קישורים, קול, תזכורות ---------- */
  window.appOpen = function(u){ if (u) B.call('open', String(u)).catch(fail); };
  window.appRemind = function(list, hold){ return B.call('remSet', { list: list || [], hold: hold || [] }); };
  window.appSound = function(o){ return B.call('sound', o); };   // שעות שקט ושבת חלות גם על התזכורות וההתראות כאן
  window.appRemindAsk = function(){ return Promise.resolve({ notif: true, exact: true }); };
  // קול חינמי של Windows, רק אם מותקן קול עברי. בלי זה הציפור מדברת בקול של השרת
  W.tts = function(){
    if (!W.voices().length){ window.appTtsSpeak = undefined; window.appTtsVoices = undefined; return; }
    window.appTtsVoices = function(){ return Promise.resolve({ ok: true, voices: W.voices().map(function(v){ return { name: v.name, net: !v.localService }; }) }); };
    window.appTtsSpeak = function(t, o){ o = o || {}; return new Promise(function(ok, no){ var l = W.voices(), u = new SpeechSynthesisUtterance(String(t || ''));
      u.voice = l.filter(function(v){ return v.name === o.voice; })[0] || l[0]; u.lang = 'he-IL'; u.rate = +o.rate || 1; u.pitch = +o.pitch || 1;
      u.onend = function(){ ok({ ok: true }); }; u.onerror = function(e){ no(new Error(e.error || 'שגיאה')); }; speechSynthesis.cancel(); speechSynthesis.speak(u); }); };
  };
  W.tts();

  /* ---------- עדכון התוכנה ---------- */
  window.checkUpdate = function(manual){ if (!manual) return; toast('בודק עדכון…'); B.call('update').then(function(u){ UP = u; if (u.state === 'ready') ready(); else toast(u.state === 'down' ? 'יש גרסה חדשה (' + u.v + '). היא יורדת ברקע.' : u.state === 'err' ? 'לא הצלחתי לבדוק עדכון כרגע.' : 'התוכנה מעודכנת. גרסה ' + INFO.version); paint(); }, fail); };
  function ready(){ toast('גרסה ' + UP.v + ' מוכנה', 'הפעלה מחדש', function(){ B.call('install').catch(fail); }); }

  /* ---------- הגדרות ---------- */
  var KEYS = [['Control+Shift+Space','Ctrl + Shift + רווח'],['Control+Alt+M','Ctrl + Alt + מ (M)'],['Alt+Shift+N','Alt + Shift + N'],['','בלי קיצור']];
  function sw(k, t, d){ return '<label class="w-sw"><span><b>' + t + '</b><small>' + d + '</small></span><input type="checkbox" data-set="' + k + '"' + (ST[k] ? ' checked' : '') + '></label>'; }
  function paint(){
    var el = $('recBox'); if (!el || !$('sSet').classList.contains('on')) return;
    var h = '<h2>התוכנה במחשב</h2>' + sw('autostart','להפעיל עם Windows','כדי שתזכורות יצלצלו גם בלי לפתוח את התוכנה') + sw('background','להמשיך ברקע אחרי סגירת החלון','הסמל נשאר ליד השעון') +
      sw('notify','התראה כששיחה סוכמה','עם מי, משפט סיכום, וכמה משימות. שיחות משפחה לא מוצגות') +
      '<label class="w-sw"><span><b>קיצור מקלדת למשימה חדשה</b><small>פועל מכל תוכנה במחשב</small></span><select id="wKey">' + KEYS.map(function(k){ return '<option value="' + k[0] + '"' + (k[0] === ST.hotkey ? ' selected' : '') + '>' + k[1] + '</option>'; }).join('') + '</select></label>' +
      '<h2>הקלטות מהמחשב</h2><p>פגישה בזום או בחדר, או קובץ הקלטה שיש לך. הסיכום והמשימות מגיעים כמו משיחת טלפון, ומשתמשים בקרדיט כמוה.</p>' +
      '<div class="row"><button class="sec" data-do="rec">הקלטת פגישה</button><button class="sec" data-do="up">העלאת קובץ</button></div>' +
      '<div class="kv"><b>תיקייה שעולה לבד</b><span>' + (ST.hasFolder ? E(ST.folder) : 'לא נבחרה') + '</span></div>' +
      '<div class="row"><button class="sec" data-do="folder">' + (ST.hasFolder ? 'החלפת התיקייה' : 'בחירת תיקייה') + '</button>' + (ST.hasFolder ? '<button class="sec" data-do="toggle">' + (ST.enabled ? 'כיבוי' : 'הפעלה') + '</button><button class="sec" data-do="now">בדיקה עכשיו</button>' : '') + '</div>' +
      (ST.lastMsg ? '<p class="w-st">' + E(ST.lastMsg) + (ST.queue ? ' · ' + ST.queue + ' בתור' : '') + '</p>' : '');
    (ST.orphans || []).forEach(function(o, i){ h += '<div class="w-card"><b>הקלטה שלא נשלחה</b><small>' + new Date(o.date).toLocaleString('he-IL', { dateStyle: 'short', timeStyle: 'short' }) + ' · ' + o.mb + 'MB</small><div class="row"><button class="sec" data-do="orph" data-i="' + i + '">שליחה לסיכום</button><button class="sec w-del" data-do="orphdel" data-i="' + i + '">מחיקה</button></div></div>'; });
    if ((ST.failed || []).length) h += '<div class="w-card"><b>לא עלו</b>' + ST.failed.map(function(f){ return '<small>' + E(f.name) + ': ' + E(f.err) + '</small>'; }).join('') + '<div class="row"><button class="sec" data-do="retry">לנסות שוב</button><button class="sec" data-do="clear">הסרה מהרשימה</button></div></div>';
    h += '<h2>קול</h2><p>' + (W.voices().length ? 'מותקן במחשב קול עברי. הציפור מדברת בו, בחינם.' : 'אין במחשב קול עברי, ולכן הציפור מדברת בקול של גוגל, שיש לו מכסה יומית. להתקנת קול עברי חינם: בהגדרות שייפתחו לוחצים "הוספת קולות", בוחרים "עברית", ומפעילים את התוכנה מחדש.') + '</p>' + (W.voices().length ? '' : '<div class="row"><button class="sec" data-do="speech">פתיחת הגדרות הדיבור</button></div>') +
      '<h2>קיצורי מקלדת</h2><div class="w-keys">' + [['Ctrl N','משימה חדשה'],['Ctrl F','חיפוש'],['Esc','חזרה / סגירת חלון'],['F5','רענון המסכים'],['Ctrl P','הדפסה'],['Ctrl + / −','הגדלה והקטנה'],['F11','מסך מלא']].map(function(k){ return '<span><kbd dir="ltr">' + k[0] + '</kbd>' + k[1] + '</span>'; }).join('') + '</div>';
    el.innerHTML = h; el.style.display = 'block';
  }
  window.recPaint = function(s){ if (s) ST = s; window.REC = ST; paint(); };
  window.recRefresh = function(){ B.call('status').then(recPaint, fail); };
  window.recNow = undefined;   // במסכים: כפתור "סריקה עכשיו" לא מחכה לטלפון
  $('recBox').addEventListener('change', function(ev){ var t = ev.target, o = {};
    if (t.id === 'wKey') o.hotkey = t.value; else if (t.dataset.set) o[t.dataset.set] = t.checked; else return;
    B.call('set', o).then(recPaint, function(e){ fail(e); recRefresh(); }); });
  $('recBox').addEventListener('click', function(ev){ var b = ev.target.closest('[data-do]'); if (!b) return; var d = b.dataset.do, o = (ST.orphans || [])[b.dataset.i];
    if (d === 'rec') B.call('recorder').catch(fail);
    if (d === 'up') upload();
    if (d === 'folder') B.call('pickFolder').then(recPaint, fail);
    if (d === 'toggle') B.call('enable', { on: !ST.enabled }).then(recPaint, fail);
    if (d === 'now') B.call('syncNow').then(recPaint, fail);
    if (d === 'orph') B.call('orphan', { path: o.path }).then(recPaint, fail);
    if (d === 'orphdel' && confirm('למחוק את ההקלטה? אי אפשר לשחזר אותה.')) B.call('orphan', { path: o.path, del: true }).then(recPaint, fail);
    if (d === 'retry') B.call('retryFailed').then(recPaint, fail);
    if (d === 'clear') B.call('clearFailed').then(recPaint, fail);
    if (d === 'speech') B.call('speech').catch(fail);
  });
  function upload(){ B.call('pickUpload').then(function(m){ if (m) toast(m); }, fail); }

  /* ---------- חיבור: מזהה לבד את שתי השורות שהועתקו ---------- */
  $('sConnect').querySelector('h1').textContent = 'חיבור המחשב';
  $('sConnect').querySelector('p').innerHTML = 'פעם אחת בלבד. בטאבלט או בטלפון שכבר מחובר פותחים את האפליקציה, לוחצים על <b>פלטת הצבעים</b> למעלה, ואז <b>"חיבור מכשיר נוסף (טלפון)"</b>. שולחים לעצמך את שתי השורות, ומעתיקים אותן כאן במחשב. התוכנה תזהה אותן לבד.';
  $('sConnect').querySelector('.hint').textContent = 'שתי השורות הן הכניסה לנתונים שלך. לא מעבירים אותן לאף אחד.';
  var tried = '';
  function clip(){ if (!$('sConnect').classList.contains('on')) return; B.call('clip').then(function(t){ if (!t || t === tried || $('iUrl').value || $('iKey').value) return; tried = t;
    $('iUrl').value = (t.match(/https:\/\/script\.google\.com\/[^\s"']+\/exec/) || [''])[0]; $('iKey').value = (t.match(/\b[0-9a-f]{64}\b/i) || [''])[0]; doConnect(); }, function(){}); }
  setInterval(clip, 1500); window.addEventListener('focus', clip); clip();
  // הדבקה של שתי השורות ביחד בשדה אחד מתחלקת לבד
  $('iUrl').addEventListener('input', function(){ var k = (this.value.match(/\b[0-9a-f]{64}\b/i) || [])[0], u = (this.value.match(/https:\/\/script\.google\.com\/[^\s"']+\/exec/) || [])[0]; if (k && u){ this.value = u; $('iKey').value = k; } });
  $('iKey').type = 'password';
  var oDis = disconnect; window.disconnect = function(){ oDis(); if (!CONN) B.call('setConn', null).catch(fail); };
  var oRecConn = window.recConn; window.recConn = function(){ oRecConn(); if (CONN && tried){ tried = ''; B.call('clipClear').catch(function(){}); } };   // המפתח לא נשאר בלוח ההעתקה

  /* ---------- בתוך המסכים: סרגל צד במקום הסרגל התחתון, Esc, גרירת קבצים ---------- */
  var CSS = '@media (min-width:900px){body{padding-inline-start:212px!important}' +
    '.bnav{top:0!important;bottom:0!important;right:0!important;left:auto!important;width:212px;flex-direction:column;justify-content:flex-start;gap:4px;padding:18px 12px!important;border-top:0!important;border-left:1px solid var(--line);box-shadow:none!important;overflow-y:auto;z-index:4;background:var(--card)!important}' +
    '.bnav .tab{flex:none!important;flex-direction:row!important;justify-content:flex-start!important;align-items:center;gap:12px;width:100%;min-height:46px!important;padding:0 14px!important;border-radius:12px;font-size:15px!important;text-align:start;position:relative}' +
    '.bnav .tab svg,.bnav .tab.on svg{width:22px!important;height:22px!important;padding:0!important;margin:0!important;background:none!important;flex:none}' +
    '.bnav .tab.on{background:color-mix(in srgb,var(--acc) 13%,transparent)!important}.bnav .tab:hover{background:color-mix(in srgb,var(--acc) 7%,transparent)}' +
    '.bnav .tab .count{position:static!important;margin-inline-start:auto}' +
    '.bnav .w-sep{display:block!important;height:1px;background:var(--line);margin:10px 6px;flex:none}.bnav .w-only{display:flex!important}}' +
    '.bnav .w-only,.bnav .w-sep{display:none}' +
    '#wDrop{position:fixed;inset:0;z-index:9999;display:flex;align-items:center;justify-content:center;background:color-mix(in srgb,var(--card) 88%,transparent);border:3px dashed var(--acc);font-size:22px;font-weight:600;color:var(--acc);pointer-events:none}' +
    '::-webkit-scrollbar{width:12px;height:12px}::-webkit-scrollbar-thumb{background:color-mix(in srgb,var(--ink) 22%,transparent);border-radius:9px;border:3px solid transparent;background-clip:content-box}::-webkit-scrollbar-track{background:transparent}';
  var I = function(p){ return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + p + '</svg>'; };
  var TOOLS = [['rec','הקלטת פגישה',I('<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="3.5" fill="currentColor"/>')],['up','העלאת הקלטה',I('<path d="M12 16V4M7 9l5-5 5 5M4 20h16"/>')],['set','הגדרות המחשב',I('<rect x="3" y="4" width="18" height="12" rx="2"/><path d="M8 20h8M12 16v4"/>')]];
  function dress(){
    var d = frame.contentDocument; if (!d || !d.body || d.getElementById('wCss')) return;
    var s = d.createElement('style'); s.id = 'wCss'; s.textContent = CSS; d.body.appendChild(s);
    var n = d.querySelector('.bnav'); if (n){ var sp = d.createElement('i'); sp.className = 'w-sep'; n.appendChild(sp);
      TOOLS.forEach(function(t){ var b = d.createElement('button'); b.className = 'tab w-only'; b.dataset.w = t[0]; b.innerHTML = t[2] + t[1]; b.onclick = function(){ t[0] === 'rec' ? B.call('recorder').catch(fail) : t[0] === 'up' ? upload() : showSettings(); }; n.appendChild(b); }); }
    d.addEventListener('keydown', esc); d.addEventListener('mouseup', side); drop(d);
  }
  // סקירת הבוקר והחלון התחתון נסגרים ראשונים, ואחריהם מה שכפתור "חזרה" סוגר באנדרואיד
  function top(){ try { var w = ui(), d = frame.contentDocument; if (!$('sSet').classList.contains('on')){ if (d.getElementById('x12') && w.x12Close){ w.x12Close(); return true; } if (d.querySelector('#sheet .sheet') && w.closeSheet){ w.closeSheet(); return true; } } } catch(e){} return false; }
  var oBack = W.back; W.back = function(){ if (!top()) oBack(); };
  function esc(ev){ if (ev.key === 'Escape' && !ev.defaultPrevented && !ev.isComposing) W.back(); }
  function side(ev){ if (ev.button === 3){ ev.preventDefault(); W.back(); } }
  document.addEventListener('keydown', esc); document.addEventListener('mouseup', side); drop(document);
  function drop(d){
    var has = function(ev){ return ev.dataTransfer && [].indexOf.call(ev.dataTransfer.types, 'Files') >= 0; }, el = null, off = function(){ if (el) el.remove(); el = null; };
    d.addEventListener('dragover', function(ev){ if (!has(ev)) return; ev.preventDefault(); if (!el && CONN){ el = d.createElement('div'); el.id = 'wDrop'; el.textContent = 'שחרור כאן מעלה את ההקלטה לסיכום'; d.body.appendChild(el); } });
    d.addEventListener('dragleave', function(ev){ if (!ev.relatedTarget) off(); });
    d.addEventListener('drop', function(ev){ off(); if (!has(ev) || ev.defaultPrevented) return; ev.preventDefault(); if (!CONN) return;
      [].slice.call(ev.dataTransfer.files, 0, 10).reduce(function(p, f){ return p.then(function(){ if (f.size > 26214400) return '"' + f.name + '" גדול מ-25MB. צריך לקצר אותו או לשמור כ-mp3.'; return f.arrayBuffer().then(function(b){ return B.call('dropped', { name: f.name, modified: f.lastModified, data: new Uint8Array(b) }); }); }).then(function(m){ if (m) toast(m); }); }, Promise.resolve()).catch(fail); });
  }
  frame.addEventListener('load', dress);

  /* ---------- פעולות מהמגש, מקיצור מקלדת ומהתראות: מחכות שהמסכים ייטענו ---------- */
  function when(f){ var n = 0; (function go(){ var ok = false; try { ok = frame.style.display === 'block' && ui().DATA && (top(), f(ui()) !== false); } catch(e){} if (!ok && n++ < 60) setTimeout(go, 400); })(); }
  var ACT = {
    settings: function(){ if (CONN) showSettings(); },
    reload: function(){ if (CONN) reloadUi(); },
    load: function(){ try { ui().load(); } catch(e){} },
    search: function(){ when(function(w){ closeSettings(); w.x6Search(); }); },
    add: function(){ when(function(w){ closeSettings(); w.show('tasks'); w.ADDING = true; w.THEME_OPEN = false; w.render(); }); },
    quick: function(){ when(function(w){ closeSettings(); w.x10Quick(); }); },
    wait: function(){ when(function(w){ w.x63To('wait'); }); },
    calls: function(){ when(function(w){ w.x63To('calls'); }); },
    task: function(r){ when(function(w){ closeSettings(); return w.x62Go ? w.x62Go(r) : (w.x4GoTask(Number(r)), true); }); }
  };
  B.on(function(n, d){
    if (n === 'act' && ACT[d.name]) ACT[d.name](d.d);
    if (n === 'back') W.back(); if (n === 'pause') W.pause(); if (n === 'resume') W.resume();
    if (n === 'toast') toast(d);
    if (n === 'status'){ ST = d; paint(); }
    if (n === 'uploaded') toast('ההקלטה עלתה. הסיכום יגיע בדקות הקרובות.');
    if (n === 'update'){ UP = d; if (d.state === 'ready') ready(); }
  });
  B.call('status').then(function(s){ ST = s; if ((s.orphans || []).length) toast('יש הקלטת פגישה שלא נשלחה', 'לצפייה', function(){ showSettings(); }); }, function(){});
  B.call('ready').then(function(r){ if (CONN && !r.conn) recConn(); }, function(){});
})();
