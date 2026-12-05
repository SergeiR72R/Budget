package family.budget.app.data

import family.budget.core.Category
import family.budget.core.CategorySource
import family.budget.core.DayShift
import family.budget.core.Period
import family.budget.core.Planned
import family.budget.core.Schedule
import family.budget.core.Transaction
import family.budget.core.TxSource
import family.budget.core.TxType
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Перевод состояния в JSON и обратно. Неизвестные значения перечислений не роняют чтение — берётся запасное. */
object Json {
    private inline fun <reified E : Enum<E>> JSONObject.enum(key: String, fallback: E): E =
        optString(key).let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: fallback

    private fun JSONObject.date(key: String): LocalDate? = optString(key).takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
    private fun JSONObject.putOpt(key: String, value: Any?) = apply { if (value != null) put(key, value.toString()) }

    fun planned(p: Planned): JSONObject = JSONObject()
        .put("id", p.id).put("name", p.name).put("amount", p.amountCents)
        .put("period", p.schedule.period.name).put("anchor", p.schedule.anchor.toString()).put("shift", p.schedule.shift.name)
        .put("category", p.category.name).put("matchPayee", p.matchPayee).put("variable", p.variableAmount).put("active", p.active)
        .put("owner", p.owner).putOpt("start", p.startDate).putOpt("end", p.endDate).putOpt("afterIncome", p.afterIncome)

    fun planned(o: JSONObject): Planned = Planned(
        id = o.getString("id"),
        name = o.optString("name"),
        amountCents = o.getLong("amount"),
        schedule = Schedule(o.enum("period", Period.MONTHLY), o.date("anchor") ?: LocalDate.now(), o.enum("shift", DayShift.NONE)),
        category = o.enum("category", Category.OTHER),
        matchPayee = o.optString("matchPayee", o.optString("name")),
        variableAmount = o.optBoolean("variable"),
        active = o.optBoolean("active", true),
        startDate = o.date("start"),
        endDate = o.date("end"),
        owner = o.optString("owner"),
        afterIncome = if (o.has("afterIncome")) o.optBoolean("afterIncome") else null,
    )

    fun tx(t: Transaction): JSONObject = JSONObject()
        .put("id", t.id).put("date", t.date.toString()).put("amount", t.amountCents).put("payee", t.payee)
        .put("purpose", t.purpose).put("city", t.city).put("type", t.type.name)
        .put("categorySource", t.categorySource.name).put("confidence", t.confidence).put("source", t.source.name)
        .put("pending", t.pending)
        .putOpt("category", t.category?.name).putOpt("balanceAfter", t.balanceAfterCents).putOpt("purchaseDate", t.purchaseDate)
        .putOpt("plannedId", t.plannedId).putOpt("plannedDate", t.plannedDate).putOpt("altId", t.altId)
        .apply { if (t.noAutoLink) put("noAutoLink", true) }
        .apply { if (t.partial) put("partial", true) }

    fun tx(o: JSONObject): Transaction = Transaction(
        id = o.getString("id"),
        date = o.date("date") ?: LocalDate.now(),
        amountCents = o.getLong("amount"),
        payee = o.optString("payee"),
        purpose = o.optString("purpose"),
        city = o.optString("city"),
        type = o.enum("type", TxType.UNKNOWN),
        category = o.text("category")?.let { name -> Category.entries.firstOrNull { it.name == name } },
        categorySource = o.enum("categorySource", CategorySource.NONE),
        confidence = o.optDouble("confidence", 0.0),
        source = o.enum("source", TxSource.MANUAL),
        balanceAfterCents = o.text("balanceAfter")?.toLongOrNull(),
        purchaseDate = o.date("purchaseDate"),
        pending = o.optBoolean("pending"),
        plannedId = o.text("plannedId"),
        altId = o.text("altId"),
        plannedDate = o.date("plannedDate"),
        noAutoLink = o.optBoolean("noAutoLink"),
        partial = o.optBoolean("partial"),
    )

    private fun <T> JSONArray?.mapObjects(f: (JSONObject) -> T): List<T> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { i -> runCatching { f(getJSONObject(i)) }.getOrNull() }

    private fun JSONArray?.strings(): Set<String> = if (this == null) emptySet() else (0 until length()).mapTo(LinkedHashSet()) { getString(it) }

    private fun categoryMap(o: JSONObject?): Map<String, String> =
        if (o == null) emptyMap() else o.keys().asSequence().associateWith { o.optString(it) }

    fun state(s: AppState): JSONObject = JSONObject()
        .put("version", 1)
        .put("planned", JSONArray(s.planned.map(::planned)))
        .put("transactions", JSONArray(s.transactions.map(::tx)))
        .put("manualSettled", JSONArray(s.manualSettled))
        .put("limits", JSONObject(s.limits.mapKeys { it.key.name }))
        .put("learned", JSONObject(s.learned.mapValues { it.value.name }))
        .put("buffer", s.bufferCents)
        .put("balance", s.balanceCents)
        .putOpt("balanceDate", s.balanceDate)
        .put("balanceMillis", s.balanceMillis)
        .put("lastSmsMillis", s.lastSmsMillis)
        .put("suggestions", JSONArray(s.suggestions.map(::planned)))
        .put("dismissed", JSONArray(s.dismissedSuggestions))
        .put("aiReport", s.aiReport)
        .putOpt("aiReportDate", s.aiReportDate)
        .put("aiDaily", s.aiDaily)
        .putOpt("aiDailyDate", s.aiDailyDate)
        .put("aiDailyOff", s.aiDailyOff)
        .putOpt("smsDevice", s.smsDevice)

    fun state(o: JSONObject): AppState = AppState(
        planned = o.optJSONArray("planned").mapObjects(::planned),
        transactions = o.optJSONArray("transactions").mapObjects(::tx),
        manualSettled = o.optJSONArray("manualSettled").strings(),
        limits = categoryMap(o.optJSONObject("limits")).mapNotNull { (k, v) ->
            val category = Category.entries.firstOrNull { it.name == k } ?: return@mapNotNull null
            category to (v.toLongOrNull() ?: return@mapNotNull null)
        }.toMap(),
        learned = categoryMap(o.optJSONObject("learned")).mapNotNull { (k, v) ->
            k to (Category.entries.firstOrNull { it.name == v } ?: return@mapNotNull null)
        }.toMap(),
        bufferCents = o.optLong("buffer", 15_000),
        balanceCents = o.optLong("balance", 0),
        balanceDate = o.date("balanceDate"),
        balanceMillis = o.optLong("balanceMillis", 0),
        lastSmsMillis = o.optLong("lastSmsMillis", 0),
        suggestions = o.optJSONArray("suggestions").mapObjects(::planned),
        dismissedSuggestions = o.optJSONArray("dismissed").strings(),
        aiReport = o.optString("aiReport"),
        aiReportDate = o.date("aiReportDate"),
        aiDaily = o.optString("aiDaily"),
        aiDailyDate = o.date("aiDailyDate"),
        aiDailyOff = o.optBoolean("aiDailyOff", false),
        smsDevice = o.text("smsDevice"),
    )
}
