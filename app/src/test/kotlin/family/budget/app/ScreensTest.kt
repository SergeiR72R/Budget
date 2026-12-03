package family.budget.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import family.budget.app.data.AppState
import family.budget.app.data.Json
import family.budget.app.data.Repository
import family.budget.app.ui.AppRoot
import family.budget.app.ui.BudgetTheme
import family.budget.app.ui.Tab
import family.budget.core.Category
import family.budget.core.DayShift
import family.budget.core.Period
import family.budget.core.Planned
import family.budget.core.Schedule
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Экраны собираются на JVM (Robolectric) и снимаются в PNG — так видно, что интерфейс не падает и как он выглядит.
 * Данные условные. Снимки: app/build/outputs/roborazzi/.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreensTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()

    private val today = LocalDate.of(2026, 12, 3)
    private fun d(s: String) = LocalDate.parse(s)

    private fun monthly(id: String, name: String, euros: Long, anchor: String, category: Category, variable: Boolean = false) =
        Planned(id, name, euros * 100, Schedule(Period.MONTHLY, d(anchor), if (euros > 0) DayShift.NEXT_BUSINESS_DAY else DayShift.NONE), category, variableAmount = variable)

    private val plan = listOf(
        monthly("salary", "Зарплата", 3600, "2026-11-25", Category.INCOME),
        monthly("child", "Kindergeld", 259, "2026-11-20", Category.INCOME),
        Repository.defaultBenefit(today),
        monthly("rent", "Аренда", -900, "2026-11-28", Category.HOUSING),
        monthly("loan", "Кредит", -250, "2026-12-01", Category.LOANS),
        monthly("card", "Кредитная карта", -275, "2026-11-30", Category.LOANS).endingAfter(3, today),
        monthly("power", "Электричество", -69, "2026-11-05", Category.HOUSING),
        monthly("net", "Интернет", -53, "2026-11-04", Category.TELECOM, variable = true),
        monthly("school", "Языковая школа", -110, "2026-11-19", Category.CHILD),
        monthly("music", "Музыкальная школа", -113, "2026-11-16", Category.CHILD),
        monthly("ai", "Подписка на ИИ", -105, "2026-11-20", Category.SUBSCRIPTIONS, variable = true),
        Planned("car", "Автостраховка", -27_500, Schedule(Period.QUARTERLY, d("2026-11-13")), Category.INSURANCE),
    )

    private fun repository(state: AppState? = null): Repository {
        val file = File(tmp.root, "state.json")
        if (state != null) file.writeText(Json.state(state).toString())
        return Repository(file, today)
    }

    private fun shoot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    @Test fun emptyAppShowsOnboarding() {
        val repo = repository()
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNodeWithText("С чего начать").assertExists()
        shoot("01-empty")
    }

    @Test fun mainScreens() {
        val repo = repository(AppState(planned = plan, balanceCents = 175_000, balanceDate = today, manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNodeWithText("Свободно сейчас").assertExists()
        shoot("02-home")
        compose.onNodeWithText("Календарь").performClick()
        compose.onNodeWithText("Итого за месяц (с сегодняшнего дня)").assertExists()
        shoot("03-calendar")
        compose.onNodeWithText("Регулярные").performClick()
        compose.onNodeWithText("Остаётся на жизнь").assertExists()
        shoot("04-recurring")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Кредитная карта"))
        compose.onNodeWithText("Кредитная карта").performClick()
        compose.onNodeWithText("Изменить платёж").assertExists()
        compose.onNodeWithText("Осталось платежей").assertExists()
        compose.onNodeWithText("3").assertExists() // три платежа рассрочки
        shoot("05-edit")
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Выбрать файл CSV").assertExists()
        shoot("06-settings")
        // Ввод остатка: 2 000 € меняют состояние и прогноз.
        compose.onNodeWithText("Остаток на счёте").performClick()
        compose.onNodeWithText("Сумма, €").performTextReplacement("2000")
        compose.onNodeWithText("Сохранить").performClick()
        assertEquals(200_000, repo.state.value.balanceCents)
    }

    @Test fun tightMonthShowsShortfall() {
        val repo = repository(AppState(planned = plan, balanceCents = 30_000, balanceDate = today, manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNodeWithText("Не хватает", substring = true).assertExists()
        shoot("07-shortfall")
    }

    private val csv = buildString {
        append("\"Auftragskonto\";\"Buchungstag\";\"Valutadatum\";\"Buchungstext\";\"Verwendungszweck\";\"Glaeubiger ID\";\"Mandatsreferenz\";\"Kundenreferenz (End-to-End)\";\"Sammlerreferenz\";\"Lastschrift Ursprungsbetrag\";\"Auslagenersatz Ruecklastschrift\";\"Beguenstigter/Zahlungspflichtiger\";\"Kontonummer/IBAN\";\"BIC (SWIFT-Code)\";\"Betrag\";\"Waehrung\";\"Info\"\n")
        fun row(date: String, type: String, purpose: String, payee: String, amount: String) =
            append("\"DE00\";\"$date\";\"$date\";\"$type\";\"$purpose\";\"\";\"\";\"\";\"\";\"\";\"\";\"$payee\";\"DE99\";\"BIC\";\"$amount\";\"EUR\";\"Umsatz gebucht\"\n")
        for ((i, m) in listOf("08", "09", "10", "11").withIndex()) {
            row("25.$m.26", "LOHN  GEHALT", "Lohn/Gehalt $m.2026", "Muster GmbH", "3.600,00")
            row("28.$m.26", "ONLINE-UEBERWEISUNG", "Miete", "Max Vermieter", "-900,00")
            row("01.$m.26", "FOLGELASTSCHRIFT", "Darlehensrate 1", "Musterbank AG", "-250,00")
            row("13.$m.26", "KARTENZAHLUNG", "2026-$m-11T21:25", "GOOGLE.YOUTUBE/Street 1/DUBLIN/IE", "-7,99")
            // Продукты: несколько раз в месяц, в разные дни и на разные суммы — регулярным платежом не считаются.
            listOf(3 + i * 4, 11 + i, 19 + i * 2).forEachIndexed { k, day ->
                row("%02d.$m.26".format(day), "KARTENZAHLUNG", "", "REWE Markt 4711/Hauptstr. 1/Berlin/DE", "-${23 + i * 7 + k * 11},${10 + k}")
            }
        }
    }

    @Test fun importFindsRecurringAndSurvivesRestart() {
        val repo = repository()
        val summary = repo.importCsv(csv)
        assertEquals(28, summary.added)
        assertEquals(4, summary.suggestions)
        assertEquals(setOf("Muster GmbH", "Max Vermieter", "Musterbank AG", "GOOGLE.YOUTUBE"), repo.state.value.suggestions.map { it.name }.toSet())

        // Подтверждаем аренду: прошлые операции привязываются к ней, подсказка исчезает.
        val rent = repo.state.value.suggestions.first { it.name == "Max Vermieter" }
        repo.acceptSuggestion(rent)
        assertEquals(3, repo.state.value.suggestions.size)
        assertEquals(4, repo.state.value.transactions.count { it.plannedId == rent.id })
        assertEquals(Category.HOUSING, rent.category)
        repo.dismissSuggestion(repo.state.value.suggestions.first { it.name == "GOOGLE.YOUTUBE" }.id)

        // Повторный импорт: ни дубликатов, ни повторных подсказок для принятого и отклонённого.
        val again = repo.importCsv(csv)
        assertEquals(0, again.added)
        assertEquals(2, again.suggestions)

        // Состояние читается с диска без потерь.
        val restored = Repository(File(tmp.root, "state.json"), today).state.value
        assertEquals(repo.state.value, restored)
        assertTrue(JSONObject(File(tmp.root, "state.json").readText()).getInt("version") == 1)

        compose.setContent { BudgetTheme { AppRoot(repo, today, startTab = Tab.RECURRING) } }
        compose.onNodeWithText("Найдено в выписке — подтвердите").assertExists()
        shoot("08-suggestions")
    }

    /** Необязательный прогон на настоящей выписке (BUDGET_CSV): снимки остаются на машине разработчика. */
    @Test fun realStatement() {
        val path = System.getenv("BUDGET_CSV").orEmpty()
        if (path.isEmpty() || !File(path).exists()) return
        val repo = repository()
        val summary = repo.importCsv(File(path).readText(Charsets.ISO_8859_1))
        println("Импорт: $summary")
        repo.state.value.suggestions.forEach(repo::acceptSuggestion)
        repo.setBalance(175_000, today)
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onRoot().captureRoboImage("build/outputs/private/real-home.png")
        compose.onNodeWithText("Календарь").performClick()
        compose.onRoot().captureRoboImage("build/outputs/private/real-calendar.png")
        compose.onNodeWithText("Регулярные").performClick()
        compose.onRoot().captureRoboImage("build/outputs/private/real-recurring.png")
    }
}
