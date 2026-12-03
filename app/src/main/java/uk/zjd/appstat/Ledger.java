// Копия общей библиотеки статистики (статистика приложений для панели, очередь 02.12 п.8). Правки — там, сюда копировать.
package uk.zjd.appstat;

import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Учёт без Android: согласие, время на экране по дням (через полночь — делится), очередь законченных дней, сводка, повторы.
 * Хранилище — {@link Kv} (в приложении это SharedPreferences, в тестах — карта). Все методы синхронизированы.
 */
public final class Ledger {
    /** Ключ-значение для состояния. */
    public interface Kv {
        String get(String k, String def);
        void put(String k, String v);
        void apply();
    }

    /** Сведения об устройстве для сводки (пустые строки не уходят). */
    public static final class Device {
        public String os = "", model = "", form = "", abi = "", cc = "", lang = "", src = "";
        public int ram;
    }

    static final int KEEP_DAYS = 31;
    static final long HEARTBEAT_MS = 20L * 3600_000;
    static final long MAX_BACKOFF_MS = 12L * 3600_000;
    static final long SESSION_GAP_MS = 60_000;

    private final Kv kv;
    private final String app, line, plat, ver;
    private final int askAfter;
    private final TimeZone tz;
    private long fgSince;           // на экране с этого момента (0 — нет); только в памяти
    private boolean sending;
    private final SecureRandom rnd = new SecureRandom();

    public Ledger(Kv kv, String app, String line, String plat, String ver, int askAfter, TimeZone tz) {
        this.kv = kv; this.app = app; this.line = line; this.plat = plat; this.ver = ver;
        this.askAfter = Math.max(1, askAfter); this.tz = tz;
    }

    // ── состояние ──
    private long l(String k) { try { return Long.parseLong(kv.get(k, "0")); } catch (NumberFormatException e) { return 0; } }
    private void l(String k, long v) { kv.put(k, Long.toString(v)); }
    private boolean b(String k) { return "1".equals(kv.get(k, "0")); }
    private void b(String k, boolean v) { kv.put(k, v ? "1" : "0"); }

    public synchronized boolean asked() { return b("asked"); }
    public synchronized boolean granted() { return b("granted"); }
    public synchronized boolean country() { return b("country"); }
    public synchronized String id() { return kv.get("id", ""); }
    public synchronized boolean shouldAsk() { return !b("asked") && l("launches") >= askAfter; }

    /** Ответ человека: «да» — новый случайный номер (если не было), «нет» — номер и накопленное стираются. */
    public synchronized void consent(boolean yes, boolean country, long now) {
        b("asked", true); b("granted", yes); b("country", yes && country);
        if (yes) {
            if (kv.get("id", "").isEmpty()) {
                byte[] r = new byte[16];
                rnd.nextBytes(r);
                StringBuilder sb = new StringBuilder();
                for (byte x : r) sb.append(String.format(Locale.US, "%02x", x & 0xff));
                kv.put("id", sb.toString());
                kv.put("first", day(now));
                b("installed", false);
            }
            l("next_try", 0); l("fails", 0);
        } else {
            kv.put("id", ""); kv.put("first", ""); kv.put("pending", ""); b("installed", false); l("last_ok", 0);
        }
        kv.apply();
    }

    /**
     * Привязка к установке пакета: firstInstallTime другой (данные восстановлены из резервной копии на другом устройстве или
     * после переустановки) — это новая установка: новый номер, очередь и сегодняшний день сброшены; ответ о согласии остаётся.
     */
    public synchronized void bind(long firstInstall, long now) {
        String was = kv.get("inst_t", "");
        String cur = Long.toString(firstInstall);
        if (was.equals(cur)) return;
        kv.put("inst_t", cur);
        if (!was.isEmpty() && b("granted")) {
            kv.put("id", "");
            consent(true, b("country"), now);         // новый номер и день согласия
            kv.put("pending", ""); kv.put("cur_d", ""); l("cur_fg", 0); l("cur_n", 0); l("last_ok", 0);
        }
        kv.apply();
    }

    // ── время на экране ──
    /** Приложение вышло на экран (первая видимая Activity). */
    public synchronized void fgStart(long now) {
        if (fgSince != 0) return;
        long lastStop = l("last_stop");
        if (lastStop == 0 || now - lastStop > SESSION_GAP_MS) {   // поворот экрана и переходы между окнами — не новый запуск
            roll(now);
            l("cur_n", Math.min(l("cur_n") + 1, 5000));
            l("launches", l("launches") + 1);
        }
        fgSince = now;
        kv.apply();
    }

    /** Ушло с экрана (последняя видимая Activity остановлена, экран погас). */
    public synchronized void fgStop(long now) {
        if (fgSince == 0) return;
        add(fgSince, now);
        fgSince = 0;
        l("last_stop", now);
        kv.apply();
    }

    /** Записать текущий отрезок, не выходя с экрана (раз в минуту и при смене дня — падение процесса не съест время). */
    public synchronized void checkpoint(long now) {
        if (fgSince != 0 && now > fgSince) {
            add(fgSince, now);
            fgSince = now;
            kv.apply();
        } else {
            roll(now);
        }
    }

    public synchronized boolean onScreen() { return fgSince != 0; }

    private void add(long from, long to) {
        if (to <= from || to - from > 2L * 86400_000) { roll(to); return; }   // часы перевели — не считаем
        while (from < to) {
            long mid = nextMidnight(from), end = Math.min(to, mid);
            roll(from);
            l("cur_fg", Math.min(l("cur_fg") + Math.round((end - from) / 1000.0), 86400));
            from = end;
        }
        roll(to);
    }

    /** Сменился день: законченный уходит в очередь (только при согласии). */
    private void roll(long now) {
        String today = day(now), cur = kv.get("cur_d", "");
        if (today.equals(cur)) return;
        if (!cur.isEmpty() && cur.compareTo(today) < 0 && b("granted") && (l("cur_fg") > 0 || l("cur_n") > 0)) {
            List<long[]> p = pending();
            List<String> ds = pendingDays();
            if (!ds.contains(cur)) { ds.add(cur); p.add(new long[]{l("cur_fg"), l("cur_n")}); }
            savePending(ds, p, now);
        }
        kv.put("cur_d", today); l("cur_fg", 0); l("cur_n", 0);
    }

    // очередь: "2026-12-01:300:3,2026-12-02:0:1"
    private List<String> pendingDays() {
        List<String> out = new ArrayList<>();
        for (String s : kv.get("pending", "").split(",")) if (s.length() >= 10) out.add(s.substring(0, 10));
        return out;
    }
    private List<long[]> pending() {
        List<long[]> out = new ArrayList<>();
        for (String s : kv.get("pending", "").split(",")) {
            String[] a = s.split(":");
            if (a.length == 3) try { out.add(new long[]{Long.parseLong(a[1]), Long.parseLong(a[2])}); } catch (NumberFormatException e) { out.add(new long[]{0, 0}); }
        }
        return out;
    }
    private void savePending(List<String> ds, List<long[]> p, long now) {
        String cut = day(now - KEEP_DAYS * 86400_000L);
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < ds.size() && i < p.size(); i++)
            if (ds.get(i).compareTo(cut) >= 0) rows.add(ds.get(i) + ":" + p.get(i)[0] + ":" + p.get(i)[1]);
        Collections.sort(rows);
        if (rows.size() > KEEP_DAYS) rows = rows.subList(rows.size() - KEEP_DAYS, rows.size());
        kv.put("pending", join(rows));
    }
    public synchronized int pendingCount() { return pendingDays().size(); }

    // ── отправка ──
    /** Пора слать: есть законченные дни, первая сводка не подтверждена или давно не было «жив». */
    public synchronized boolean due(long now) {
        roll(now);
        if (!b("granted") || kv.get("id", "").isEmpty() || sending || now < l("next_try")) return false;
        return !kv.get("pending", "").isEmpty() || !b("installed") || now - l("last_ok") >= HEARTBEAT_MS;
    }

    /** Сводка (JSON) и отметка «шлём» — до {@link #result}. Пустая строка — слать нечего. */
    public synchronized String begin(Device d, long now) {
        if (!due(now)) return "";
        sending = true;
        return report(d, now, false);
    }

    /** Сводка без отметки — показать человеку («что уходит»). */
    public synchronized String sample(Device d, long now) { return b("granted") ? report(d, now, false) : ""; }

    /** Последняя сводка с событием «удалено» (Android сам себе это не пошлёт, но расширения и тесты — могут). */
    synchronized String report(Device d, long now, boolean remove) {
        StringBuilder s = new StringBuilder(512);
        s.append("{\"v\":1");
        str(s, "id", kv.get("id", "")); str(s, "app", app); str(s, "line", line); str(s, "plat", plat); str(s, "ver", ver);
        str(s, "os", d.os); str(s, "model", clean(d.model)); str(s, "form", d.form); if (d.ram > 0) s.append(",\"ram\":").append(d.ram);
        str(s, "abi", d.abi); if (b("country")) str(s, "cc", d.cc); str(s, "lang", d.lang); str(s, "src", d.src);
        s.append(",\"tz\":").append(tz.getOffset(now) / 60000);
        str(s, "first", kv.get("first", ""));
        s.append(",\"days\":[");
        List<String> ds = pendingDays(); List<long[]> p = pending();
        String cut = day(now - KEEP_DAYS * 86400_000L);
        boolean firstDay = true;
        for (int i = 0; i < ds.size() && i < p.size(); i++) {
            if (ds.get(i).compareTo(cut) < 0) continue;     // старше месяца служба всё равно не возьмёт
            if (!firstDay) s.append(',');
            firstDay = false;
            s.append("{\"d\":\"").append(ds.get(i)).append("\",\"fg\":").append(p.get(i)[0]).append(",\"n\":").append(p.get(i)[1]).append('}');
        }
        s.append(']');
        List<String> ev = new ArrayList<>();
        if (!b("installed")) ev.add("{\"t\":\"install\"}");
        if (remove) ev.add("{\"t\":\"remove\"}");
        if (!ev.isEmpty()) s.append(",\"ev\":[").append(join(ev)).append(']');
        return s.append('}').toString();
    }

    /** Ответ сервера (0 — сеть не ответила). 204/200 и 400 (мусор, повторять нельзя) — очередь из сводки снимается. */
    public synchronized void result(String sentJson, int code, long now) {
        sending = false;
        if (code == 204 || code == 200 || code == 400) {
            List<String> ds = pendingDays(); List<long[]> p = pending();
            List<String> keepD = new ArrayList<>(); List<long[]> keepP = new ArrayList<>();
            for (int i = 0; i < ds.size() && i < p.size(); i++)
                if (!sentJson.contains("\"d\":\"" + ds.get(i) + "\"")) { keepD.add(ds.get(i)); keepP.add(p.get(i)); }
            savePending(keepD, keepP, now);
            b("installed", true); l("last_ok", now); l("next_try", 0); l("fails", 0);
        } else {
            long fails = l("fails") + 1;
            long back = (long) Math.min(MAX_BACKOFF_MS, 15L * 60_000 * Math.pow(2, fails - 1));
            back += (long) (rnd.nextDouble() * back / 4);
            l("fails", fails); l("next_try", now + back);
        }
        kv.apply();
    }

    public synchronized long nextTry() { return l("next_try"); }

    // ── помощники ──
    String day(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(tz);
        return f.format(new Date(ms));
    }
    long nextMidnight(long ms) {
        Calendar c = Calendar.getInstance(tz, Locale.US);
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_MONTH, 1);
        return c.getTimeInMillis();
    }
    public synchronized long curFg() { return l("cur_fg"); }
    public synchronized String curDay() { return kv.get("cur_d", ""); }

    private static void str(StringBuilder s, String k, String v) {
        if (v == null || v.isEmpty()) return;
        s.append(",\"").append(k).append("\":\"");
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '"' || c == '\\') s.append('\\').append(c);
            else if (c < 0x20) s.append(String.format(Locale.US, "\\u%04x", (int) c));
            else s.append(c);
        }
        s.append('"');
    }

    /** Модель: только символы, которые принимает служба, не длиннее 64. */
    static String clean(String v) {
        if (v == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length() && b.length() < 64; i++) {
            char c = v.charAt(i);
            if (Character.isLetterOrDigit(c) || " .,-_()+/#".indexOf(c) >= 0) b.append(c);
        }
        return b.toString().trim().replaceAll("\\s+", " ");
    }

    private static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) { if (b.length() > 0) b.append(','); b.append(s); }
        return b.toString();
    }
}
