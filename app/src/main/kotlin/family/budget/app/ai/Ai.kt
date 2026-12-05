package family.budget.app.ai

import family.budget.app.data.Repository
import family.budget.core.AiCategorizer
import family.budget.app.data.PromptKind
import java.time.LocalDate

/** Доступ к ИИ: ключ хранится у реализации, наружу не отдаётся. */
interface Ai {
    val hasKey: Boolean
    fun setKey(key: String?)
    /** Отправить запрос и вернуть текст ответа. Бросает исключение с понятным сообщением. */
    fun ask(prompt: String): String
}

/** Категории для неизвестных получателей, совет на сегодня, разбор периода и свой вопрос. Вызывать не из главного потока. */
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
        val text = ask(PromptKind.PERIOD, today)
        repository.setAiReport(text, today)
        return text
    }

    /** Совет на сегодня по утреннему разбору трат; сохраняется и уходит на второй телефон. */
    fun daily(today: LocalDate): String {
        val text = ask(PromptKind.DAILY, today)
        repository.setAiDaily(text, today)
        return text
    }

    /** Свой вопрос: к нему приложение подставляет актуальные данные. Ответ не сохраняется. */
    fun answer(today: LocalDate, question: String): String = ask(PromptKind.QUESTION, today, question)

    private fun ask(kind: PromptKind, today: LocalDate, question: String = ""): String {
        val prompt = repository.prompt(kind, repository.state.value, today, question) ?: error(NO_HISTORY)
        return ai.ask(prompt).trim().ifEmpty { error("ИИ вернул пустой ответ — попробуйте ещё раз") }
    }

    companion object {
        const val NO_HISTORY = "Пока мало истории: нужно три полных периода от зарплаты до зарплаты"
    }
}
