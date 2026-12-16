// מוסיף לפרויקט האנדרואיד (שנוצר ב-npx cap add android) את הקוד המקומי מתיקיית native/:
// העלאה ישירה של הקלטות שיחה, הרשאת יומן שיחות, ו-WorkManager לריצה ברקע.
import fs from 'node:fs';
const a = JSON.parse(fs.readFileSync('brand/app.json', 'utf8'));
const pkg = a.appId, dir = 'android/app/src/main/java/' + pkg.replace(/\./g, '/') + '/';
fs.mkdirSync(dir, { recursive: true });
for (const f of fs.readdirSync('native').filter(f => f.endsWith('.java')))
  fs.writeFileSync(dir + f, fs.readFileSync('native/' + f, 'utf8').replace(/__PKG__/g, pkg));
const mf = 'android/app/src/main/AndroidManifest.xml';
let m = fs.readFileSync(mf, 'utf8');
for (const p of ['android.permission.READ_CALL_LOG', 'android.permission.INTERNET', 'android.permission.POST_NOTIFICATIONS'])
  if (!m.includes(p)) m = m.replace('</manifest>', `    <uses-permission android:name="${p}" />\n</manifest>`);
fs.writeFileSync(mf, m);
const gf = 'android/app/build.gradle';
let g = fs.readFileSync(gf, 'utf8');
if (!g.includes('androidx.work:work-runtime'))
  g = g.replace(/dependencies\s*\{/, m0 => m0 + '\n    implementation "androidx.work:work-runtime:2.10.0"');
fs.writeFileSync(gf, g);
console.log('native code added to', dir);
