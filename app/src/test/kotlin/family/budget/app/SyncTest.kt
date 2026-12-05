package family.budget.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import family.budget.app.data.AppState
import family.budget.app.data.BankSms
import family.budget.app.data.Json
import family.budget.app.data.Repository
import family.budget.app.sync.Cloud
import family.budget.app.sync.CloudConfig
import family.budget.app.sync.CloudDoc
import family.budget.app.sync.CloudException
import family.budget.app.sync.FirebaseCloud
import family.budget.app.sync.Merge
import family.budget.app.sync.SessionStore
import family.budget.app.sync.SyncEngine
import family.budget.app.ui.AppRoot
import family.budget.app.ui.BudgetTheme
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Синхронизация двух телефонов: облако заменено объектом в памяти, данные условные. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SyncTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()

    private val today = LocalDate.of(2026, 12, 3)
    private val zone = ZoneId.of("Europe/Berlin")
    private fun d(s: String) = LocalDate.parse(s)

    /** Общий документ семьи. */
    private class Server {
        var doc: CloudDoc? = null
        var pushes = 0
        var offline = false
        /** Сработает один раз прямо перед записью — так изображаем второй телефон, успевший раньше. */
        var beforePush: (() -> Unit)? = null
    }

    private class FakeCloud(private val server: Server, override var account: String? = "family@example.com") : Cloud {
        override val available = true
        override fun signIn(email: String, password: String) { account = email }
        override fun signOut() { account = null }
        private fun online() { if (server.offline) throw IOException("offline") }
        override fun head(): CloudDoc? { online(); return server.doc?.copy(json = null) }
        override fun fetch(): CloudDoc? { online(); return server.doc }
        override fun push(previous: CloudDoc?, rev: Long, json: String, device: String): String? {
            online()
            server.beforePush?.also { server.beforePush = null }?.invoke()
            if (previous?.version != server.doc?.version) return null
            server.pushes++
            return "v$rev".also { server.doc = CloudDoc(rev, it, json) }
        }
    }

    private class Phone(val repository: Repository, val sync: SyncEngine, val cloud: Cloud)

    private fun phone(name: String, server: Server, preset: AppState?): Phone {
        val dir = tmp.newFolder(name)
        val repository = Repository(File(dir, "state.json"), today, preset = { preset })
        val cloud = FakeCloud(server)
        val sync = SyncEngine(repository, cloud, dir, preset = { preset })
        repository.device = sync.device
        return Phone(repository, sync, cloud)
    }

    private fun monthly(id: String, name: String, euros: Long, anchor: String, category: Category, payee: String = name) =
        Planned(id, name, euros * 100, Schedule(Period.MONTHLY, d(anchor), DayShift.NONE), category, matchPayee = payee)

    private fun spend(id: String, date: String, euros: Long, payee: String, category: Category?) =
        Transaction(id, d(date), -euros * 100, payee, type = TxType.CARD, category = category, categorySource = if (category != null) CategorySource.RULE_PAYEE else CategorySource.NONE, confidence = if (category != null) 0.92 else 0.0, source = TxSource.CSV)

    /** То, с чем оба телефона стартуют «из коробки». */
    private val preset = AppState(
        planned = listOf(
            monthly("salary", "Зарплата", 3600, "2026-11-25", Category.INCOME, "Muster GmbH"),
            Planned(Repository.BENEFIT_ID, "Пособие", 50_000, Schedule(Period.MONTHLY, d("2026-12-30")), Category.INCOME, matchPayee = "Bundesagentur fuer Arbeit"),
            monthly("rent", "Аренда", -900, "2026-11-28", Category.HOUSING, "Max Vermieter"),
            monthly("power", "Электричество", -69, "2026-11-05", Category.HOUSING, "Stadtwerke Musterstadt"),
        ),
        transactions = listOf(
            spend("csv-2", "2026-11-30", 40, "KIOSK AM ECK", null),
            spend("csv-1", "2026-11-26", 180, "REWE Markt 4711", Category.GROCERIES),
        ),
        limits = mapOf(Category.GROCERIES to 60_000, Category.HOUSING to 100_000),
    )

    private fun sms(time: String, text: String) =
        BankSms(text.trimIndent(), LocalDateTime.parse(time).atZone(zone).toInstant().toEpochMilli(), "Sparkasse")

    private val firstSms = sms("2026-12-02T18:30:00", """
        Umsatzwecker:
        REWE SAGT.: -23,45 EUR
        Neuer Saldo zu Konto *1234: 1.795,55 EUR
        Ihre Sparkasse
    """)
    private val secondSms = sms("2026-12-03T08:45:00", """
        Umsatzwecker:
        DM DROGER.: -7,95 EUR
        Neuer Saldo zu Konto *1234: 1.787,60 EUR
        Ihre Sparkasse
    """)

    @Test fun secondPhoneReceivesTheFamilyBudget() {
        val server = Server()
        val mine = phone("mine", server, preset)
        mine.repository.importSms(listOf(firstSms), zone)
        assertTrue(mine.sync.sync())
        assertEquals(1, server.pushes)

        // Телефон жены: то же приложение с теми же предустановками, SMS банка на нём нет.
        val hers = phone("hers", server, preset)
        assertTrue(hers.sync.sync())
        assertEquals(mine.repository.state.value, hers.repository.state.value)
        assertEquals(179_555, hers.repository.state.value.balanceCents)
        assertEquals(mine.sync.device, hers.repository.state.value.smsDevice)
        // Ей нечего добавить — в облако она ничего не пишет.
        assertEquals(1, server.pushes)

        // Повторная синхронизация без изменений ничего не делает.
        assertTrue(mine.sync.sync())
        assertTrue(hers.sync.sync(onlyIfChanged = true))
        assertEquals(1, server.pushes)
        assertNull(hers.sync.status.value.error)
        assertTrue(hers.sync.status.value.lastSyncMillis > 0)
    }

    @Test fun changesFromBothPhonesAreMerged() {
        val server = Server()
        val mine = phone("mine", server, preset)
        val hers = phone("hers", server, preset)
        mine.repository.importSms(listOf(firstSms), zone)
        assertTrue(mine.sync.sync())
        assertTrue(hers.sync.sync())

        // Жена без сети правит лимит, сумму пособия и категорию; в это время на мой телефон приходит SMS.
        server.offline = true
        hers.repository.setLimit(Category.GROCERIES, 70_000)
        hers.repository.savePlanned(hers.repository.state.value.planned.first { it.id == Repository.BENEFIT_ID }.copy(amountCents = 62_000))
        hers.repository.setCategory("csv-2", Category.LEISURE)
        assertFalse(hers.sync.sync())
        assertEquals("Нет связи с облаком", hers.sync.status.value.error)
        server.offline = false
        mine.repository.importSms(listOf(secondSms), zone)
        assertTrue(mine.sync.sync())

        assertTrue(hers.sync.sync())
        assertTrue(mine.sync.sync())
        val state = mine.repository.state.value
        assertEquals(state, hers.repository.state.value)
        assertEquals(70_000, state.limits[Category.GROCERIES])
        assertEquals(100_000, state.limits[Category.HOUSING])
        assertEquals(62_000, state.planned.first { it.id == Repository.BENEFIT_ID }.amountCents)
        assertEquals(Category.LEISURE, state.transactions.first { it.id == "csv-2" }.category)
        assertEquals(Category.LEISURE, state.learned["KIOSK AM ECK"])
        assertEquals(178_760, state.balanceCents)
        assertEquals(4, state.transactions.size)
        assertEquals(mine.sync.device, state.smsDevice)
    }

    @Test fun aWriteNeverOverwritesWhatTheOtherPhoneJustSaved() {
        val server = Server()
        val mine = phone("mine", server, preset)
        val hers = phone("hers", server, preset)
        assertTrue(mine.sync.sync())
        assertTrue(hers.sync.sync())

        mine.repository.importSms(listOf(firstSms), zone)
        hers.repository.setBuffer(30_000)
        // Мой телефон успевает записать ровно между её чтением и записью.
        server.beforePush = { assertTrue(mine.sync.sync()) }
        assertTrue(hers.sync.sync())
        assertTrue(mine.sync.sync())
        val state = hers.repository.state.value
        assertEquals(state, mine.repository.state.value)
        assertEquals(30_000, state.bufferCents)
        assertEquals(179_555, state.balanceCents)
        assertEquals(3, state.transactions.size)
    }

    @Test fun freshPhoneWithoutPresetTakesTheFamilyBudgetAsIs() {
        val server = Server()
        val mine = phone("mine", server, preset)
        mine.repository.savePlanned(preset.planned.first { it.id == Repository.BENEFIT_ID }.copy(amountCents = 62_000))
        assertTrue(mine.sync.sync())

        // Сборка без предустановок: в приложении только пособие по умолчанию — оно не должно затереть настоящее.
        val hers = phone("hers", server, preset = null)
        assertTrue(hers.sync.sync())
        assertEquals(mine.repository.state.value, hers.repository.state.value)
        assertEquals(62_000, hers.repository.state.value.planned.first { it.id == Repository.BENEFIT_ID }.amountCents)
        assertEquals(1, server.pushes)
    }

    @Test fun phoneUsedBeforeSyncKeepsItsDataWhenTheOtherPhoneCameFirst() {
        val server = Server()
        // Жена поставила приложение первой: в облаке — предустановки.
        val hers = phone("hers", server, preset)
        assertTrue(hers.sync.sync())
        // На моём телефоне уже накоплены SMS и правки.
        val mine = phone("mine", server, preset)
        mine.repository.importSms(listOf(firstSms, secondSms), zone)
        mine.repository.setLimit(Category.DRUGSTORE, 10_000)
        assertTrue(mine.sync.sync())
        assertTrue(hers.sync.sync())
        val state = hers.repository.state.value
        assertEquals(mine.repository.state.value, state)
        assertEquals(4, state.transactions.size)
        assertEquals(10_000, state.limits[Category.DRUGSTORE])
        assertEquals(178_760, state.balanceCents)
    }

    @Test fun sameOperationFromSmsAndStatementIsNotDoubled() {
        val base = preset
        val smsTx = Transaction("sms-aa-0", d("2026-12-02"), -2_345, "REWE SAGT", source = TxSource.SMS, balanceAfterCents = 179_555)
        val csvTx = spend("csv-9", "2026-12-03", 0, "REWE SAGT DANKE 4711", Category.GROCERIES).copy(amountCents = -2_345)
        val local = base.copy(transactions = listOf(smsTx) + base.transactions, balanceCents = 179_555, balanceDate = d("2026-12-02"), balanceMillis = 5)
        val remote = base.copy(transactions = listOf(csvTx) + base.transactions)
        val merged = Merge.merge(base, local, remote)
        assertEquals(3, merged.transactions.size)
        val joined = merged.transactions.first { it.id == "sms-aa-0" }
        assertEquals("csv-9", joined.altId)
        assertEquals(Category.GROCERIES, joined.category)
        assertEquals(179_555, joined.balanceAfterCents)
        assertEquals(179_555, merged.balanceCents)
        // Удаление на одной стороне и правка на другой: удалённый платёж не возвращается, правка остаётся.
        val deleted = Merge.merge(base, base.copy(planned = base.planned.filterNot { it.id == "power" }), base.copy(bufferCents = 20_000))
        assertTrue(deleted.planned.none { it.id == "power" })
        assertEquals(20_000, deleted.bufferCents)
    }

    @Test fun stateSurvivesTheTripThroughTheCloud() {
        val repo = phone("mine", Server(), preset).repository
        repo.importSms(listOf(firstSms, secondSms), zone)
        val json = Json.state(repo.state.value).toString()
        assertEquals(repo.state.value, Json.state(JSONObject(json)))
        assertEquals(json, Json.state(Json.state(JSONObject(json))).toString())
        assertEquals(json, FirebaseCloud.unpack(FirebaseCloud.pack(json)))
    }

    private class Memory : SessionStore {
        var value: String? = null
        override fun load() = value
        override fun save(value: String?) { this.value = value }
    }

    @Test fun firebaseRequests() {
        class Call(val method: String, val url: String, val body: String?, val headers: Map<String, String>)
        val calls = ArrayList<Call>()
        val answers = ArrayList<Pair<Int, String>>()
        var clock = 1_000_000L
        val http = { method: String, url: String, body: String?, headers: Map<String, String> -> calls += Call(method, url, body, headers); answers.removeAt(0) }
        val memory = Memory()
        val cloud = FirebaseCloud(CloudConfig("KEY", "demo-project"), memory, http) { clock }
        assertTrue(cloud.available)
        assertNull(cloud.account)

        // Аккаунта ещё нет: вход не удался — создаём.
        answers += 400 to """{"error":{"code":400,"message":"INVALID_LOGIN_CREDENTIALS"}}"""
        answers += 200 to """{"idToken":"T1","refreshToken":"R1","localId":"uid1","expiresIn":"3600"}"""
        cloud.signIn("family@example.com", "secret-password")
        assertEquals("https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=KEY", calls[0].url)
        assertEquals("https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=KEY", calls[1].url)
        assertEquals("family@example.com", cloud.account)
        assertNotNull(memory.value)

        // Документа ещё нет.
        answers += 404 to """{"error":{"code":404,"status":"NOT_FOUND"}}"""
        assertNull(cloud.head())
        assertEquals("GET", calls[2].method)
        assertEquals("https://firestore.googleapis.com/v1/projects/demo-project/databases/(default)/documents/families/uid1?mask.fieldPaths=rev", calls[2].url)
        assertEquals("Bearer T1", calls[2].headers["Authorization"])

        // Первая запись: только если документа действительно нет.
        answers += 200 to """{"writeResults":[{"updateTime":"2026-12-03T10:00:00.000001Z"}],"commitTime":"2026-12-03T10:00:00.000001Z"}"""
        assertEquals("2026-12-03T10:00:00.000001Z", cloud.push(null, 1, """{"a":1}""", "phone-1"))
        assertEquals("https://firestore.googleapis.com/v1/projects/demo-project/databases/(default)/documents:commit", calls[3].url)
        val write = JSONObject(calls[3].body!!).getJSONArray("writes").getJSONObject(0)
        assertFalse(write.getJSONObject("currentDocument").getBoolean("exists"))
        val fields = write.getJSONObject("update").getJSONObject("fields")
        assertEquals("projects/demo-project/databases/(default)/documents/families/uid1", write.getJSONObject("update").getString("name"))
        assertEquals("1", fields.getJSONObject("rev").getString("integerValue"))
        assertEquals("""{"a":1}""", FirebaseCloud.unpack(fields.getJSONObject("data").getString("bytesValue")))

        // Чтение документа.
        answers += 200 to JSONObject()
            .put("updateTime", "2026-12-03T10:00:00.000001Z")
            .put("fields", JSONObject().put("rev", JSONObject().put("integerValue", "1")).put("data", JSONObject().put("bytesValue", FirebaseCloud.pack("""{"a":1}"""))))
            .toString()
        val doc = cloud.fetch()!!
        assertEquals(CloudDoc(1, "2026-12-03T10:00:00.000001Z", """{"a":1}"""), doc)

        // Другой телефон успел раньше — запись отклонена, это не ошибка.
        answers += 400 to """{"error":{"code":400,"message":"the stored version does not match","status":"FAILED_PRECONDITION"}}"""
        assertNull(cloud.push(doc, 2, """{"a":2}""", "phone-1"))
        assertEquals("2026-12-03T10:00:00.000001Z", JSONObject(calls[5].body!!).getJSONArray("writes").getJSONObject(0).getJSONObject("currentDocument").getString("updateTime"))

        // Через час токен обновляется сам; новый экземпляр (после перезапуска) берёт вход из хранилища.
        clock += 3_700_000
        val restarted = FirebaseCloud(CloudConfig("KEY", "demo-project"), memory, http) { clock }
        assertEquals("family@example.com", restarted.account)
        answers += 200 to """{"id_token":"T2","refresh_token":"R1","expires_in":"3600"}"""
        answers += 404 to "{}"
        assertNull(restarted.head())
        assertEquals("https://securetoken.googleapis.com/v1/token?key=KEY", calls[6].url)
        assertEquals("grant_type=refresh_token&refresh_token=R1", calls[6].body)
        assertEquals("Bearer T2", calls[7].headers["Authorization"])

        // Понятные сообщения об ошибках настройки.
        answers += 403 to """{"error":{"code":403,"status":"PERMISSION_DENIED"}}"""
        assertEquals("База Firebase не пускает: проверьте правила доступа (Firestore → Rules)", runCatching { restarted.fetch() }.exceptionOrNull()?.message)
        val other = FirebaseCloud(CloudConfig("KEY", "demo-project"), Memory(), http) { clock }
        answers += 400 to """{"error":{"code":400,"message":"INVALID_LOGIN_CREDENTIALS"}}"""
        answers += 400 to """{"error":{"code":400,"message":"EMAIL_EXISTS"}}"""
        assertEquals("Неверный пароль семейного аккаунта", runCatching { other.signIn("family@example.com", "wrong-password") }.exceptionOrNull()?.message)
        answers += 400 to """{"error":{"code":400,"message":"PASSWORD_LOGIN_DISABLED"}}"""
        assertTrue(runCatching { other.signIn("family@example.com", "secret-password") }.exceptionOrNull() is CloudException)
        assertFalse(FirebaseCloud(null, Memory()).available)
    }

    @Test fun familyScreens() {
        val server = Server()
        val mine = phone("mine", server, preset)
        mine.repository.importSms(listOf(firstSms), zone)
        assertTrue(mine.sync.sync())
        // Телефон жены до первого обмена: остаток неизвестен, про SMS её не спрашивают.
        val hers = phone("hers", server, preset)
        hers.repository.update { it.copy(smsDevice = "another-phone") }
        compose.setContent { BudgetTheme { AppRoot(hers.repository, today, sync = hers.sync) } }
        compose.onNodeWithText("Ждём данные с другого телефона").assertExists()
        compose.onNodeWithText("Подключите SMS банка").assertDoesNotExist()
        shoot("20-family-waiting")

        assertTrue(hers.sync.sync())
        compose.waitForIdle()
        compose.onAllNodesWithText("1 795,55 €").onFirst().assertExists()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("SMS банка читает другой телефон семьи", substring = true).assertExists()
        compose.onNodeWithText("Обновить сейчас").performScrollTo().assertExists()
        compose.onNodeWithText("Бюджет общий на обоих телефонах", substring = true).assertExists()
        shoot("21-family-settings")

        // Выход и ручной вход.
        compose.onNodeWithText("Выйти").performClick()
        compose.onNodeWithText("Войти в семейный аккаунт").performScrollTo().performClick()
        compose.onNodeWithText("Одна почта и один пароль", substring = true).assertExists()
        shoot("22-family-login")
    }

    private fun shoot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
}
