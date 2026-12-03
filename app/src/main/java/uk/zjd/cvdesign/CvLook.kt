// Из набора дизайна (набора дизайна, android/view/CvFf7Views.kt, коммит fe56be4) — только перечисление вида экрана,
// которое нужно CvXmasViews; сам CvFf7Views в Cloud Pass не подключён (у KeePassDX свои стили тем).
package uk.zjd.cvdesign

/** Вид экранов: обычная тема приложения, «Классика RPG» или одна из тем Vice. */
enum class CvLook { PLAIN, FF7, VICE_NIGHT, VICE_DAY;

    val isVice: Boolean get() = this == VICE_NIGHT || this == VICE_DAY

    companion object {
        /** Вид для темы: look = { CvLook.of(CvHostTheme.resolve("vpn", своя тема)) }. */
        fun of(t: CvTheme): CvLook = when (t) {
            CvTheme.FF7 -> FF7
            CvTheme.VICE_NIGHT -> VICE_NIGHT
            CvTheme.VICE_DAY -> VICE_DAY
            else -> PLAIN
        }
    }
}
