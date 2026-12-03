package family.budget.app.ai

import family.budget.app.data.Repository
import family.budget.core.AiCategorizer
import family.budget.core.AiReport
import family.budget.core.Budget
import java.time.LocalDate

/** Доступ к ИИ: ключ хранится у реализации, наружу не отдаётся. */
interface Ai {
    val hasKey: Boolean
    fun setKey(key: String?)
    /** Отправить запрос и вернуть текст ответа. Бросает исключение с понятным сообщением. */
    fun ask(prompt: String): String
}

/** Два сценария: категории для неизвестных получателей и разбор месяца. Вызывать не из главного потока. */
class AiAssistant(private val repository: Repository, private val ai: Ai) {
    fun categorize(): String {
        val unknown = repository.unknownPayees()
        if (unknown.isEmpty()) return "Все получатели уже разобраны."
        val answer = ai.ask(AiCategorizer.buildPrompt(unknown.map { it.name to it.city }))
        val parsed = AiCategorizer.parseAnswer(answer, unknown.size)
        if (parsed.isEmpty()) error("ИИ ответил в непонятном формате — попробуйте ещё раз")
        val changed = repository.applyAi(parsed.associate { unknown[it.index].key to (it.category to it.confidence) })
        return "Получателей отправлено: ${unknown.size} · операций с новой категорией: $changed"
    }

    fun report(today: LocalDate): String {
        val state = repository.state.value
        val period = repository.period(state, today)
        val prompt = AiReport.buildPrompt(
            period, repository.forecast(state, today), repository.progress(state, today),
            Budget.plannedByCategory(state.planned, period), Budget.plannedIncome(state.planned, period),
        )
        val text = ai.ask(prompt).trim()
        if (text.isEmpty()) error("ИИ вернул пустой ответ — попробуйте ещё раз")
        repository.setAiReport(text, today)
        return text
    }
}
