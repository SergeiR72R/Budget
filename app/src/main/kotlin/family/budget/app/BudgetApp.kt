package family.budget.app

import android.app.Application
import family.budget.app.data.Repository
import java.io.File

class BudgetApp : Application() {
    val repository: Repository by lazy { Repository(File(filesDir, "state.json")) }
}
