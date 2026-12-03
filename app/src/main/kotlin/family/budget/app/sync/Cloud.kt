package family.budget.app.sync

import java.io.IOException

/** Ошибка облака с текстом, который можно показать пользователю. */
class CloudException(message: String) : IOException(message)

/**
 * Копия бюджета в облаке. [version] меняется при каждой записи и служит защитой от затирания чужих изменений;
 * [json] пуст, если запрашивали только номер версии.
 */
data class CloudDoc(val rev: Long, val version: String, val json: String? = null)

/** Общее семейное хранилище: один документ с состоянием бюджета на семейный аккаунт. */
interface Cloud {
    /** В сборке есть настройки облака. */
    val available: Boolean

    /** Почта семейного аккаунта, под которым выполнен вход, или null. */
    val account: String?

    /** Войти; если такого аккаунта ещё нет — создать его. */
    fun signIn(email: String, password: String)
    fun signOut()

    /** Только номер версии — дешёвая проверка, не появилось ли что-то новое. null — документа ещё нет. */
    fun head(): CloudDoc?
    fun fetch(): CloudDoc?

    /**
     * Записать состояние, если с момента [previous] документ никто не менял (null — документа быть не должно).
     * Возвращает новую версию или null, когда другой телефон успел записать раньше.
     */
    fun push(previous: CloudDoc?, rev: Long, json: String, device: String): String?
}
