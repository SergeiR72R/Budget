package family.budget.app.sync

import family.budget.app.data.AppState
import family.budget.app.data.Json
import family.budget.app.data.Repository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class SyncStatus(
    val available: Boolean = false,
    val account: String? = null,
    val lastSyncMillis: Long = 0,
    val error: String? = null,
    val busy: Boolean = false,
)

/**
 * Синхронизация двух телефонов через общий документ в облаке.
 *
 * Телефон помнит состояние, на котором он последний раз сошёлся с облаком (base). При каждой синхронизации:
 * если в облаке новая версия — сливаем её с местными изменениями ([Merge]); если после этого здесь есть
 * что-то, чего нет в облаке, — записываем. Запись проходит, только если облако не изменилось за это время,
 * поэтому телефоны не затирают изменения друг друга.
 */
class SyncEngine(
    private val repository: Repository,
    private val cloud: Cloud,
    dir: File,
    /** Предустановки: общее начальное состояние обоих телефонов до первой синхронизации. */
    private val preset: () -> AppState? = { null },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val baseFile = File(dir, "sync-base.json")
    private val metaFile = File(dir, "sync-meta.json")
    private var meta: JSONObject = runCatching { JSONObject(metaFile.readText()) }.getOrElse { JSONObject() }

    private val _status = MutableStateFlow(SyncStatus(cloud.available, cloud.account, meta.optLong(LAST_SYNC)))
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    /** Постоянный случайный идентификатор этого телефона. */
    val device: String = meta.optString(DEVICE).ifEmpty {
        UUID.randomUUID().toString().also { saveMeta { put(DEVICE, it) } }
    }

    /** Пользователь сам вышел из семейного аккаунта: автоматически обратно не входим. */
    val signedOut: Boolean get() = meta.optBoolean(SIGNED_OUT)

    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sync").apply { isDaemon = true } }
    private var scheduled: ScheduledFuture<*>? = null

    /** Войти в семейный аккаунт (или создать его) и сразу синхронизироваться. Бросает [CloudException] с понятным текстом. */
    @Synchronized
    fun connect(email: String, password: String) {
        if (cloud.account != email.trim()) {
            cloud.signIn(email.trim(), password)
            // Другой аккаунт — другая семья: прежняя точка схождения к нему не относится.
            baseFile.delete()
            saveMeta { remove(VERSION); remove(REV) }
        }
        saveMeta { remove(SIGNED_OUT) }
        _status.value = _status.value.copy(account = cloud.account, error = null)
        sync()
    }

    /** Готовый семейный аккаунт из предустановок: входим сами, если пользователь не вышел из него нарочно. */
    fun connectPreset(email: String?, password: String?) {
        if (!cloud.available || cloud.account != null || signedOut || email == null || password == null) return
        try {
            connect(email, password)
        } catch (e: Exception) {
            _status.value = _status.value.copy(error = (e as? CloudException)?.message ?: "Нет связи с облаком")
        }
    }

    @Synchronized
    fun disconnect() {
        cloud.signOut()
        baseFile.delete()
        saveMeta { remove(VERSION); remove(REV); put(SIGNED_OUT, true) }
        _status.value = SyncStatus(cloud.available, null)
    }

    /** Синхронизация в фоне через [delayMillis]; повторные просьбы за это время сливаются в одну. */
    @Synchronized
    fun request(delayMillis: Long = 2_000, onlyIfChanged: Boolean = false) {
        if (!cloud.available || cloud.account == null) return
        scheduled?.cancel(false)
        scheduled = executor.schedule({ runCatching { sync(onlyIfChanged) } }, delayMillis, TimeUnit.MILLISECONDS)
    }

    /**
     * Сойтись с облаком. [onlyIfChanged] — не ходить в сеть, если на телефоне ничего не менялось.
     * Возвращает true, если после вызова телефон и облако совпадают.
     */
    @Synchronized
    fun sync(onlyIfChanged: Boolean = false): Boolean {
        if (!cloud.available || cloud.account == null) return false
        if (onlyIfChanged && meta.has(VERSION) && encode(repository.state.value) == baseJson()) return true
        _status.value = _status.value.copy(busy = true)
        return try {
            val done = converge()
            saveMeta { put(LAST_SYNC, now()) }
            _status.value = SyncStatus(true, cloud.account, meta.optLong(LAST_SYNC), if (done) null else "Телефоны меняют данные одновременно — повторим чуть позже")
            done
        } catch (e: Exception) {
            val text = (e as? CloudException)?.message ?: "Нет связи с облаком"
            _status.value = _status.value.copy(busy = false, error = text, account = cloud.account)
            false
        }
    }

    private fun converge(): Boolean {
        repeat(ATTEMPTS) {
            var doc = cloud.head()
            if (doc != null && !sameVersion(doc.version, meta.optString(VERSION))) {
                val full = cloud.fetch() ?: return@repeat
                val remote = Json.state(JSONObject(full.json ?: return@repeat))
                val first = !meta.has(VERSION)
                val base = base()
                repository.update { local ->
                    // Только что установленное приложение без своих данных просто берёт семейный бюджет.
                    if (first && local.isEmpty) remote else Merge.merge(base, local, remote)
                }
                saveBase(encode(remote), full)
                doc = full
            }
            val local = repository.state.value
            val json = encode(local)
            if (doc != null && json == baseJson()) return true
            val rev = (doc?.rev ?: 0) + 1
            val version = cloud.push(doc, rev, json, device) ?: return@repeat
            saveBase(json, CloudDoc(rev, version))
            if (repository.state.value == local) return true
        }
        return false
    }

    /** Версия — время записи; сервер может по-разному писать доли секунды, поэтому сравниваем как моменты времени. */
    private fun sameVersion(a: String, b: String): Boolean =
        a == b || runCatching { Instant.parse(a) == Instant.parse(b) }.getOrDefault(false)

    private fun encode(state: AppState): String = Json.state(state).toString()

    private fun baseJson(): String? = runCatching { baseFile.readText() }.getOrNull()

    private fun base(): AppState = baseJson()?.let { runCatching { Json.state(JSONObject(it)) }.getOrNull() }
        ?: runCatching(preset).getOrNull() ?: AppState()

    private fun saveBase(json: String, doc: CloudDoc) {
        val tmp = File(baseFile.parentFile, baseFile.name + ".tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(baseFile)) { baseFile.writeText(json); tmp.delete() }
        saveMeta { put(VERSION, doc.version); put(REV, doc.rev) }
    }

    private fun saveMeta(change: JSONObject.() -> Unit) {
        meta.change()
        runCatching { metaFile.writeText(meta.toString()) }
    }

    private companion object {
        const val ATTEMPTS = 4
        const val DEVICE = "device"
        const val VERSION = "version"
        const val REV = "rev"
        const val LAST_SYNC = "lastSync"
        const val SIGNED_OUT = "signedOut"
    }
}
