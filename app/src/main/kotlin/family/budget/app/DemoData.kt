package family.budget.app

import family.budget.core.Category
import family.budget.core.Period
import family.budget.core.Planned
import family.budget.core.Schedule
import java.time.LocalDate

/**
 * Условные данные для первого экрана, пока нет базы и импорта (этап 2).
 * Настоящие суммы и получатели появятся на устройстве из SMS и выписки — в репозитории их нет.
 */
object DemoData {
    const val BALANCE_CENTS = 175_000L
    const val BUFFER_CENTS = 15_000L

    fun planned(today: LocalDate): List<Planned> {
        fun monthly(id: String, name: String, euros: Long, day: Int, category: Category) =
            Planned(id, name, euros * 100, Schedule(Period.MONTHLY, today.withDayOfMonth(1).minusMonths(1).withDayOfMonth(day)), category)
        return listOf(
            monthly("salary", "Зарплата", 3600, 25, Category.INCOME),
            monthly("child", "Kindergeld", 259, 20, Category.INCOME),
            monthly("rent", "Аренда", -900, 28, Category.HOUSING),
            monthly("loan", "Кредит", -250, 1, Category.LOANS),
            monthly("power", "Электричество", -69, 5, Category.HOUSING),
            monthly("net", "Интернет и связь", -85, 4, Category.TELECOM),
            monthly("kids", "Кружки и школа", -260, 18, Category.CHILD),
            monthly("subs", "Подписки", -250, 19, Category.SUBSCRIPTIONS),
            monthly("benefit", "Пособие", 500, 28, Category.INCOME),
            // Рассрочка: три платежа и конец.
            monthly("card", "Кредитная карта", -275, 28, Category.LOANS).endingAfter(3, today),
            Planned("car", "Автостраховка", -28_000, Schedule(Period.QUARTERLY, LocalDate.of(2026, 11, 13)), Category.INSURANCE),
        )
    }
}
