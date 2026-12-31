// הגשר היחיד בין המסכים לתוכנה: רק הפעולות שברשימה API ב-main.js
const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('BizWin', {
  call: (name, arg) => ipcRenderer.invoke('api', String(name), arg).then(r => { if (!r.ok) throw new Error(r.err); return r.r; }),
  on: fn => { ipcRenderer.on('ev', (e, name, d) => fn(name, d)); }
});
