package __PKG__;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import java.util.Calendar;
import org.json.JSONObject;

/** מתי האפליקציה שקטה: שעות שנקבעו ב"צלצול והקראה", שבת, וזמן שמקליטים פגישה.
    בזמן שקט ההתראות מופיעות בלי צליל ובלי רטט. "הטלפון על שקט" נקרא מהמכשיר עצמו. */
class Quiet {
    static JSONObject get(Context c) { try { return new JSONObject(RecSyncCore.prefs(c).getString("sound", "{}")); } catch (Exception e) { return new JSONObject(); } }
    static int min(String s, int d) { try { String[] p = s.split(":"); return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]); } catch (Exception e) { return d; } }
    /** לפי ההגדרות והשעה בלבד (נבדק בנפרד). day: 1=ראשון … 6=שישי, 7=שבת */
    static boolean hours(JSONObject o, int day, int m) { return sat(o, day, m) || night(o, m); }
    static boolean night(JSONObject o, int m) {
        if (o.optBoolean("night")) { int a = min(o.optString("nf"), 1320), b = min(o.optString("nt"), 420); if (a > b ? (m >= a || m < b) : (m >= a && m < b)) return true; }
        return false;
    }
    static boolean sat(JSONObject o, int day, int m) {
        if (o.optBoolean("sat")) { if (day == 6 && m >= min(o.optString("sf"), 900)) return true; if (day == 7 && m < min(o.optString("st"), 1200)) return true; }
        return false;
    }
    /** תזכורת לפי שעה: בשבת ובזמן פגישה תמיד בלי צליל. בשעות השקט הקבועות – לפי הבחירה "לצלצל גם בשעות השקט הקבועות" */
    static boolean remind(JSONObject o, int day, int m) { return sat(o, day, m) || (!o.optBoolean("remNight", true) && night(o, m)); }
    static boolean remind(Context c) {
        if (Meet.live != null) return true;
        Calendar k = Calendar.getInstance(); return remind(get(c), k.get(Calendar.DAY_OF_WEEK), k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE));
    }
    /** שבת: ההתראה רק מופיעה, בלי צליל ובלי רטט */
    static boolean still(Context c) { Calendar k = Calendar.getInstance(); return sat(get(c), k.get(Calendar.DAY_OF_WEEK), k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE)); }
    static boolean now(Context c) {
        if (Meet.live != null) return true;
        Calendar k = Calendar.getInstance(); return hours(get(c), k.get(Calendar.DAY_OF_WEEK), k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE));
    }
    /** normal / vibrate / silent. מצב "נא לא להפריע" נחשב שקט */
    static String ringer(Context c) {
        try { int f = ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).getCurrentInterruptionFilter(); if (f > NotificationManager.INTERRUPTION_FILTER_ALL) return "silent"; } catch (Exception ignored) { }
        int m = ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).getRingerMode();
        return m == AudioManager.RINGER_MODE_NORMAL ? "normal" : m == AudioManager.RINGER_MODE_VIBRATE ? "vibrate" : "silent";
    }
}
