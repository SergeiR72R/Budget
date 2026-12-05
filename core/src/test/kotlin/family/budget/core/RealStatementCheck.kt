package family.budget.core

import java.io.File
import kotlin.test.Test

/**
 * Проверка на настоящей выписке. Запускается только если задан BUDGET_CSV — сам файл в репозиторий не кладётся:
 *
 *     BUDGET_CSV=/путь/к/umsatz.csv ./gradlew :core:test --tests '*RealStatementCheck*'
 */
class RealStatementCheck {
    @Test fun summary() {
        val path = System.getenv("BUDGET_CSV").orEmpty()
        if (path.isEmpty() || !File(path).exists()) return
        val categorizer = Categorizer()
        val txs = CsvParser.parse(File(path).readText(Charsets.ISO_8859_1)).map(categorizer::apply)
        val expenses = txs.filter { it.isExpense }
        val known = expenses.filter { it.category != null }
        println("Операций: ${txs.size}, расходов: ${expenses.size}")
        println("Категория определена: ${known.size * 100 / expenses.size} % операций, ${known.sumOf { it.amountCents } * 100 / expenses.sumOf { it.amountCents }} % суммы")
        println("Типы: " + txs.groupingBy { it.type }.eachCount())
        val detected = RecurringDetector.detect(txs)
        println("Регулярных найдено: ${detected.size} (активных ${detected.count { !it.ended }})")
        for (r in detected) with(r.planned) {
            println("  %-34s %10s  %-16s %-20s x%d  посл. %s%s%s".format(name.take(34), Money.format(amountCents), schedule.period.title, category.title, r.occurrences, r.lastDate, if (variableAmount) "  ~сумма" else "", if (r.ended) "  ЗАВЕРШЕНО" else ""))
        }
        val monthly = detected.filter { !it.ended && !it.planned.isIncome }.sumOf {
            val p = it.planned.schedule.period
            if (p.days > 0) it.planned.amountCents * 365 / (p.days * 12) else it.planned.amountCents / p.months
        }
        println("Итого активных списаний в месяц: " + Money.format(monthly))
    }
}
