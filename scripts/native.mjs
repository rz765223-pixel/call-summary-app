// מוסיף לפרויקט האנדרואיד (שנוצר ב-npx cap add android) את הקוד המקומי מתיקיית native/:
// העלאה ישירה של הקלטות שיחה, הרשאת יומן שיחות, ו-WorkManager לריצה ברקע.
import fs from 'node:fs';
const a = JSON.parse(fs.readFileSync('brand/app.json', 'utf8'));
const pkg = a.appId, dir = 'android/app/src/main/java/' + pkg.replace(/\./g, '/') + '/';
fs.mkdirSync(dir, { recursive: true });
for (const f of fs.readdirSync('native').filter(f => f.endsWith('.java')))
  fs.writeFileSync(dir + f, fs.readFileSync('native/' + f, 'utf8').replace(/__PKG__/g, pkg));
// צליל ההתראות של האפליקציה
if (fs.existsSync('brand/sound/bizmind_chime.wav')) {
  fs.mkdirSync('android/app/src/main/res/raw', { recursive: true });
  fs.copyFileSync('brand/sound/bizmind_chime.wav', 'android/app/src/main/res/raw/bizmind_chime.wav');
}
// סמל הציפור בשורת ההתראות
if (fs.existsSync('brand/drawable/ic_stat_bird.xml')) {
  fs.mkdirSync('android/app/src/main/res/drawable', { recursive: true });
  fs.copyFileSync('brand/drawable/ic_stat_bird.xml', 'android/app/src/main/res/drawable/ic_stat_bird.xml');
}
const mf = 'android/app/src/main/AndroidManifest.xml';
let m = fs.readFileSync(mf, 'utf8');
for (const p of ['android.permission.READ_CALL_LOG', 'android.permission.READ_CONTACTS', 'android.permission.INTERNET', 'android.permission.POST_NOTIFICATIONS', 'android.permission.RECORD_AUDIO', 'android.permission.MODIFY_AUDIO_SETTINGS', 'android.permission.REQUEST_INSTALL_PACKAGES', 'android.permission.READ_PHONE_STATE'])
  if (!m.includes(p)) m = m.replace('</manifest>', `    <uses-permission android:name="${p}" />\n</manifest>`);
// שירות קריאת התראות וואטסאפ (פעיל רק אחרי אישור "גישה להתראות" בהגדרות הטלפון)
if (!m.includes('WaListener'))
  m = m.replace('</application>', `        <service android:name=".WaListener" android:exported="true"
            android:label="קריאת הודעות וואטסאפ"
            android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
            <intent-filter><action android:name="android.service.notification.NotificationListenerService" /></intent-filter>
        </service>
    </application>`);
// סיום שיחה → העלאה מהירה של ההקלטה
if (!m.includes('CallEndReceiver'))
  m = m.replace('</application>', `        <receiver android:name=".CallEndReceiver" android:exported="true">
            <intent-filter><action android:name="android.intent.action.PHONE_STATE" /></intent-filter>
        </receiver>
    </application>`);
// הכתבה קולית: מותר לפנות לשירות הדיבור של גוגל (אנדרואיד 11+)
if (!m.includes('RECOGNIZE_SPEECH'))
  m = m.replace('</manifest>', `    <queries><intent><action android:name="android.speech.action.RECOGNIZE_SPEECH" /></intent><intent><action android:name="android.intent.action.TTS_SERVICE" /></intent></queries>\n</manifest>`);
// מכשיר מסונן (נטפרי וכדומה): לכבד גם תעודת סינון שהותקנה במכשיר. בלי זה אנדרואיד 7+ חוסם את החיבור לשרת מאחורי הסינון
fs.mkdirSync('android/app/src/main/res/xml', { recursive: true });
fs.writeFileSync('android/app/src/main/res/xml/network_security_config.xml', `<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config>
        <trust-anchors>
            <certificates src="system" />
            <certificates src="user" />
        </trust-anchors>
    </base-config>
</network-security-config>
`);
if (!m.includes('networkSecurityConfig'))
  m = m.replace('<application', '<application\n        android:networkSecurityConfig="@xml/network_security_config"');
fs.writeFileSync(mf, m);
const gf = 'android/app/build.gradle';
let g = fs.readFileSync(gf, 'utf8');
if (!g.includes('androidx.work:work-runtime'))
  g = g.replace(/dependencies\s*\{/, m0 => m0 + '\n    implementation "androidx.work:work-runtime:2.10.0"');
// בלי "כיווץ" (R8) בגרסת השחרור: הוא משנה שמות של מחלקות שהאפליקציה מוצאת בזמן ריצה, וזה הפיל את 1.2.0 בפתיחה
g = g.replace(/minifyEnabled\s+true/g, 'minifyEnabled false').replace(/shrinkResources\s+true/g, 'shrinkResources false');
fs.writeFileSync(gf, g);
// ליתר ביטחון: אם הכיווץ בכל זאת רץ, לא לגעת בקוד שלנו ובפלאגינים
fs.appendFileSync('android/app/proguard-rules.pro', '\n-keep class ' + pkg + '.** { *; }\n-keep class com.getcapacitor.** { *; }\n-keep class androidx.work.** { *; }\n-keepattributes *Annotation*,Signature,InnerClasses\n');
console.log('native code added to', dir);
