// Значок программы на рабочем столе = тема человека (правило владельца 03.12.2026: праздник — новогодние темы на выбор,
// значок следует теме, сборка одна). Только android.* — подходит и View, и Compose на Android.
//
// В манифесте 2 или 4 activity-alias запуска (Cloud обычный / праздничный, Vice обычный / праздничный — сколько линий
// у программы) с одним targetActivity; MAIN/LAUNCHER — только у них, у самой Activity его нет. android:enabled="true" —
// у одного (обычный ярлык линии этой сборки), у остальных "false". Манифест — XMAS.md, «Android: ярлык запуска».
// Помощник включает ровно один ярлык — нужного набора — и только когда программа ушла в фон: все экраны остановлены и
// прошло 2 с. Если выключить ярлык, с которого запущена видимая задача, Android её закрывает (известная ловушка; так же
// сделано в кошельке — AppIconService.applyPending, и в мессенджере — ff61803).
//
//   // Application.onCreate(), после CvSeason.load(...) и загрузки темы:
//   CvLauncherIcon.install(this, mapOf(
//       "cloud" to "uk.zjd.app.LauncherCloud", "cloud-xmas" to "uk.zjd.app.LauncherCloudXmas",
//       "vice" to "uk.zjd.app.LauncherVice", "vice-xmas" to "uk.zjd.app.LauncherViceXmas",
//   )) { CvSeason.iconSet(prefs.theme) }          // программа одной линии: { CvIconSet.of("cloud", CvSeason.chosen()) }
//
// Имена ярлыков — полные, как в собранном манифесте (namespace + имя; namespace может отличаться от applicationId);
// имя с точкой в начале (".LauncherCloudXmas") помощник сам ищет среди Activity пакета по окончанию.
// Больше ничего вызывать не нужно: нужный набор считается в момент ухода в фон. Подсказка в настройках —
// CvLauncherIcon.pending(ctx): «значок сменится, когда вы выйдете из программы».
// Каждое состояние ставится так, чтобы совпадающее с манифестом осталось DEFAULT: тогда APK другой линии, поставленный
// поверх (Vice поверх Cloud), берёт свои значения из манифеста, а не «вечные» включения прошлой сборки.
package uk.zjd.cvdesign

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log

object CvLauncherIcon {
    /** Пауза после ухода в фон: короткий уход (системное окно, ввод PIN, поворот) не в счёт; дольше нельзя — через
     *  ~10 с Android замораживает процесс в фоне. */
    @Volatile
    var delayMs: Long = 2_000

    /** Последняя ошибка переключения (для журнала программы); null — всё прошло. */
    @Volatile
    var lastError: Throwable? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private var app: Application? = null
    private var names: Map<String, String> = emptyMap()
    private var want: () -> CvIconSet = { CvIconSet.CLOUD }
    private var resolved: Map<String, ComponentName>? = null
    private var started = 0
    private var installed = false
    private val task = Runnable { if (started == 0) app?.let { runCatching { applyNow(it) } } }

    /**
     * [aliases] — ключ набора ("cloud", "cloud-xmas", "vice", "vice-xmas") → имя activity-alias; можно 2 (одна линия) или 4.
     * [want] — какой набор нужен сейчас (обычно CvSeason.iconSet(тема)). Звать в Application.onCreate — до первого экрана.
     */
    fun install(app: Application, aliases: Map<String, String>, want: () -> CvIconSet) {
        this.app = app
        this.names = aliases
        this.want = want
        resolved = null
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) {
                started++
                main.removeCallbacks(task)
            }

            override fun onActivityStopped(a: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0 && !a.isChangingConfigurations) {
                    main.removeCallbacks(task)
                    main.postDelayed(task, delayMs)
                }
            }

            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** Ключ набора, ярлык которого сейчас включён (первый включённый); null — ни один из известных. */
    fun current(ctx: Context): String? {
        val pm = ctx.packageManager
        return components(ctx).entries.firstOrNull { effective(pm, it.value) }?.key
    }

    /** Ключ набора, который должен быть включён (с учётом того, какие ярлыки есть у программы). */
    fun target(ctx: Context): String? = CvIconSet.pick(components(ctx).mapValues { it.key }, want())

    /** Ярлык ещё не тот, что нужен: сменится, когда программа уйдёт в фон. */
    fun pending(ctx: Context): Boolean {
        val pm = ctx.packageManager
        val t = target(ctx) ?: return false
        return components(ctx).any { (k, cn) -> effective(pm, cn) != (k == t) }
    }

    /**
     * Включить ярлык нужного набора сейчас; true — что-то поменяли. Из видимой программы НЕ вызывать: Android закроет
     * задачу, запущенную с выключаемого ярлыка. Сам помощник зовёт это в фоне.
     */
    fun applyNow(ctx: Context): Boolean {
        val pm = ctx.packageManager
        val comps = components(ctx)
        val t = target(ctx) ?: return false
        if (comps.all { (k, cn) -> effective(pm, cn) == (k == t) }) return false
        return try {
            // сначала включить нужный, потом выключить остальные — ярлык запуска есть всегда
            put(pm, comps.getValue(t), true)
            for ((k, cn) in comps) if (k != t) put(pm, cn, false)
            lastError = null
            true
        } catch (e: Exception) {
            lastError = e
            Log.w("CvLauncherIcon", "ярлык $t: ${e.message}")
            false
        }
    }

    private fun put(pm: PackageManager, cn: ComponentName, on: Boolean) {
        val state = when {
            on == manifestEnabled(pm, cn) -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            on -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        if (pm.getComponentEnabledSetting(cn) != state) pm.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
    }

    /** Включён ли ярлык сейчас (с учётом смены из программы). */
    private fun effective(pm: PackageManager, cn: ComponentName): Boolean = when (pm.getComponentEnabledSetting(cn)) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestEnabled(pm, cn)
        else -> false
    }

    /** android:enabled из манифеста этой сборки (ActivityInfo.enabled — значение манифеста, без смены из программы). */
    @Suppress("DEPRECATION")
    private fun manifestEnabled(pm: PackageManager, cn: ComponentName): Boolean = try {
        val flags = if (Build.VERSION.SDK_INT >= 24) PackageManager.MATCH_DISABLED_COMPONENTS else PackageManager.GET_DISABLED_COMPONENTS
        pm.getActivityInfo(cn, flags).enabled
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** Ключ → ComponentName; ярлыков, которых нет в манифесте, в ответе нет. */
    @Suppress("DEPRECATION")
    private fun components(ctx: Context): Map<String, ComponentName> {
        resolved?.let { return it }
        val pm = ctx.packageManager
        val pkg = ctx.packageName
        val all: List<String> by lazy {
            val flags = PackageManager.GET_ACTIVITIES or
                (if (Build.VERSION.SDK_INT >= 24) PackageManager.MATCH_DISABLED_COMPONENTS else PackageManager.GET_DISABLED_COMPONENTS)
            runCatching { pm.getPackageInfo(pkg, flags).activities?.map { it.name } }.getOrNull().orEmpty()
        }
        val out = LinkedHashMap<String, ComponentName>()
        for ((key, name) in names) {
            val full = if (name.startsWith(".")) all.firstOrNull { it.endsWith(name) } ?: continue else name
            val cn = ComponentName(pkg, full)
            val exists = runCatching {
                pm.getActivityInfo(cn, if (Build.VERSION.SDK_INT >= 24) PackageManager.MATCH_DISABLED_COMPONENTS else PackageManager.GET_DISABLED_COMPONENTS)
            }.isSuccess
            if (exists) out[key] = cn else Log.w("CvLauncherIcon", "нет ярлыка $full в манифесте")
        }
        resolved = out
        return out
    }
}
