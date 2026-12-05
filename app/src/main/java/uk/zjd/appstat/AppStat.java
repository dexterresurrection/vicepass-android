// Копия общей библиотеки статистики (статистика приложений для панели, очередь 02.12 п.8). Правки — там, сюда копировать.
package uk.zjd.appstat;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Application;
import android.app.UiModeManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telephony.TelephonyManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Статистика приложения для раздела «📱 Приложения» (служба appstatd). Только с согласия; без IP, аккаунта и содержимого.
 *
 * <pre>
 * // Application.onCreate():
 * AppStat.init(this, "messenger", "vice", BuildConfig.VERSION_NAME);
 * // AndroidManifest.xml (внутри application):
 * &lt;service android:name="uk.zjd.appstat.AppStatJob" android:permission="android.permission.BIND_JOB_SERVICE" android:exported="false"/&gt;
 * </pre>
 * Время на экране библиотека считает сама (первая видимая Activity — последняя остановленная). Окна-вопроса больше нет
 * (владелец 04.12.2026: «у нас всё обезличенно»): статистика включена сама, если человек её не выключал, кроме стран, где закон
 * требует согласия ({@link #CONSENT_COUNTRIES}) — там выключена, пока человек не включит. Выключатель в настройках приложения —
 * {@link #enabled()} / {@link #setEnabled(boolean)}; есть ли закон о согласии — {@link #consentRequired(Context)}.
 * Сводка уходит при открытии приложения и раз в сутки фоновой задачей (JobScheduler) — даже если приложение не открывали:
 * так молчание установки почти наверняка значит удаление.
 */
public final class AppStat {
    public static final String[] DEFAULT_URLS = {"https://cabinet.zjd.uk/appstat/v1/report", "https://cabinet.0nn.us/appstat/v1/report"};
    static final int JOB_ID = 0x41505354;            // «APST»
    /** ЕС, ЕЭЗ, Великобритания, Швейцария: статистика выключена, пока человек сам не включит её в настройках. */
    public static final java.util.Set<String> CONSENT_COUNTRIES = java.util.Collections.unmodifiableSet(new java.util.HashSet<>(
        java.util.Arrays.asList("AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE", "IT", "LV", "LT",
            "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE", "IS", "LI", "NO", "GB", "CH")));

    /** Настройки. Обязательны app (семейство из apps.json службы), line (cloud|vice), version. */
    public static final class Config {
        public String app, line, version;
        public String[] urls = DEFAULT_URLS;
        /** Окна больше нет (владелец 04.12.2026); поле оставлено, чтобы старый код собирался, и ни на что не влияет. */
        @Deprecated public boolean autoAsk = false;
        /** Включить статистику само, если человек (и приложение) не отвечали; в {@link #CONSENT_COUNTRIES} — нет. */
        public boolean defaultOn = true;
        public int askAfter = 2;
        public int jobId = JOB_ID;
        /** Своё согласие приложения (свой экран вопроса): null — человек ещё не отвечал. Задано — библиотека не спрашивает сама. */
        public ConsentSource consent;
        public Config(String app, String line, String version) { this.app = app; this.line = line; this.version = version; }
    }

    /** Ответ приложения о согласии: null — не спрашивали; country — можно ли слать страну. */
    public interface ConsentSource { Boolean granted(); boolean country(); }

    private static volatile AppStat inst;
    private final Context ctx;
    private final Config cfg;
    final Ledger ledger;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int started;
    private boolean asking;
    private Ledger.Device dev;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            ledger.checkpoint(System.currentTimeMillis());
            if (ledger.onScreen()) main.postDelayed(this, 60_000);
        }
    };

    public static AppStat init(Application app, String appId, String line, String version) {
        return init(app, new Config(appId, line, version));
    }

    /** Версия — из PackageManager (versionName), BuildConfig не нужен. */
    public static AppStat init(Application app, String appId, String line) {
        String v = "0.0.0";
        try { v = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName; } catch (Exception ignored) { }
        return init(app, new Config(appId, line, v == null ? "0.0.0" : v.split("[ -]")[0]));
    }

    public static synchronized AppStat init(Application app, Config cfg) {
        if (inst != null) return inst;
        if (!mainProcess(app)) return null;     // служебные процессы (VPN-демон, :bg) не считают и не шлют
        inst = new AppStat(app, cfg);
        app.registerActivityLifecycleCallbacks(inst.callbacks);
        inst.syncConsent();
        inst.applyDefault();
        inst.schedule();
        inst.sendSoon();
        return inst;
    }

    private static boolean mainProcess(Context c) {
        String name = null;
        if (Build.VERSION.SDK_INT >= 28) name = Application.getProcessName();
        else try (java.io.FileInputStream in = new java.io.FileInputStream("/proc/self/cmdline")) {
            byte[] b = new byte[256];
            int n = in.read(b), e = 0;
            while (e < n && b[e] != 0) e++;
            name = new String(b, 0, Math.max(0, e), StandardCharsets.UTF_8);
        } catch (Exception ignored) { }
        return name == null || name.isEmpty() || name.equals(c.getPackageName());
    }

    /** Уже запущенный учёт (null — init не звали). */
    public static AppStat get() { return inst; }

    private AppStat(Context c, Config cfg) {
        this.ctx = c.getApplicationContext();
        this.cfg = cfg;
        final SharedPreferences p = ctx.getSharedPreferences("appstat", Context.MODE_PRIVATE);
        final SharedPreferences.Editor[] ed = {null};
        Ledger.Kv kv = new Ledger.Kv() {
            @Override public String get(String k, String def) { return p.getString(k, def); }
            @Override public void put(String k, String v) { if (ed[0] == null) ed[0] = p.edit(); ed[0].putString(k, v); }
            @Override public void apply() { if (ed[0] != null) { ed[0].apply(); ed[0] = null; } }
        };
        ledger = new Ledger(kv, cfg.app, cfg.line, "android", cfg.version, cfg.askAfter, TimeZone.getDefault());
        try {   // данные из резервной копии на другом телефоне — не та же установка
            ledger.bind(ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).firstInstallTime, System.currentTimeMillis());
        } catch (Exception ignored) { }
    }

    // ── согласие ──
    /** Config.consent: ответ приложения поменялся — принять (при запуске, на каждом экране и в суточной задаче). */
    void syncConsent() {
        if (cfg.consent == null) return;
        Boolean g;
        boolean c;
        try { g = cfg.consent.granted(); c = cfg.consent.country(); } catch (RuntimeException e) { return; }
        if (g == null) return;
        if (!ledger.asked() || ledger.granted() != g || (g && ledger.country() != c)) setConsent(g, c);
    }

    /** Человек не отвечал (и приложение тоже): включить само, кроме стран с законом о согласии. */
    void applyDefault() {
        if (!cfg.defaultOn || ledger.asked()) return;
        if (cfg.consent != null) {
            try { if (cfg.consent.granted() != null) return; } catch (RuntimeException e) { return; }
        }
        if (consentRequired(ctx)) return;
        setConsent(true, true);
    }

    /** Есть ли в стране человека закон, требующий согласия (по SIM, сети, затем настройкам языка). */
    public static boolean consentRequired(Context c) { return CONSENT_COUNTRIES.contains(countryOf(c)); }

    /** Для выключателя «Отправлять обезличенную статистику». При Config.consent выключатель — в самом приложении. */
    public boolean enabled() { return ledger.asked() && ledger.granted(); }

    public void setEnabled(boolean on) { setConsent(on, on); }

    /** null — не спрашивали; иначе ответ. */
    public Boolean consent() { return ledger.asked() ? ledger.granted() : null; }

    public void setConsent(boolean yes, boolean country) {
        ledger.consent(yes, country, System.currentTimeMillis());
        schedule();
        if (yes) sendSoon();
    }

    /** Что уйдёт в следующей сводке (показать в настройках). Пусто — согласия нет. */
    public String sample() { return ledger.sample(device(), System.currentTimeMillis()); }

    /** Старое окно-вопрос. Владелец 04.12.2026 велел убрать окно во всех приложениях: не звать, нужен выключатель
     * в настройках ({@link #setEnabled}). Оставлено, чтобы старый код собирался. */
    @Deprecated
    public void ask(final Activity a) {
        if (asking || a.isFinishing()) return;
        asking = true;
        boolean ru = isRu();
        float dp = a.getResources().getDisplayMetrics().density;
        final CheckBox cc = new CheckBox(a);
        cc.setText(ru ? "И страну (по SIM-карте или настройкам)" : "And the country (from the SIM card or settings)");
        cc.setChecked(true);
        LinearLayout box = new LinearLayout(a);
        int pad = (int) (20 * dp);
        box.setPadding(pad, (int) (4 * dp), pad, 0);
        box.addView(cc);
        try {
            new AlertDialog.Builder(a)
                .setTitle(ru ? "Помочь сделать приложение лучше?" : "Help us make the app better?")
                .setMessage(ru
                    ? "Раз в сутки приложение будет отправлять нам обезличенную статистику: сколько минут оно было открыто, версию, модель телефона и систему.\n\nБез имени, аккаунта, номера, IP-адреса, переписки и файлов — только числа и случайный номер установки. Так мы видим, чем пользуются, и понимаем, что улучшать."
                    : "Once a day the app will send us anonymous statistics: how many minutes it was open, the version, phone model and system.\n\nNo name, account, phone number, IP address, messages or files — only numbers and a random install number. It shows us what people use and what to improve.")
                .setView(box)
                .setPositiveButton(ru ? "Да, отправлять" : "Yes, send", (d, w) -> { asking = false; setConsent(true, cc.isChecked()); })
                .setNegativeButton(ru ? "Нет" : "No", (d, w) -> { asking = false; setConsent(false, false); })
                .setOnCancelListener(d -> asking = false)   // закрыл, не ответив — спросим в другой раз
                .show();
        } catch (RuntimeException e) {          // окно уже ушло — не страшно
            asking = false;
        }
    }

    // ── жизненный цикл ──
    private final Application.ActivityLifecycleCallbacks callbacks = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityStarted(Activity a) {
            if (started++ == 0) {
                ledger.fgStart(System.currentTimeMillis());
                main.removeCallbacks(tick);
                main.postDelayed(tick, 60_000);
            }
        }
        @Override public void onActivityStopped(Activity a) {
            if (started > 0 && --started == 0) {
                ledger.fgStop(System.currentTimeMillis());
                main.removeCallbacks(tick);
                sendSoon();
            }
        }
        @Override public void onActivityResumed(final Activity a) {
            if (cfg.consent != null) io.execute(AppStat.this::syncConsent);   // окна больше нет (владелец 04.12.2026)
        }
        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityPaused(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
        @Override public void onActivityDestroyed(Activity a) {}
    };

    // ── отправка ──
    void sendSoon() { io.execute(this::sendNow); }

    /** Отправить, если пора (в текущем потоке; из фоновой задачи). */
    void sendNow() {
        long now = System.currentTimeMillis();
        String body = ledger.begin(device(), now);
        if (body.isEmpty()) return;
        int code = 0;
        for (String u : cfg.urls) {
            code = post(u, body);
            if (code != 0 && code < 500 && code != 429) break;
        }
        ledger.result(body, code, System.currentTimeMillis());
    }

    private static int post(String url, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15_000);
            c.setReadTimeout(20_000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setUseCaches(false);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", "appstat/1");
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = c.getOutputStream()) { o.write(b); }
            return c.getResponseCode();
        } catch (Exception e) {
            return 0;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Суточная фоновая задача: есть согласие — стоит, нет — снята. */
    void schedule() {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (!ledger.granted()) { js.cancel(cfg.jobId); return; }
            if (Build.VERSION.SDK_INT >= 24 && js.getPendingJob(cfg.jobId) != null) return;
            JobInfo.Builder b = new JobInfo.Builder(cfg.jobId, new ComponentName(ctx, AppStatJob.class))
                .setPeriodic(24L * 3600_000)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
            if (ctx.checkSelfPermission("android.permission.RECEIVE_BOOT_COMPLETED") == PackageManager.PERMISSION_GRANTED) b.setPersisted(true);
            js.schedule(b.build());
        } catch (RuntimeException e) {
            // нет службы в манифесте или ограничения прошивки — останется отправка при открытии
        }
    }

    // ── устройство ──
    private boolean isRu() {
        String l = Locale.getDefault().getLanguage();
        return "ru".equals(l) || "uk".equals(l) || "be".equals(l) || "kk".equals(l);
    }

    synchronized Ledger.Device device() {
        if (dev != null) return dev;
        Ledger.Device d = new Ledger.Device();
        d.os = Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE;
        String mf = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER, md = Build.MODEL == null ? "" : Build.MODEL;
        d.model = md.toLowerCase(Locale.US).startsWith(mf.toLowerCase(Locale.US)) ? md : (mf + " " + md).trim();
        d.abi = Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "";
        d.form = form();
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            d.ram = (int) Math.round(mi.totalMem / 1073741824.0);
        } catch (RuntimeException ignored) { }
        d.lang = Locale.getDefault().getLanguage();
        d.cc = country();
        d.src = source();
        return dev = d;
    }

    private String form() {
        try {
            UiModeManager ui = (UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE);
            if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) return "tv";
            if (ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return "tv";
        } catch (RuntimeException ignored) { }
        return ctx.getResources().getConfiguration().smallestScreenWidthDp >= 600 ? "tablet" : "phone";
    }

    private String country() { return countryOf(ctx); }

    static String countryOf(Context ctx) {
        String cc = "";
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                cc = tm.getSimCountryIso();
                if (cc == null || cc.length() != 2) cc = tm.getNetworkCountryIso();
            }
        } catch (RuntimeException ignored) { }
        if (cc == null || cc.length() != 2) cc = Locale.getDefault().getCountry();
        cc = cc == null ? "" : cc.toUpperCase(Locale.US);
        return cc.matches("[A-Z]{2}") ? cc : "";
    }

    /** Откуда поставили: Telegram, браузер, наше обновление, магазин, файлы, adb. */
    private String source() {
        String p = null;
        try {
            PackageManager pm = ctx.getPackageManager();
            if (Build.VERSION.SDK_INT >= 30) {
                InstallSourceInfo i = pm.getInstallSourceInfo(ctx.getPackageName());
                p = i.getInitiatingPackageName();
                if (p == null) p = i.getInstallingPackageName();
            } else {
                p = pm.getInstallerPackageName(ctx.getPackageName());
            }
        } catch (Exception ignored) { }
        return sourceOf(p, ctx.getPackageName());
    }

    static String sourceOf(String p, String self) {
        if (p == null || p.isEmpty()) return "";
        String l = p.toLowerCase(Locale.US);
        if (l.contains("telegram") || l.startsWith("org.thunderdog.challegram") || l.startsWith("uk.zjd.cloudtalk") || l.startsWith("uk.zjd.vicetalk")) return "telegram";
        if (l.equals(self) || l.startsWith("uk.zjd.")) return "updater";
        if (l.equals("com.android.vending") || l.startsWith("ru.vk.store") || l.startsWith("com.huawei.appmarket") || l.startsWith("com.xiaomi.market")
            || l.startsWith("com.sec.android.app.samsungapps") || l.startsWith("com.heytap.market") || l.startsWith("com.oppo.market")
            || l.startsWith("org.fdroid") || l.startsWith("com.aurora.store") || l.startsWith("com.rustore")) return "store";
        if (l.equals("com.android.shell")) return "adb";
        if (l.contains("chrome") || l.contains("browser") || l.contains("firefox") || l.startsWith("org.mozilla") || l.startsWith("com.opera")
            || l.startsWith("com.yandex") || l.startsWith("com.microsoft.emmx") || l.startsWith("com.brave") || l.startsWith("com.duckduckgo")
            || l.startsWith("com.kiwibrowser") || l.startsWith("com.vivaldi")) return "browser";
        if (l.contains("documentsui") || l.contains("filemanager") || l.contains("fileexplorer") || l.contains(".files") || l.contains("mtp")) return "files";
        if (l.contains("packageinstaller")) return "";      // сам установщик системы: откуда — неизвестно
        return "other";
    }

    /** Для фоновой задачи: развернуть учёт, если процесс поднят только ради неё (Application.onCreate всё равно звал init). */
    static AppStat forJob(Context c) { return inst; }
}
