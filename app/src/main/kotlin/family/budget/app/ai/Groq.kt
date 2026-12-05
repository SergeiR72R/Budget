package family.budget.app.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Запросы к Groq (совместим с OpenAI API). */
object Groq {
    const val ENDPOINT = "https://api.groq.com/openai/v1/chat/completions"
    const val MODEL = "openai/gpt-oss-120b"

    fun requestBody(prompt: String): String = JSONObject()
        .put("model", MODEL)
        .put("temperature", 0.2)
        .put("max_completion_tokens", 4000)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        .toString()

    fun content(response: String): String =
        JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")

    fun ask(key: String, prompt: String): String {
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20_000
            connection.readTimeout = 90_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(requestBody(prompt).toByteArray()) }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException(
                    when (code) {
                        401, 403 -> "Groq не принял ключ — проверьте его"
                        429 -> "Groq временно ограничил запросы — попробуйте через минуту"
                        else -> "Ошибка Groq (код $code)"
                    },
                )
            }
            return content(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally {
            connection.disconnect()
        }
    }
}

class GroqAi(context: Context) : Ai {
    private val secrets = SecretStore(context)
    override val hasKey: Boolean get() = secrets.present
    override fun setKey(key: String?) = secrets.put(key?.trim())
    override fun ask(prompt: String): String {
        val key = secrets.get() ?: throw IOException("Ключ не читается — введите его заново")
        return Groq.ask(key, prompt)
    }
}
