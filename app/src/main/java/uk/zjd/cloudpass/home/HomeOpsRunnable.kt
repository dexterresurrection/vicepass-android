package uk.zjd.cloudpass.home

import android.content.Context
import android.os.Bundle
import com.kunzisoft.keepass.database.ContextualDatabase
import com.kunzisoft.keepass.database.DatabaseTaskProvider.Companion.startDatabaseService
import com.kunzisoft.keepass.database.action.node.ActionNodeDatabaseRunnable
import com.kunzisoft.keepass.database.action.node.ActionNodesValues
import com.kunzisoft.keepass.database.action.node.AfterActionNodesFinish
import com.kunzisoft.keepass.database.element.EntryId
import com.kunzisoft.keepass.hardware.HardwareKey
import com.kunzisoft.keepass.model.EntryInfo
import com.kunzisoft.keepass.services.DatabaseTaskNotificationService
import java.util.UUID

/**
 * Действия простого режима в службе базы (одно сохранение на всё — и одна отправка в облако):
 *  add   — записи в корень, каждая — в начало своего списка (пароль, токен по QR, перенос из Google Authenticator);
 *  order — порядок вкладки после перетаскивания.
 */
class HomeOpsRunnable(
    context: Context,
    database: ContextualDatabase,
    private val op: String,
    private val entries: List<EntryInfo>,
    private val tab: String,
    private val ids: List<String>,
    save: Boolean,
    afterActionNodesFinish: AfterActionNodesFinish?,
    challengeResponseRetriever: (HardwareKey, ByteArray?) -> ByteArray,
) : ActionNodeDatabaseRunnable(context, database, afterActionNodesFinish, save, challengeResponseRetriever) {

    private val created = mutableListOf<EntryId>()
    private val createdEntries = mutableListOf<com.kunzisoft.keepass.database.element.Entry>()

    override fun nodeAction() {
        when (op) {
            OP_ADD -> {
                val root = database.rootGroup ?: throw IllegalStateException("база не открыта")
                // последний в списке ставится первым, чтобы порядок списка сохранился сверху вниз
                for (info in entries.asReversed()) {
                    val entry = database.createEntry(info) ?: continue
                    entry.touch(modified = true, touchParents = false)
                    database.addEntryTo(entry, root)
                    created += entry.nodeId
                    createdEntries += entry
                    val tabs = mutableListOf<Tab>()
                    val hasOtp = info.customFields.any { it.name == uk.zjd.cloudpass.otp.Tokens.OTP_FIELD }
                    if (info.password.isNotEmpty() || !hasOtp) tabs += Tab.PASSWORDS
                    if (hasOtp) tabs += Tab.TOKENS
                    HomeData.putFirst(database, entry.nodeId.id, tabs)
                }
                root.touch(modified = true, touchParents = false)
            }
            OP_ORDER -> {
                val t = Tab.values().firstOrNull { it.key == tab } ?: return
                HomeData.saveOrder(database, t, ids.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() })
            }
        }
    }

    override fun nodeFinish(): ActionNodesValues {
        if (!result.isSuccess) { // не сохранилось — убрать из открытой базы, чтобы не пропали молча при закрытии
            createdEntries.forEach { e -> e.parent?.let { database.removeEntryFrom(e, it) } }
            created.clear()
        }
        return ActionNodesValues(newEntriesIds = created)
    }

    companion object {
        const val ACTION = "ACTION_CP_HOME_TASK"
        const val OP_ADD = "add"
        const val OP_ORDER = "order"
        const val KEY_OP = "CP_OP"
        const val KEY_ENTRIES = "CP_ENTRIES"
        const val KEY_TAB = "CP_TAB"
        const val KEY_IDS = "CP_IDS"

        fun add(context: Context, entries: List<EntryInfo>) {
            context.applicationContext.startDatabaseService(Bundle().apply {
                putString(KEY_OP, OP_ADD)
                putParcelableArrayList(KEY_ENTRIES, ArrayList(entries))
                putBoolean(DatabaseTaskNotificationService.SAVE_DATABASE_KEY, true)
            }, ACTION)
        }

        fun order(context: Context, tab: Tab, ids: List<UUID>) {
            context.applicationContext.startDatabaseService(Bundle().apply {
                putString(KEY_OP, OP_ORDER)
                putString(KEY_TAB, tab.key)
                putStringArrayList(KEY_IDS, ArrayList(ids.map { it.toString() }))
                putBoolean(DatabaseTaskNotificationService.SAVE_DATABASE_KEY, true)
            }, ACTION)
        }
    }
}
