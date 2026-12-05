package family.budget.app

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import family.budget.app.ai.Ai
import family.budget.app.ai.Groq
import family.budget.app.data.AppState
import family.budget.app.data.BankSms
import family.budget.app.data.Json
import family.budget.app.data.Repository
import family.budget.app.sms.SmsInbox
import family.budget.app.ui.AppRoot
import family.budget.app.ui.BudgetTheme
import family.budget.app.ui.JournalFilter
import family.budget.app.ui.description
import family.budget.app.ui.journal
import family.budget.app.ui.Tab
import family.budget.core.Category
import family.budget.core.CategorySource
import family.budget.core.DayShift
import family.budget.core.Period
import family.budget.core.Planned
import family.budget.core.Schedule
import family.budget.core.Transaction
import family.budget.core.TxSource
import family.budget.core.TxType
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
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
        compose.onNodeWithText("Свободно до зарплаты").assertExists()
        shoot("02-home")
        compose.onNodeWithText("Календарь").performClick()
        compose.onNodeWithText("Итого за месяц (с сегодняшнего дня)").assertExists()
        shoot("03-calendar")
        compose.onNodeWithText("Платежи").performClick()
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

    private val zone = ZoneId.of("Europe/Berlin")
    private fun sms(time: String, text: String) =
        BankSms(text.trimIndent(), LocalDateTime.parse(time).atZone(zone).toInstant().toEpochMilli(), "Sparkasse")

    private val power = Planned("power", "Электричество", -6_900, Schedule(Period.MONTHLY, d("2026-11-05")), Category.HOUSING, matchPayee = "Stadtwerke Musterstadt")
    private val messages = listOf(
        sms("2026-12-02T18:30:00", """
            Umsatzwecker:
            REWE SAGT.: -23,45 EUR
            Neuer Saldo zu Konto *1234: 1.795,55 EUR
            Ihre Sparkasse
        """),
        // Два списания в одном сообщении; остаток относится к последнему.
        sms("2026-12-03T08:45:00", """
            Umsatzwecker:
            DM DROGER.: -7,95 EUR
            Stadtwerk.: -69,00 EUR
            Neuer Saldo zu Konto *1234: 1.718,60 EUR
            Ihre Sparkasse
        """),
    )

    @Test fun smsUpdatesBalanceAndJournal() {
        val repo = repository(AppState(planned = listOf(power, monthly("salary", "Зарплата", 3600, "2026-11-25", Category.INCOME)), balanceCents = 100_000, balanceDate = d("2026-12-01")))
        assertEquals(6_900, repo.forecast(repo.state.value, today).reservedUntilIncomeCents)

        val first = repo.importSms(messages + BankSms("Ihr Paket ist da: -5,00 EUR", 0, "DHL"), zone)
        assertEquals(2, first.messages) // чужое SMS не разбирается
        assertEquals(3, first.added)
        val state = repo.state.value
        assertEquals(171_860, state.balanceCents)
        assertEquals(today, state.balanceDate)
        assertEquals(Category.GROCERIES, state.transactions.single { it.payee == "REWE SAGT" }.category)
        // Списание за электричество уже прошло — второй раз прогноз его не вычитает.
        assertEquals("power", state.transactions.single { it.amountCents == -6_900L }.plannedId)
        assertEquals(0, repo.forecast(state, today).reservedUntilIncomeCents)

        // Те же сообщения из истории ничего не меняют.
        val again = repo.importSms(messages, zone)
        assertEquals(0, again.added)
        assertEquals(3, again.skipped)
        assertTrue(again.newTransactions.isEmpty())
        assertEquals(state, repo.state.value)

        // Остаток, введённый вручную позже, старое сообщение не перезаписывает.
        repo.setBalance(150_000, today, nowMillis = messages.last().timeMillis + 60_000)
        repo.importSms(messages, zone)
        assertEquals(150_000, repo.state.value.balanceCents)

        // Выписка за те же дни склеивается с SMS, а не удваивает операции.
        val statement = buildString {
            append(csvHeader)
            append(csvRow("03.12.26", "FOLGELASTSCHRIFT", "Abschlag Strom", "Stadtwerke Musterstadt GmbH", "-69,00"))
            append(csvRow("03.12.26", "KARTENZAHLUNG", "2026-12-02T17:12 Debitk.1 2028-12", "REWE SAGT DANKE 4711//Musterstadt/DE", "-23,45"))
        }
        val csv = repo.importCsv(statement)
        assertEquals(2, csv.merged)
        assertEquals(3, repo.state.value.transactions.size)
        assertEquals(3, Repository(File(tmp.root, "state.json"), today).state.value.transactions.size)
    }

    @Test fun smsScreens() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.READ_SMS)
        val repo = repository(AppState(planned = plan, balanceCents = 175_000, balanceDate = d("2026-12-01"), manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        repo.importSms(messages, zone)
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onAllNodesWithText("1\u00a0718,60\u00a0€").onFirst().assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Последние операции"))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("REWE SAGT"))
        shoot("09-recent")
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Загрузить SMS за год").assertExists()
        shoot("10-settings-sms")
    }

    private fun spend(id: String, date: String, euros: Long, payee: String, category: Category?) =
        Transaction(id, d(date), -euros * 100, payee, category = category, categorySource = if (category != null) CategorySource.RULE_PAYEE else CategorySource.NONE, confidence = if (category != null) 0.92 else 0.0, source = TxSource.CSV)

    @Test fun budgetLimitsAndCategoryFix() {
        val journal = listOf(
            // Текущий период: с 25 ноября.
            spend("a", "2026-11-26", 180, "REWE Markt 4711", Category.GROCERIES),
            spend("b", "2026-11-30", 240, "ALDI SUED", Category.GROCERIES),
            spend("c", "2026-12-02", 150, "KAUFLAND", Category.GROCERIES),
            spend("d", "2026-12-01", 95, "AMAZON", Category.ONLINE),
            spend("e", "2026-12-02", 40, "TANKSTELLE NORD", Category.CAR),
            spend("f", "2026-12-02", 35, "KIOSK AM ECK", null),
            spend("g", "2026-11-27", 12, "KIOSK AM ECK", null),
            // Прошлые месяцы — по ним предлагаются лимиты.
            spend("h", "2026-10-10", 600, "REWE Markt 4711", Category.GROCERIES),
            spend("i", "2026-11-10", 620, "REWE Markt 4711", Category.GROCERIES),
            spend("j", "2026-10-20", 150, "AMAZON", Category.ONLINE),
        )
        val repo = repository(AppState(
            planned = plan, transactions = journal.sortedByDescending { it.date }, balanceCents = 175_000, balanceDate = today,
            limits = mapOf(Category.GROCERIES to 60_000, Category.ONLINE to 20_000, Category.CAR to 4_000),
        ))
        compose.setContent { BudgetTheme { AppRoot(repo, today, Tab.BUDGET) } }
        compose.onNodeWithText("25 ноября – 24 декабря · до зарплаты 22 дн.").assertExists()
        compose.onNodeWithText("Без категории: 2").assertExists()
        shoot("12-budget")

        // Правка категории одной операции учит приложение: вторая операция того же получателя меняется сама.
        compose.onNodeWithText("Без категории: 2").performClick()
        shoot("13-review")
        compose.onNodeWithText("35,00", substring = true).performClick()
        compose.onNodeWithText("Кафе и досуг", substring = true).performClick()
        val fixed = repo.state.value.transactions.filter { it.payee == "KIOSK AM ECK" }
        assertEquals(listOf(Category.LEISURE, Category.LEISURE), fixed.map { it.category })
        assertEquals(CategorySource.USER, fixed.first { it.id == "f" }.categorySource)
        assertEquals(CategorySource.LEARNED, fixed.first { it.id == "g" }.categorySource)
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Без категории", substring = true).assertDoesNotExist()

        // Недостающие лимиты заполняются по регулярным платежам и истории; заданные вручную не меняются.
        compose.onNodeWithText("Заполнить лимиты по истории").performClick()
        val limits = repo.state.value.limits
        assertEquals(60_000, limits[Category.GROCERIES])
        assertEquals(90_000 + 6_900, limits[Category.HOUSING]) // аренда и электричество за период
        assertEquals(25_000 + 27_500, limits[Category.LOANS]) // кредит и платёж по карте — отдельно от онлайн-покупок
        assertEquals(20_000, limits[Category.ONLINE])
        compose.onNodeWithText("Заполнить лимиты по истории").assertDoesNotExist()
        compose.onNodeWithText("впереди регулярные списания 69,00\u00a0€", substring = true).assertExists()
        shoot("14-budget-filled")

        // Лимит категории меняется со страницы категории.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Онлайн-покупки", substring = true))
        compose.onNodeWithText("Онлайн-покупки", substring = true).performClick()
        compose.onNodeWithText("Лимит 200,00\u00a0€ · изменить").performClick()
        compose.onNodeWithText("Сумма, €").performTextReplacement("150")
        compose.onNodeWithText("Сохранить").performClick()
        assertEquals(15_000, repo.state.value.limits[Category.ONLINE])
    }

    /** Подставной ИИ: отвечает заранее заготовленным текстом и запоминает, что у него спросили. */
    private class FakeAi(private val answers: MutableList<String>) : Ai {
        val prompts = ArrayList<String>()
        override var hasKey = false
        override fun setKey(key: String?) { hasKey = key != null }
        override fun ask(prompt: String): String { prompts += prompt; return answers.removeAt(0) }
    }

    @Test fun aiCategoriesAndReport() {
        fun card(id: String, payee: String, city: String) = Transaction(id, d("2026-12-01"), -1_500, payee, city = city, type = TxType.CARD, source = TxSource.CSV)
        val journal = listOf(
            card("a", "KIOSK AM ECK/Hauptstr. 1/Musterstadt/DE", "Musterstadt"),
            card("b", "KIOSK AM ECK/Hauptstr. 1/Musterstadt/DE", "Musterstadt"),
            card("c", "ZZ HANDEL 77/Weg 2/Berlin/DE", "Berlin"),
            // Перевод человеку в ИИ не уходит.
            Transaction("p", d("2026-12-02"), -5_000, "Erika Mustermann", type = TxType.TRANSFER, source = TxSource.CSV),
        )
        val repo = repository(AppState(planned = plan, transactions = journal, balanceCents = 175_000, balanceDate = today, limits = mapOf(Category.LEISURE to 10_000)))
        val ai = FakeAi(mutableListOf(
            "Вот ответ: {\"items\":[{\"i\":0,\"cat\":\"LEISURE\",\"conf\":0.9},{\"i\":1,\"cat\":\"OTHER\",\"conf\":0.4}]}",
            "- Кафе и досуг: темп выше лимита, сократите на 20 €.\n- До зарплаты денег на регулярные списания хватает.",
        ))
        compose.setContent { BudgetTheme { AppRoot(repo, today, Tab.SETTINGS, ai) } }
        compose.onNodeWithText("Ввести ключ Groq").performScrollTo().performClick()
        compose.onNodeWithText("Ключ (начинается с gsk_)").performTextReplacement("gsk_test")
        compose.onNodeWithText("Сохранить").performClick()
        assertTrue(ai.hasKey)

        compose.onNodeWithText("Определить категории: 2").performScrollTo().performClick()
        compose.waitUntil(5_000) { ai.prompts.size == 1 && repo.state.value.learned.isNotEmpty() }
        // В запросе только названия и города: ни сумм, ни улиц, ни имён.
        assertTrue("0. KIOSK AM ECK | Musterstadt" in ai.prompts[0])
        assertTrue("1. ZZ HANDEL 77 | Berlin" in ai.prompts[0])
        assertTrue("Mustermann" !in ai.prompts[0] && "Hauptstr" !in ai.prompts[0] && "15" !in ai.prompts[0].substringAfter("без пояснений"))
        val state = repo.state.value
        assertEquals(listOf(Category.LEISURE, Category.LEISURE), state.transactions.filter { it.id in setOf("a", "b") }.map { it.category })
        assertEquals(mapOf("KIOSK AM ECK" to Category.LEISURE), state.learned)
        // Неуверенный ответ остаётся подсказкой: операция по-прежнему ждёт проверки.
        assertTrue(state.transactions.first { it.id == "c" }.needsReview)

        compose.onNodeWithText("Разбор периода").performScrollTo().performClick()
        compose.waitUntil(5_000) { repo.state.value.aiReport.isNotEmpty() }
        assertTrue("Кафе и досуг: 30.00 / 100.00" in ai.prompts[1])
        assertTrue("KIOSK" !in ai.prompts[1] && "Mustermann" !in ai.prompts[1])
        compose.onNodeWithText("Разбор от ИИ", substring = true).performScrollTo()
        shoot("15-settings-ai")
        compose.onNodeWithText("Бюджет").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Разбор от ИИ", substring = true))
        shoot("16-budget-ai")

        // Запросы в том виде, в каком они уходят в Groq, — для ручной проверки на живом сервисе.
        File("build/outputs/ai").mkdirs()
        File("build/outputs/ai/categories.json").writeText(Groq.requestBody(ai.prompts[0]))
        File("build/outputs/ai/report.json").writeText(Groq.requestBody(ai.prompts[1]))
        assertEquals("ok", Groq.content("{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"}}]}"))
    }

    /**
     * История трат на пять периодов от зарплаты до зарплаты: продукты каждый день (после зарплаты больше),
     * онлайн-покупка раз в пять дней, кафе раз в неделю. В текущем периоде онлайн-покупки по [onlineNow] центов.
     */
    private fun spendingHistory(onlineNow: Long): List<Transaction> {
        var n = 0
        fun buy(date: LocalDate, cents: Long, category: Category, payee: String) =
            Transaction("h${n++}", date, -cents, payee, type = TxType.CARD, category = category, categorySource = CategorySource.RULE_PAYEE, confidence = 1.0, source = TxSource.CSV)
        val starts = listOf("2026-06-25", "2026-07-25", "2026-08-25", "2026-09-25", "2026-10-25", "2026-11-25").map(::d)
        return (starts + today).zipWithNext().flatMapIndexed { index, (from, to) ->
            val current = index == starts.size - 1
            generateSequence(from) { it.plusDays(1) }.takeWhile { it < to }.flatMap { date ->
                val i = (date.toEpochDay() - from.toEpochDay()).toInt()
                listOfNotNull(
                    buy(date, if (i < 10) 3_200L + index * 100 else 1_100, Category.GROCERIES, "REWE Markt 4711"),
                    if (i % 5 == 0) buy(date, if (current) onlineNow else 2_500L + index * 200, Category.ONLINE, "AMAZON. AB1CD2EF3") else null,
                    if (i % 7 == 3) buy(date, 1_800L + index * 300, Category.LEISURE, "CAFE AM MARKT") else null,
                )
            }.toList()
        } + buy(d("2026-06-20"), 900, Category.GROCERIES, "REWE Markt 4711")
    }

    @Test fun morningInsightComparesSpendingWithTheUsual() {
        val settled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")
        val limits = mapOf(Category.GROCERIES to 60_000L, Category.ONLINE to 15_000L)
        val repo = repository(AppState(planned = plan, transactions = spendingHistory(onlineNow = 9_000), balanceCents = 250_000, balanceDate = today, limits = limits, manualSettled = settled))
        val ai = FakeAi(mutableListOf(
            "- Онлайн-покупки уже выше обычного: до зарплаты лучше не больше 50 €.\n- На сегодня разумно потратить до 40 €.",
            "- Проще всего сэкономить на онлайн-покупках: около 100 €.",
        )).apply { hasKey = true }
        val insight = repo.insight(repo.state.value, today)!!
        assertEquals(8, insight.day)
        assertEquals(5, insight.periods)

        // Приложение открыли утром: совет ИИ запрашивается сам, один раз за день.
        compose.setContent { BudgetTheme { AppRoot(repo, today, ai = ai, autoAdvice = true) } }
        compose.waitUntil(5_000) { repo.state.value.aiDailyDate == today }
        assertEquals(1, ai.prompts.size)
        assertTrue("3–4 коротких совета на сегодня" in ai.prompts[0])
        assertTrue("- Онлайн-покупки: 180 / " in ai.prompts[0], ai.prompts[0])
        // В запросе только суммы по категориям — без названий магазинов.
        assertTrue(listOf("REWE", "AMAZON", "CAFE").none { it in ai.prompts[0] })
        assertTrue(!family.budget.app.notify.DailyWorker.advise(repo, ai, today))

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Утренний разбор", substring = true))
        compose.onNodeWithText(insight.headline).assertExists()
        compose.onNodeWithText("Совет ИИ").assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Динамика трат подробно"))
        shoot("40-home-morning")

        compose.onNodeWithText("Динамика трат подробно").performClick()
        compose.onNodeWithContentDescription("График динамики трат").assertExists()
        compose.onNodeWithText("прошло 8 дн. из 30", substring = true).assertExists()
        shoot("41-dynamics")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("выше обычного на", substring = true))
        shoot("42-dynamics-categories")

        // Готовый запрос можно скопировать и вставить в любой чат.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Скопировать запрос на сегодня"))
        compose.onNodeWithText("Скопировать запрос на сегодня").performClick()
        compose.onNodeWithText("Запрос скопирован", substring = true).assertExists()
        val clipboard = ApplicationProvider.getApplicationContext<Application>().getSystemService(android.content.ClipboardManager::class.java)
        assertEquals(repo.prompt(family.budget.app.data.PromptKind.DAILY, repo.state.value, today), clipboard.primaryClip!!.getItemAt(0).text.toString())

        // Свой вопрос уходит вместе с теми же актуальными данными.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Свой вопрос"))
        compose.onNodeWithText("Свой вопрос").performTextReplacement("На чём сэкономить 100 евро?")
        compose.onNodeWithText("Спросить").performScrollTo().performClick()
        compose.waitUntil(5_000) { ai.prompts.size == 2 }
        assertTrue("Вопрос: На чём сэкономить 100 евро?" in ai.prompts[1] && "- Продукты: " in ai.prompts[1])
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Ответ ИИ"))
        shoot("43-dynamics-ai")

        // Автозапрос можно выключить; настройка уезжает и на второй телефон.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Каждое утро спрашивать совет у Groq"))
        compose.onNode(androidx.compose.ui.test.isToggleable()).performClick()
        assertTrue(repo.state.value.aiDailyOff)
        assertEquals(repo.state.value, Json.state(JSONObject(File(tmp.root, "state.json").readText())))
        assertTrue(!family.budget.app.notify.DailyWorker.advise(repo, ai, today.plusDays(1)))

        compose.onNodeWithText("Бюджет").performClick()
        compose.onNodeWithText("Динамика трат:", substring = true).assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("обычно к этому дню", substring = true))
        shoot("44-budget-usual")
    }

    @Test fun smsBalanceRevealsWhatTheBankDidNotList() {
        val repo = repository(AppState(planned = plan, balanceCents = 171_219, balanceDate = d("2026-12-02")))
        repo.importSms(listOf(
            sms("2026-12-02T12:00:00", """
                Umsatzwecker:
                SBW-Betre.: -24,64 EUR
                Neuer Saldo zu Konto *1234: 1.687,55 EUR
                Ihre Sparkasse
            """),
            sms("2026-12-03T09:30:00", """
                Umsatzwecker:
                AMAZON. U.: -7,99 EUR
                AMAZON. X.: -7,22 EUR
                ...
                Neuer Saldo zu Konto *1234: 1.553,19 EUR
                Ihre Sparkasse
            """),
        ), zone)
        // Остаток упал на 134,36 €, а в SMS названо 15,21 €: разница видна отдельной строкой и входит в траты дня.
        val rest = repo.state.value.transactions.single { it.payee == "Не перечислено в SMS" }
        assertEquals(-11_915, rest.amountCents)
        assertEquals(today, rest.date)
        assertEquals(155_319, repo.state.value.balanceCents)
        assertEquals(4, repo.state.value.transactions.size)
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNodeWithText("Сегодня уже потрачено 134,36\u00a0€").assertExists()
    }

    @Test fun presetIsUsedOnlyWhileTheAppIsEmpty() {
        val preset = AppState(planned = plan, limits = mapOf(Category.GROCERIES to 60_000))
        val file = File(tmp.root, "preset-state.json")
        // Первый запуск: файла ещё нет — берутся предустановки.
        val first = Repository(file, today, preset = { preset })
        assertEquals(preset, first.state.value)
        // Пользователь что-то поменял — дальше живут его данные, предустановки больше не применяются.
        first.setBalance(123_400, today, nowMillis = 1)
        val second = Repository(file, today, preset = { AppState(planned = emptyList()) })
        assertEquals(123_400, second.state.value.balanceCents)
        assertEquals(plan.size, second.state.value.planned.size)
        // Без предустановок приложение стартует пустым, с одним заведённым пособием.
        assertTrue(Repository(File(tmp.root, "none.json"), today).state.value.isEmpty)
    }

    @Test fun smsPermissionIsAskedFirst() {
        val repo = repository()
        compose.setContent { BudgetTheme { AppRoot(repo, today, Tab.SETTINGS) } }
        if (SmsInbox.supported(ApplicationProvider.getApplicationContext())) {
            compose.onNodeWithText("Разрешить чтение SMS").assertExists()
            shoot("11-settings-no-sms")
        } else {
            // Вариант для второго телефона: SMS не читает и разрешение не просит.
            compose.onNodeWithText("Разрешить чтение SMS").assertDoesNotExist()
            compose.onNodeWithText("SMS банка читает другой телефон семьи", substring = true).assertExists()
        }
    }

    @Test fun tightMonthShowsShortfall() {
        val repo = repository(AppState(planned = plan, balanceCents = 30_000, balanceDate = today, manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onAllNodesWithText("Не хватает", substring = true).onFirst().assertExists()
        shoot("07-shortfall")
    }

    private val csvHeader = "\"Auftragskonto\";\"Buchungstag\";\"Valutadatum\";\"Buchungstext\";\"Verwendungszweck\";\"Glaeubiger ID\";\"Mandatsreferenz\";\"Kundenreferenz (End-to-End)\";\"Sammlerreferenz\";\"Lastschrift Ursprungsbetrag\";\"Auslagenersatz Ruecklastschrift\";\"Beguenstigter/Zahlungspflichtiger\";\"Kontonummer/IBAN\";\"BIC (SWIFT-Code)\";\"Betrag\";\"Waehrung\";\"Info\"\n"
    private fun csvRow(date: String, type: String, purpose: String, payee: String, amount: String) =
        "\"DE00\";\"$date\";\"$date\";\"$type\";\"$purpose\";\"\";\"\";\"\";\"\";\"\";\"\";\"$payee\";\"DE99\";\"BIC\";\"$amount\";\"EUR\";\"Umsatz gebucht\"\n"

    private val csv = buildString {
        append(csvHeader)
        fun row(date: String, type: String, purpose: String, payee: String, amount: String) = append(csvRow(date, type, purpose, payee, amount))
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

    @Test fun journalShowsEveryOperationWithCategoryAndDescription() {
        val repo = repository()
        repo.importCsv(csv)
        repo.setBalance(175_000, today)
        val all = repo.state.value.transactions
        assertEquals(28, all.size)
        assertEquals(4, journal(all, JournalFilter.INCOME, null, "").size)
        assertEquals(4, journal(all, JournalFilter.ALL, null, "miete").size)
        assertEquals(12, journal(all, JournalFilter.EXPENSES, Category.GROCERIES, "").size)
        assertEquals(1, journal(all, JournalFilter.ALL, null, "rewe 23,10").size)
        assertEquals("Оплата картой", description(all.first { "YOUTUBE" in it.payee }))
        assertEquals("Miete", description(all.first { it.purpose == "Miete" }))

        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Все операции"))
        compose.onNodeWithText("Все операции").performClick()
        compose.onNodeWithText("Операций: 28", substring = true).assertExists()
        compose.onNodeWithText("Ноябрь 2026").assertExists()
        shoot("23-journal")

        compose.onNodeWithText("Поступления").performClick()
        compose.onNodeWithText("Операций: 4", substring = true).assertExists()
        compose.onNodeWithText("Все").performClick()
        compose.onNodeWithText("Поиск: магазин, описание, сумма").performTextReplacement("miete")
        compose.onNodeWithText("Операций: 4", substring = true).assertExists()
        compose.onAllNodesWithText("Max Vermieter")[0].performClick()

        // Карточка операции: описание платежа, тип, получатель, категория.
        compose.onNodeWithText("Описание платежа").assertExists()
        compose.onNodeWithText("Miete").assertExists()
        compose.onNodeWithText("−900,00\u00a0€").assertExists()
        shoot("24-operation")
        compose.onNodeWithText("Изменить категорию").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Перевод — не считать расходом", substring = true))
        compose.onNodeWithText("Перевод — не считать расходом", substring = true).performClick()
        assertEquals(Category.TRANSFER, repo.state.value.transactions.first { it.date == d("2026-11-28") }.category)
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Операций: 4", substring = true).assertExists()
    }

    @Test fun oneTimePaymentIsPlannedAndReserved() {
        val repo = repository(AppState(planned = plan, balanceCents = 250_000, balanceDate = today, manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        val before = repo.forecast(repo.state.value, today)
        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Запланировать платёж"))
        compose.onNodeWithText("Запланировать платёж").performClick()
        compose.onNodeWithText("Разовый платёж").assertExists()
        compose.onNodeWithText("Название").performTextReplacement("Жильё в отпуске")
        compose.onNodeWithText("Сумма, €").performTextReplacement("600")
        shoot("25-one-time-form")
        compose.onNodeWithText("Сохранить").performScrollTo().performClick()

        val trip = repo.state.value.planned.single { it.isOneTime }
        assertEquals(-60_000, trip.amountCents)
        assertEquals(today.plusDays(7), trip.schedule.anchor)
        val after = repo.forecast(repo.state.value, today)
        assertEquals(before.reservedUntilIncomeCents + 60_000, after.reservedUntilIncomeCents)
        assertEquals(before.freeNowCents - 60_000, after.freeNowCents)
        compose.onNodeWithText("Разовые платежи").assertExists()
        compose.onNodeWithText("через 7 дн. — деньги отложены в прогнозе", substring = true).assertExists()
        shoot("26-one-time-list")
        // На главной платёж виден среди ближайших списаний.
        compose.onNodeWithText("Главная").performClick()
        // Расчёт свободных денег показан целиком, и видно, что разовый платёж в него вошёл.
        compose.onNodeWithText("в том числе разовые: Жильё в отпуске", substring = true).assertExists()
        compose.onNodeWithText("Ещё поступит").assertExists()
        assertEquals(250_000 + after.incomeUntilIncomeCents - after.reservedUntilIncomeCents - 15_000, after.leftUntilIncomeCents)
        shoot("39-home-calculation")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Жильё в отпуске"))
        shoot("27-one-time-home")

        // Банк провёл операцию на ту же сумму под другим названием — план закрыт, резерв снят.
        repo.importSms(listOf(sms("2026-12-09T10:00:00", """
            Umsatzwecker:
            FEWO NORD.: -600,00 EUR
            Neuer Saldo zu Konto *1234: 1.900,00 EUR
            Ihre Sparkasse
        """)), zone)
        val paid = repo.state.value.transactions.single()
        assertEquals(trip.id, paid.plannedId)
        assertEquals(trip.category, paid.category)
        assertTrue(repo.forecast(repo.state.value, d("2026-12-09")).days.none { day -> day.events.any { it.planned.id == trip.id } })
    }

    @Test fun pastOperationsCloseOnePlannedPayment() {
        // Запланировано 520 €, банк списал двумя платежами 200 € и 300 € — ни один сам к плану не подошёл.
        val trip = Planned("trip", "Жильё в отпуске", -52_000, Schedule(Period.ONCE, d("2026-12-20")), Category.TRAVEL)
        val repo = repository(AppState(planned = plan + trip, balanceCents = 250_000, balanceDate = today, manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        repo.importSms(listOf(
            sms("2026-12-01T10:00:00", """
                Umsatzwecker:
                FEWO NORD.: -200,00 EUR
                Neuer Saldo zu Konto *1234: 2.800,00 EUR
                Ihre Sparkasse
            """),
            sms("2026-12-02T10:00:00", """
                Umsatzwecker:
                PAYONE GM.: -300,00 EUR
                Neuer Saldo zu Konto *1234: 2.500,00 EUR
                Ihre Sparkasse
            """),
        ), zone)
        assertEquals(250_000, repo.state.value.balanceCents)
        assertTrue(repo.state.value.transactions.all { it.plannedId == null })
        val before = repo.forecast(repo.state.value, today)
        assertTrue(before.days.any { day -> day.events.any { it.planned.id == "trip" } })

        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Все операции"))
        compose.onNodeWithText("Все операции").performClick()
        compose.onNodeWithText("Привязать операции к платежу").performClick()
        compose.onNodeWithText("Ничего не выбрано").assertExists()
        compose.onNodeWithText("FEWO NORD").performClick()
        compose.onNodeWithText("PAYONE GM").performClick()
        compose.onNodeWithText("Выбрано: 2 операции на −500,00\u00a0€").assertExists()
        shoot("28-journal-select")
        compose.onNodeWithText("Привязать к платежу").performClick()

        compose.onNodeWithText("К какому платежу привязать?").assertExists()
        compose.onNodeWithText("Разовые платежи").assertExists()
        shoot("29-payment-picker")
        compose.onNodeWithText("Жильё в отпуске").performClick()
        compose.onNodeWithText("В плане останется −20,00\u00a0€").assertExists()
        compose.onNodeWithText("Закрыть платёж полностью").performClick()

        // Обе операции — оплата запланированного платежа: он закрыт целиком, хотя заплачено на 20 € меньше.
        val linked = repo.state.value.transactions
        assertEquals(listOf("trip@2026-12-20", "trip@2026-12-20"), linked.map { it.settledKey })
        assertTrue(linked.all { it.category == Category.TRAVEL })
        val after = repo.forecast(repo.state.value, today)
        assertTrue(after.days.none { day -> day.events.any { it.planned.id == "trip" } })
        assertEquals(before.reservedUntilIncomeCents - 52_000, after.reservedUntilIncomeCents)
        assertEquals(before.freeNowCents + 52_000, after.freeNowCents)
        assertEquals(2, compose.onAllNodesWithText("Оплата платежа «Жильё в отпуске»").fetchSemanticsNodes().size)
        compose.onNodeWithText("Привязать операции к платежу").assertExists()
        shoot("30-journal-linked")

        // В плане видно, чем платёж оплачен.
        compose.onNodeWithText("Платежи", substring = true).performClick()
        compose.onNodeWithText("оплачено: 2 операции на −500,00\u00a0€", substring = true).assertExists()
        shoot("31-one-time-paid")

        // Карточка операции говорит то же самое; привязку можно снять.
        compose.onNodeWithText("Главная").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Все операции"))
        compose.onNodeWithText("Все операции").performClick()
        compose.onNodeWithText("PAYONE GM").performClick()
        compose.onNodeWithText("Оплата запланированного платежа").assertExists()
        compose.onNodeWithText("Платёж закрыт полностью: 2 операции на −500,00\u00a0€, по плану −520,00\u00a0€.").assertExists()
        shoot("32-operation-linked")
        compose.onNodeWithText("Отвязать").performClick()
        compose.onNodeWithText("Привязать к запланированному платежу").assertExists()
        assertEquals(listOf("trip@2026-12-20"), repo.state.value.transactions.mapNotNull { it.settledKey })
        // Вторую тоже отвязали — платёж вернулся в прогноз, и сам он операции больше не забирает.
        repo.unlink(repo.state.value.transactions.mapTo(HashSet()) { it.id })
        assertEquals(before.reservedUntilIncomeCents, repo.forecast(repo.state.value, today).reservedUntilIncomeCents)
        repo.savePlanned(trip.copy(amountCents = -30_000))
        assertTrue(repo.state.value.transactions.all { it.plannedId == null })

        // Отметки переживают запись на диск.
        val restored = Repository(File(tmp.root, "state.json"), today).state.value
        assertEquals(repo.state.value, restored)
        assertTrue(restored.transactions.all { it.noAutoLink })
    }

    @Test fun partialPaymentLeavesTheRestInThePlan() {
        // Запланировано 520 €. Сначала списали 200 € — это часть; потом 300 € — ими платёж закрывается.
        val trip = Planned("trip", "Жильё в отпуске", -52_000, Schedule(Period.ONCE, d("2026-12-20")), Category.TRAVEL)
        val repo = repository(AppState(planned = plan + trip, balanceCents = 250_000, balanceDate = today, manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        repo.importSms(listOf(sms("2026-12-01T10:00:00", """
            Umsatzwecker:
            FEWO NORD.: -200,00 EUR
            Neuer Saldo zu Konto *1234: 2.800,00 EUR
            Ihre Sparkasse
        """)), zone)
        val before = repo.forecast(repo.state.value, today)

        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Все операции"))
        compose.onNodeWithText("Все операции").performClick()
        compose.onNodeWithText("FEWO NORD").performClick()
        compose.onNodeWithText("Привязать к запланированному платежу").performClick()
        compose.onNodeWithText("Жильё в отпуске").performClick()
        compose.onNodeWithText("В плане останется −320,00\u00a0€").assertExists()
        shoot("33-payment-mode")
        compose.onNodeWithText("Это часть оплаты").performClick()

        // Платёж не закрыт: в прогнозе остаётся 320 €, резерв уменьшился ровно на внесённые 200 €.
        val first = repo.state.value.transactions.single()
        assertEquals(listOf(true, "trip@2026-12-20", null), listOf(first.partial, first.linkKey, first.settledKey))
        assertEquals(Category.TRAVEL, first.category)
        val partly = repo.forecast(repo.state.value, today)
        val rest = partly.days.flatMap { it.events }.single { it.planned.id == "trip" }
        assertEquals(-32_000L to -20_000L, rest.planned.amountCents to rest.paidCents)
        assertEquals(before.reservedUntilIncomeCents - 20_000, partly.reservedUntilIncomeCents)
        assertEquals(before.freeNowCents + 20_000, partly.freeNowCents)
        compose.onNodeWithText("Часть оплаты запланированного платежа").assertExists()
        compose.onNodeWithText("Внесено −200,00\u00a0€ из −520,00\u00a0€ (1 операция). В плане остаётся −320,00\u00a0€.").assertExists()
        shoot("34-operation-part")
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Часть оплаты платежа «Жильё в отпуске»").assertExists()

        // На главной и в плане виден остаток.
        compose.onNodeWithText("Главная").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Жильё в отпуске"))
        compose.onNodeWithText("остаток, уже внесено", substring = true).assertExists()
        compose.onNodeWithText("−320,00\u00a0€").assertExists()
        shoot("35-home-rest")
        compose.onNodeWithText("Платежи", substring = true).performClick()
        compose.onNodeWithText("внесено −200,00\u00a0€, осталось −320,00\u00a0€", substring = true).assertExists()
        shoot("36-one-time-part")

        // Отметки переживают запись на диск и чтение.
        assertEquals(repo.state.value, Repository(File(tmp.root, "state.json"), today).state.value)

        // Пришло второе списание — им платёж закрывается полностью.
        repo.importSms(listOf(sms("2026-12-03T09:00:00", """
            Umsatzwecker:
            PAYONE GM.: -300,00 EUR
            Neuer Saldo zu Konto *1234: 2.200,00 EUR
            Ihre Sparkasse
        """)), zone)
        assertEquals(1, repo.state.value.transactions.count { it.plannedId != null })
        compose.onNodeWithText("Главная").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Все операции"))
        compose.onNodeWithText("Все операции").performClick()
        compose.onNodeWithText("PAYONE GM").performClick()
        compose.onNodeWithText("Привязать к запланированному платежу").performClick()
        compose.onNodeWithText("внесено −200,00\u00a0€, осталось −320,00\u00a0€").assertExists()
        compose.onNodeWithText("Жильё в отпуске").performClick()
        compose.onNodeWithText("Уже внесено: −200,00\u00a0€ (1 операция)").assertExists()
        compose.onNodeWithText("В плане останется −20,00\u00a0€").assertExists()
        compose.onNodeWithText("Закрыть платёж полностью").performClick()
        compose.onNodeWithText("Платёж закрыт полностью: 2 операции на −500,00\u00a0€, по плану −520,00\u00a0€.").assertExists()
        val closed = repo.forecast(repo.state.value, today)
        assertTrue(closed.days.none { day -> day.events.any { it.planned.id == "trip" } })
        assertEquals(partly.reservedUntilIncomeCents - 32_000, closed.reservedUntilIncomeCents)

        // Если отвязать закрывающую операцию, платёж снова ждёт остаток.
        compose.onNodeWithText("Отвязать").performClick()
        assertEquals(partly.reservedUntilIncomeCents, repo.forecast(repo.state.value, today).reservedUntilIncomeCents)
        // А из карточки первой части остаток можно списать одной кнопкой.
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("FEWO NORD").performClick()
        compose.onNodeWithText("Остаток не нужен — закрыть платёж").performClick()
        compose.onNodeWithText("Платёж закрыт этой операцией, по плану −520,00\u00a0€.").assertExists()
        assertTrue(repo.forecast(repo.state.value, today).days.none { day -> day.events.any { it.planned.id == "trip" } })
    }

    @Test fun chartShowsWhatHappensWithUsualSpending() {
        // Месяц истории: каждый день покупки на 120 €, один раз — техника за 900 €.
        val history = (1..30L).map { Transaction("g$it", today.minusDays(it), -12_000, "REWE", category = Category.GROCERIES, confidence = 1.0, source = TxSource.CSV) } +
            Transaction("tv", today.minusDays(12), -90_000, "SATURN", category = Category.ONLINE, confidence = 1.0, source = TxSource.CSV)
        val settled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")
        val repo = repository(AppState(planned = plan, transactions = history, balanceCents = 250_000, balanceDate = today, manualSettled = settled))
        val forecast = repo.forecast(repo.state.value, today)
        // Разовая крупная покупка в привычный темп не входит: ровно 120 € в день.
        assertEquals(12_000, forecast.usualDailyCents)
        assertEquals(forecast.days[9].balanceCents - 10 * 12_000, forecast.days[9].usualBalanceCents)
        val hit = forecast.firstUsualBelowBuffer!!
        assertTrue(forecast.firstBelowBuffer == null && hit.date > today)

        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Обычно сверх платежей плана", substring = true))
        compose.onNodeWithText("Обычно сверх платежей плана уходит около 120,00\u00a0€ в день.", substring = true).assertExists()
        compose.onNodeWithText("Крупные разовые покупки (дороже 600,00\u00a0€) в прогноз не входят: за 30 дн. их было 1 на 900,00\u00a0€.").assertExists()
        compose.onNodeWithText("остаток опустится ниже подушки", substring = true).assertExists()
        compose.onNodeWithText("━ если тратить как обычно").assertExists()
        shoot("37-chart-usual")

        // Без истории трат вторая линия и пояснение не показываются.
        val empty = Repository(File(tmp.newFolder(), "state.json"), today, preset = { AppState(planned = plan, balanceCents = 250_000, balanceDate = today, manualSettled = settled) })
        assertEquals(0, empty.forecast(empty.state.value, today).usualDailyCents)
    }

    @Test fun tappingTheChartExplainsTheDay() {
        // 21 декабря сходятся три операции: вторая зарплата, Kindergeld и оплата отеля — на линии виден только итог.
        val wife = Planned("wife", "Зарплата жены", 72_000, Schedule(Period.MONTHLY, d("2026-12-21"), DayShift.NEXT_BUSINESS_DAY), Category.INCOME)
        val hotel = Planned("hotel", "Отели", -60_000, Schedule(Period.ONCE, d("2026-12-21")), Category.TRAVEL)
        val repo = repository(AppState(planned = plan + wife + hotel, balanceCents = 250_000, balanceDate = today, manualSettled = setOf("rent@2026-11-28", "loan@2026-12-01", "card@2026-11-30")))
        val day = repo.forecast(repo.state.value, today).days[18]
        assertEquals(d("2026-12-21"), day.date)
        assertEquals(setOf("wife", "child", "hotel"), day.events.map { it.planned.id }.toSet())

        compose.setContent { BudgetTheme { AppRoot(repo, today) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("График прогноза"))
        compose.onNodeWithText("Нажмите на график, чтобы увидеть операции любого дня.").assertExists()
        compose.onNodeWithContentDescription("График прогноза").performTouchInput { click(Offset(width * 18f / 44f, height / 2f)) }
        compose.onNodeWithText("Итого за день").assertExists()
        compose.onNodeWithText("+379,00\u00a0€").assertExists()
        compose.onNodeWithText("+720,00\u00a0€").assertExists()
        compose.onNodeWithText("Остаток на конец дня:", substring = true).assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Итого за день"))
        shoot("38-chart-day")
        compose.onNodeWithText("Скрыть").performClick()
        compose.onNodeWithText("Итого за день").assertDoesNotExist()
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
        compose.onNodeWithText("Платежи").performClick()
        compose.onRoot().captureRoboImage("build/outputs/private/real-recurring.png")
    }
}
