/* נטען לפני המעטפת: נותן לה את מה שבאנדרואיד נותן Capacitor (RecSync, כפתור חזרה), עם המימוש של Windows */
window.WIN = (function(){
  var L = {}, B = window.BizWin, he = [];
  function voices(){ try { he = speechSynthesis.getVoices().filter(function(v){ return /^(he|iw)/i.test(v.lang); }); } catch(e){} return he; }
  try { voices(); speechSynthesis.onvoiceschanged = function(){ voices(); if (window.WIN) WIN.tts(); }; } catch(e){}
  var none = function(){ return Promise.reject(new Error('לא קיים במחשב')); };
  window.Capacitor = { Plugins: {
    App: { addListener: function(n, f){ L[n] = f; }, minimizeApp: function(){} },
    RecSync: {
      setConn: function(c){ return B.call('setConn', c); }, status: function(){ return B.call('status'); },
      pickFolder: function(){ return B.call('pickFolder'); }, enable: function(o){ return B.call('enable', o); }, syncNow: function(){ return B.call('syncNow'); },
      setNotify: function(o){ return B.call('set', { notify: o.on }); },
      remSet: function(o){ return B.call('remSet', o); }, remAsk: function(){ return Promise.resolve({ notif: true, exact: true }); }, remOpened: function(){ return Promise.resolve(null); },
      haptic: function(){ return Promise.resolve(); }, askCallLog: none, openWaAccess: none, pickWaFolder: none, setWa: none, listen: none
    } } };
  return { back: function(){ if (L.backButton) L.backButton(); }, pause: function(){ if (L.pause) L.pause(); }, resume: function(){ if (L.resume) L.resume(); }, voices: voices };
})();
