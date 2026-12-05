package family.budget.app.data

import android.content.Context
import family.budget.app.sync.CloudConfig
import org.json.JSONObject

/**
 * Личные предустановки, зашитые в собственную сборку: файл assets/preset.json вида
 * {"state": {...}, "aiKey": "...", "cloud": {"apiKey", "projectId", "email", "password"}}. В репозитории файла нет — без него приложение стартует пустым.
 */
class Preset private constructor(private val json: JSONObject) {
    val state: AppState? get() = json.optJSONObject("state")?.let(Json::state)
    val aiKey: String? get() = json.optString("aiKey").takeIf { it.isNotBlank() }

    /** Проект Firebase для синхронизации и, если задан, готовый семейный аккаунт. */
    val cloud: CloudConfig? get() = json.optJSONObject("cloud")?.let { o ->
        val apiKey = o.optString("apiKey")
        val projectId = o.optString("projectId")
        if (apiKey.isBlank() || projectId.isBlank()) null
        else CloudConfig(apiKey, projectId, o.optString("email").takeIf { it.isNotBlank() }, o.optString("password").takeIf { it.isNotBlank() })
    }

    companion object {
        const val FILE = "preset.json"

        fun load(context: Context): Preset? = runCatching {
            if (FILE !in context.assets.list("").orEmpty()) return null
            Preset(JSONObject(context.assets.open(FILE).use { it.readBytes().toString(Charsets.UTF_8) }))
        }.getOrNull()
    }
}
