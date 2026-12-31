// מכין את תיקיית app/: אותה מעטפת של אפליקציית האנדרואיד (www/index.html) + החלקים של Windows.
// כך שינוי במסך החיבור או בטעינה נכתב פעם אחת ועובד בשתיהן.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const W = path.join(path.dirname(fileURLToPath(import.meta.url)), '..'), ROOT = path.join(W, '..');
const p = (...a) => path.join(W, ...a), r = (...a) => path.join(ROOT, ...a);
const pkg = JSON.parse(fs.readFileSync(p('package.json'), 'utf8')), brand = JSON.parse(fs.readFileSync(r('brand/app.json'), 'utf8'));

fs.rmSync(p('app'), { recursive: true, force: true });
fs.mkdirSync(p('app'), { recursive: true }); fs.mkdirSync(p('build'), { recursive: true });
let h = fs.readFileSync(r('www/index.html'), 'utf8');
const once = (from, to) => { if (h.split(from).length !== 2) throw new Error('www/index.html השתנה, לא נמצא בדיוק פעם אחת: ' + from); h = h.replace(from, () => to); };
once('<script src="version.js"></script>', '<script src="version.js"></script>\n<script src="win-before.js"></script>\n<link rel="stylesheet" href="win.css">');
once('</body>', '<script src="win-after.js"></script>\n</body>');
fs.writeFileSync(p('app/index.html'), h);
fs.writeFileSync(p('app/version.js'), 'window.APP_INFO=' + JSON.stringify({ version: pkg.version, name: brand.appName, platform: 'windows' }) + ';\n');
for (const f of fs.readdirSync(p('src/web'))) fs.copyFileSync(p('src/web', f), p('app', f));
fs.copyFileSync(p('node_modules/@breezystack/lamejs/dist/lamejs.iife.js'), p('app/lame.js'));
fs.copyFileSync(r('brand/sound/bizmind_chime.wav'), p('app/chime.wav'));
fs.copyFileSync(r('brand/icon-only.png'), p('app/icon.png'));
fs.copyFileSync(r('brand/icon-only.png'), p('build/icon.png'));
console.log('prepared windows', pkg.version);
