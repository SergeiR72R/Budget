package family.budget.app

import android.app.Application
import family.budget.app.data.Preset
import family.budget.app.data.Repository
import java.io.File

class BudgetApp : Application() {
    val preset: Preset? by lazy { Preset.load(this) }
    val repository: Repository by lazy { Repository(File(filesDir, "state.json"), preset = { preset?.state }) }
}
