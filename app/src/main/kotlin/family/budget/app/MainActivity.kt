package family.budget.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import family.budget.app.ui.HomeScreen
import family.budget.core.ForecastEngine
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val today = LocalDate.now()
        val forecast = ForecastEngine.run(today, DemoData.BALANCE_CENTS, DemoData.planned(today), bufferCents = DemoData.BUFFER_CENTS)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF1B6B4A), error = Color(0xFFB3261E))) {
                HomeScreen(forecast, demo = true)
            }
        }
    }
}
