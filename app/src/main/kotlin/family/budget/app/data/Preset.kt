package family.budget.app.data

import android.content.Context
import org.json.JSONObject

/**
 * Личные предустановки, зашитые в собственную сборку: файл assets/preset.json вида
 * {"state": {...}, "aiKey": "..."}. В репозитории файла нет — без него приложение стартует пустым.
 */
class Preset private constructor(private val json: JSONObject) {
    val state: AppState? get() = json.optJSONObject("state")?.let(Json::state)
    val aiKey: String? get() = json.optString("aiKey").takeIf { it.isNotBlank() }

    companion object {
        const val FILE = "preset.json"

        fun load(context: Context): Preset? = runCatching {
            if (FILE !in context.assets.list("").orEmpty()) return null
            Preset(JSONObject(context.assets.open(FILE).use { it.readBytes().toString(Charsets.UTF_8) }))
        }.getOrNull()
    }
}
