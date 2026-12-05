package family.budget.app

import android.app.Application
import family.budget.app.ai.SecretStore
import family.budget.app.data.Preset
import family.budget.app.data.Repository
import family.budget.app.sync.FirebaseCloud
import family.budget.app.sync.SessionStore
import family.budget.app.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File

class BudgetApp : Application() {
    val preset: Preset? by lazy { Preset.load(this) }
    val repository: Repository by lazy { Repository(File(filesDir, "state.json"), preset = { preset?.state }) }

    /** Синхронизация с телефоном второго члена семьи; без настроек облака в сборке просто ничего не делает. */
    val sync: SyncEngine by lazy {
        val secrets = SecretStore(this, "cloud")
        val sessions = object : SessionStore {
            override fun load(): String? = secrets.get()
            // Если шифрованное хранилище недоступно, вход живёт до перезапуска и повторяется из предустановок.
            override fun save(value: String?) { runCatching { secrets.put(value) } }
        }
        SyncEngine(repository, FirebaseCloud(preset?.cloud, sessions), filesDir, preset = { preset?.state })
    }

    override fun onCreate() {
        super.onCreate()
        repository.device = sync.device
        // Любое изменение на этом телефоне через пару секунд уходит в облако.
        CoroutineScope(Dispatchers.Default).launch {
            repository.state.drop(1).collect { sync.request(onlyIfChanged = true) }
        }
    }
}
