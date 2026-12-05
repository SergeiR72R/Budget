package family.budget.app.sync

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Настройки проекта Firebase и, по желанию, готовый семейный аккаунт (из личных предустановок). */
data class CloudConfig(val apiKey: String, val projectId: String, val email: String? = null, val password: String? = null)

/** Где телефон хранит вход в семейный аккаунт (в приложении — зашифрованное хранилище). */
interface SessionStore {
    fun load(): String?
    fun save(value: String?)
}

/**
 * Облако на Firebase без SDK: вход по почте и паролю (Identity Toolkit) и один документ Firestore
 * families/{uid}. Состояние лежит в нём сжатым; правила базы пускают к документу только его владельца.
 */
class FirebaseCloud(
    private val config: CloudConfig?,
    private val sessions: SessionStore,
    private val http: (method: String, url: String, body: String?, headers: Map<String, String>) -> Pair<Int, String> = ::request,
    private val now: () -> Long = System::currentTimeMillis,
) : Cloud {
    private var session: JSONObject? = sessions.load()?.let { runCatching { JSONObject(it) }.getOrNull() }
    private var token: String? = null
    private var tokenExpires = 0L

    override val available: Boolean get() = config != null
    override val account: String? get() = session?.optString("email")?.takeIf { it.isNotEmpty() }

    override fun signIn(email: String, password: String) {
        val body = JSONObject().put("email", email).put("password", password).put("returnSecureToken", true).toString()
        var (code, text) = auth("accounts:signInWithPassword", body)
        if (code !in 200..299 && errorCode(text) in setOf("EMAIL_NOT_FOUND", "INVALID_LOGIN_CREDENTIALS", "INVALID_PASSWORD")) {
            // Такого аккаунта может ещё не быть — пробуем создать. Если почта занята, значит, пароль неверный.
            val created = auth("accounts:signUp", body)
            if (created.first in 200..299 || errorCode(created.second) != "EMAIL_EXISTS") { code = created.first; text = created.second }
        }
        if (code !in 200..299) throw CloudException(authMessage(errorCode(text)))
        val answer = JSONObject(text)
        token = answer.getString("idToken")
        tokenExpires = now() + answer.optLong("expiresIn", 3600) * 1000
        session = JSONObject().put("email", email).put("uid", answer.getString("localId")).put("refresh", answer.getString("refreshToken"))
        sessions.save(session.toString())
    }

    override fun signOut() {
        session = null
        token = null
        sessions.save(null)
    }

    override fun head(): CloudDoc? = read("?mask.fieldPaths=rev")
    override fun fetch(): CloudDoc? = read("")

    private fun read(query: String): CloudDoc? {
        val (code, text) = http("GET", documentUrl() + query, null, bearer())
        if (code == 404) return null
        check(code, text)
        val doc = JSONObject(text)
        val fields = doc.optJSONObject("fields") ?: JSONObject()
        val data = fields.optJSONObject("data")?.optString("bytesValue")?.takeIf { it.isNotEmpty() }
        return CloudDoc(
            rev = fields.optJSONObject("rev")?.optString("integerValue")?.toLongOrNull() ?: 0,
            version = doc.optString("updateTime"),
            json = data?.let(::unpack),
        )
    }

    override fun push(previous: CloudDoc?, rev: Long, json: String, device: String): String? {
        val config = config ?: throw CloudException(NOT_CONFIGURED)
        val fields = JSONObject()
            .put("rev", JSONObject().put("integerValue", rev.toString()))
            .put("device", JSONObject().put("stringValue", device))
            .put("format", JSONObject().put("integerValue", "1"))
            .put("data", JSONObject().put("bytesValue", pack(json)))
        val write = JSONObject()
            .put("update", JSONObject().put("name", documentName()).put("fields", fields))
            // Запись пройдёт, только если документ не менялся с прошлого чтения.
            .put("currentDocument", if (previous == null) JSONObject().put("exists", false) else JSONObject().put("updateTime", previous.version))
        val url = "https://firestore.googleapis.com/v1/projects/${config.projectId}/databases/(default)/documents:commit"
        val (code, text) = http("POST", url, JSONObject().put("writes", JSONArray().put(write)).toString(), bearer())
        if (code == 409 || code == 404 || (code == 400 && status(text) in setOf("FAILED_PRECONDITION", "ABORTED"))) return null
        check(code, text)
        val answer = JSONObject(text)
        return answer.optJSONArray("writeResults")?.optJSONObject(0)?.optString("updateTime")?.takeIf { it.isNotEmpty() }
            ?: answer.optString("commitTime")
    }

    private fun documentName(): String {
        val config = config ?: throw CloudException(NOT_CONFIGURED)
        val uid = session?.optString("uid")?.takeIf { it.isNotEmpty() } ?: throw CloudException(NOT_SIGNED_IN)
        return "projects/${config.projectId}/databases/(default)/documents/families/$uid"
    }

    private fun documentUrl(): String = "https://firestore.googleapis.com/v1/" + documentName()

    private fun bearer(): Map<String, String> = mapOf("Authorization" to "Bearer " + idToken())

    /** Токен доступа живёт час; обновляем его заранее по долгоживущему токену входа. */
    private fun idToken(): String {
        token?.let { if (now() < tokenExpires - 60_000) return it }
        val config = config ?: throw CloudException(NOT_CONFIGURED)
        val refresh = session?.optString("refresh")?.takeIf { it.isNotEmpty() } ?: throw CloudException(NOT_SIGNED_IN)
        val (code, text) = http(
            "POST", "https://securetoken.googleapis.com/v1/token?key=${config.apiKey}",
            "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refresh, "UTF-8"),
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
        )
        if (code in 400..499) throw CloudException("Вход в семейный аккаунт устарел — войдите заново в настройках")
        if (code !in 200..299) throw CloudException("Облако временно недоступно (код $code)")
        val answer = JSONObject(text)
        tokenExpires = now() + answer.optLong("expires_in", 3600) * 1000
        return answer.getString("id_token").also { token = it }
    }

    private fun auth(method: String, body: String): Pair<Int, String> {
        val config = config ?: throw CloudException(NOT_CONFIGURED)
        return http("POST", "https://identitytoolkit.googleapis.com/v1/$method?key=${config.apiKey}", body, mapOf("Content-Type" to "application/json"))
    }

    private fun check(code: Int, text: String) {
        if (code in 200..299) return
        throw CloudException(
            when {
                code == 403 -> "База Firebase не пускает: проверьте правила доступа (Firestore → Rules)"
                code == 401 -> "Вход в семейный аккаунт устарел — войдите заново в настройках"
                code == 429 -> "Слишком много запросов к облаку — попробуйте позже"
                else -> "Ошибка облака (код $code)"
            },
        )
    }

    companion object {
        private const val NOT_CONFIGURED = "Синхронизация не настроена в этой сборке"
        private const val NOT_SIGNED_IN = "Сначала войдите в семейный аккаунт"

        fun errorCode(text: String): String = runCatching {
            JSONObject(text).getJSONObject("error").optString("message").substringBefore(' ').substringBefore(':')
        }.getOrDefault("")

        private fun status(text: String): String = runCatching { JSONObject(text).getJSONObject("error").optString("status") }.getOrDefault("")

        fun authMessage(code: String): String = when (code) {
            "EMAIL_EXISTS", "INVALID_PASSWORD", "INVALID_LOGIN_CREDENTIALS" -> "Неверный пароль семейного аккаунта"
            "INVALID_EMAIL", "MISSING_EMAIL" -> "Проверьте адрес почты"
            "WEAK_PASSWORD", "MISSING_PASSWORD" -> "Пароль должен быть не короче 6 символов"
            "OPERATION_NOT_ALLOWED", "PASSWORD_LOGIN_DISABLED" -> "В Firebase не включён вход по почте и паролю (Authentication → Sign-in method)"
            "USER_DISABLED" -> "Семейный аккаунт отключён в Firebase"
            "TOO_MANY_ATTEMPTS_TRY_LATER" -> "Слишком много попыток — попробуйте позже"
            else -> "Не получилось войти в семейный аккаунт" + if (code.isNotEmpty()) " ($code)" else ""
        }

        /** Сжатие: журнал за годы должен помещаться в один документ (предел Firestore — 1 МБ). */
        fun pack(json: String): String {
            val bytes = ByteArrayOutputStream()
            GZIPOutputStream(bytes).use { it.write(json.toByteArray()) }
            return Base64.getEncoder().encodeToString(bytes.toByteArray())
        }

        fun unpack(data: String): String =
            GZIPInputStream(Base64.getDecoder().decode(data).inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }

        fun request(method: String, url: String, body: String?, headers: Map<String, String>): Pair<Int, String> {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
                if (body != null) {
                    connection.doOutput = true
                    if ("Content-Type" !in headers) connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                return code to (stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "")
            } finally {
                connection.disconnect()
            }
        }
    }
}
