// Копия общей библиотеки статистики (статистика приложений для панели, очередь 02.12 п.8). Правки — там, сюда копировать.
package uk.zjd.appstat;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Раз в сутки: отправить сводку («жив» и законченные дни), даже если приложение не открывали. */
public final class AppStatJob extends JobService {
    @Override public boolean onStartJob(final JobParameters params) {
        final AppStat s = AppStat.forJob(this);
        if (s == null) return false;
        new Thread(() -> {
            try { s.syncConsent(); s.ledger.checkpoint(System.currentTimeMillis()); s.sendNow(); }
            finally { jobFinished(params, false); }
        }, "appstat-job").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return true; }
}
