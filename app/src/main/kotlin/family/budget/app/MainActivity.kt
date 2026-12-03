package family.budget.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import family.budget.app.ui.AppRoot
import family.budget.app.ui.BudgetTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = (application as BudgetApp).repository
        setContent { BudgetTheme { AppRoot(repository) } }
    }
}
