// קורא את brand/app.json ומכין ממנו את שם האפליקציה, המזהה והגרסה לבנייה
import fs from 'node:fs';
const a = JSON.parse(fs.readFileSync('brand/app.json', 'utf8'));
if (!/^\d+\.\d+\.\d+$/.test(a.version)) throw new Error('version must look like 1.2.3');
if (!/^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$/.test(a.appId)) throw new Error('appId must look like com.company.app');
fs.writeFileSync('www/version.js',
  'window.APP_INFO=' + JSON.stringify({ version: a.version, name: a.appName }) + ';\n');
fs.writeFileSync('capacitor.config.json', JSON.stringify({
  appId: a.appId,
  appName: a.appName,
  webDir: 'www',
  android: { allowMixedContent: false, backgroundColor: a.splashColor || '#ffffff' },
  plugins: { SystemBars: { insetsHandling: 'css', initialViewportFitValueHint: 'cover' } }
}, null, 2));
// versionCode עולה בכל בנייה (מספר הריצה), כדי שאנדרואיד יסכים להתקין עדכון מעל הגרסה הקודמת
const out = process.env.GITHUB_OUTPUT;
if (out) fs.appendFileSync(out, `version=${a.version}\nprimary=${a.primaryColor}\niconBg=${a.iconBackground || a.primaryColor}\nsplash=${a.splashColor}\nsplashDark=${a.splashColorDark || a.splashColor}\nname=${a.appName}\n`);
console.log('prepared', a.appId, a.version);
