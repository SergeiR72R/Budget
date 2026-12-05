package family.budget.core

import java.time.LocalDate

enum class Category(val title: String, val isSpending: Boolean = true) {
    HOUSING("Жильё"),
    LOANS("Кредиты и рассрочки"),
    INSURANCE("Страховки"),
    CHILD("Ребёнок"),
    TELECOM("Связь"),
    GROCERIES("Продукты"),
    DRUGSTORE("Дрогери и аптека"),
    CAR("Авто"),
    TRANSPORT("Транспорт"),
    ONLINE("Онлайн-покупки"),
    HOME_CLOTHES("Одежда и дом"),
    SUBSCRIPTIONS("Подписки"),
    LEISURE("Кафе и досуг"),
    TRAVEL("Путешествия"),
    CASH("Наличные"),
    FEES("Комиссии банка"),
    OTHER("Прочее"),
    TRANSFER("Переводы", isSpending = false),
    INCOME("Доход", isSpending = false),
}

/** Тип операции — «что это было», независимо от категории. */
enum class TxType(val title: String) {
    SALARY("Зарплата"),
    INCOMING_TRANSFER("Поступление"),
    DIRECT_DEBIT("Списание по договору"),
    CARD("Оплата картой"),
    TRANSFER("Перевод"),
    CASH_WITHDRAWAL("Снятие наличных"),
    CASH_DEPOSIT("Внесение наличных"),
    REFUND("Возврат"),
    BANK_FEE("Комиссия банка"),
    UNKNOWN("Операция"),
}

enum class TxSource { SMS, CSV, MANUAL }

/** Как была определена категория — чтобы показывать «проверьте» только там, где это нужно. */
enum class CategorySource { USER, LEARNED, RULE_PAYEE, RULE_PURPOSE, TYPE, PLANNED, AI, NONE }

data class Transaction(
    val id: String,
    /** Дата проводки (для SMS — дата получения). */
    val date: LocalDate,
    /** Со знаком: расход отрицательный. */
    val amountCents: Long,
    val payee: String,
    val purpose: String = "",
    val city: String = "",
    val type: TxType = TxType.UNKNOWN,
    val category: Category? = null,
    val categorySource: CategorySource = CategorySource.NONE,
    val confidence: Double = 0.0,
    val source: TxSource = TxSource.MANUAL,
    /** Остаток после операции — есть только в SMS. */
    val balanceAfterCents: Long? = null,
    /** Дата самой покупки по карте, если банк её сообщил. */
    val purchaseDate: LocalDate? = null,
    val pending: Boolean = false,
    val plannedId: String? = null,
    /** Идентификатор этой же операции в другом источнике (после склейки SMS со строкой выписки). */
    val altId: String? = null,
    /** Номинальная дата планового платежа, который закрыла эта операция. */
    val plannedDate: LocalDate? = null,
    /** Пользователь сам отвязал операцию от платежа плана — автоматически её больше не привязываем. */
    val noAutoLink: Boolean = false,
    /** Операция — только часть оплаты платежа плана: остаток по нему продолжает ждать в прогнозе. */
    val partial: Boolean = false,
) {
    /** Ключ платежа плана, к которому привязана операция (целиком или как часть), см. [ForecastEngine.key]. */
    val linkKey: String? get() = if (plannedId != null && plannedDate != null) ForecastEngine.key(plannedId, plannedDate) else null

    /** Ключ состоявшегося планового платежа для прогноза. Часть оплаты платёж не закрывает. */
    val settledKey: String? get() = if (partial) null else linkKey

    val isExpense: Boolean get() = amountCents < 0
    val needsReview: Boolean get() = category == null || confidence < Categorizer.REVIEW_THRESHOLD
}
