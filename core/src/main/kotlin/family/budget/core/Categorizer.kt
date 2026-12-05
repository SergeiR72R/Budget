package family.budget.core

data class CategoryGuess(val category: Category?, val source: CategorySource, val confidence: Double)

/** Правило базы: шаблон названия получателя и/или шаблон назначения платежа. */
data class CategoryRule(val category: Category, val payee: Regex? = null, val purpose: Regex? = null)

/**
 * Определение категории по цепочке: правка пользователя -> выученные получатели -> тип операции ->
 * база по названию -> база по назначению платежа. Всё, что не нашлось, уходит в ИИ (см. [AiCategorizer]).
 *
 * @param learned выученные соответствия «ключ получателя -> категория» (исправления пользователя и ответы ИИ)
 */
class Categorizer(
    private val learned: Map<String, Category> = emptyMap(),
    private val rules: List<CategoryRule> = DefaultRules.all,
) {
    fun categorize(tx: Transaction): CategoryGuess {
        when (tx.type) {
            TxType.SALARY -> return CategoryGuess(Category.INCOME, CategorySource.TYPE, 1.0)
            TxType.CASH_WITHDRAWAL -> return CategoryGuess(Category.CASH, CategorySource.TYPE, 1.0)
            TxType.BANK_FEE -> return CategoryGuess(Category.FEES, CategorySource.TYPE, 1.0)
            TxType.CASH_DEPOSIT -> return CategoryGuess(Category.TRANSFER, CategorySource.TYPE, 1.0)
            else -> {}
        }
        val key = payeeKey(tx.payee)
        lookupLearned(key)?.let { return CategoryGuess(it, CategorySource.LEARNED, 0.97) }

        val payee = tx.payee.uppercase()
        val purpose = tx.purpose.uppercase()
        rules.firstOrNull { it.payee?.containsMatchIn(payee) == true }
            ?.let { return CategoryGuess(it.category, CategorySource.RULE_PAYEE, 0.92) }
        rules.firstOrNull { it.purpose != null && purpose.isNotEmpty() && it.purpose.containsMatchIn(purpose) }
            ?.let { return CategoryGuess(it.category, CategorySource.RULE_PURPOSE, 0.85) }

        if (tx.amountCents > 0) {
            // Возврат относится к той же категории, что и покупка; если её не узнали — это просто поступление.
            val category = if (tx.type == TxType.REFUND) Category.ONLINE else Category.INCOME
            return CategoryGuess(category, CategorySource.TYPE, 0.6)
        }
        return CategoryGuess(null, CategorySource.NONE, 0.0)
    }

    fun apply(tx: Transaction): Transaction {
        if (tx.categorySource == CategorySource.USER || tx.categorySource == CategorySource.PLANNED) return tx
        val g = categorize(tx)
        return tx.copy(category = g.category, categorySource = g.source, confidence = g.confidence)
    }

    /** SMS обрезает название до 9 символов, поэтому выученный ключ ищем и по началу строки. */
    private fun lookupLearned(key: String): Category? {
        if (key.isEmpty()) return null
        learned[key]?.let { return it }
        if (key.length < MIN_PREFIX) return null
        return learned.entries.firstOrNull { (k, _) -> k.length >= MIN_PREFIX && (k.startsWith(key) || key.startsWith(k)) }?.value
    }

    companion object {
        /** Ниже этой уверенности операция помечается «проверьте». */
        const val REVIEW_THRESHOLD = 0.8
        const val MIN_PREFIX = 6

        /**
         * Ключ получателя: верхний регистр, без номеров филиалов, кодов заказа и знаков.
         * «AMAZON. AB1CD2EF3» и «Amazon.de» дают один ключ, «REWE Markt 4711» и «REWE MARKT» — тоже.
         */
        fun payeeKey(payee: String): String = payee.uppercase()
            .substringBefore('/')
            .replace(Regex("""[*.,_+:;'"()#-]"""), " ")
            .split(Regex("""\s+"""))
            .filter { w -> w.isNotEmpty() && w.none { it.isDigit() } }
            .joinToString(" ")
            .replace(Regex("""^(PAYPAL|SUMUP|ZETTLE|WL|LS|PP)\s+"""), "")
            .replace(Regex("""\s+(DE|GMBH|AG|SE|KG|OHG|EV|UG|CO|SAGT DANKE|SAGT VIELEN DANK)(?=\s|$)"""), "")
            .trim()
    }
}

/**
 * Встроенная база: общеизвестные магазины и сервисы Германии плюс типовые формулировки назначения платежа.
 * Личные получатели (арендодатель, репетитор) сюда не попадают — они выучиваются на устройстве.
 */
object DefaultRules {
    private fun r(p: String) = Regex(p)

    val all: List<CategoryRule> = listOf(
        CategoryRule(Category.SUBSCRIPTIONS, r("""GOOGLE|YOUTUBE|SPOTIFY|NETFLIX|DISNEY\s?PLUS|XBOX|MICROSOFT|PLAYSTATION|NINTENDO|ANTHROPIC|OPENAI|CHATGPT|COURSERA|BOOSTY|PATREON|APPLE[ .]COM|ICLOUD|AUDIBLE|DAZN|WOW TV|KWORK|NVIDIA|ADOBE|DROPBOX|DUOLINGO|PRIME VIDEO""")),
        CategoryRule(Category.LOANS, r("""KLARNA|PAIR FINANCE|RIVERTY|AFTERPAY|EOS |INKASSO|VISA-KREDITKARTE|KREDITKARTE|TARGOBANK|SANTANDER CONSUMER|CONSORS FINANZ|RECHTSANW"""), r("""DARLEHEN|KREDITRATE|TILGUNG|RATENZAHLUNG|BILLCOLL""")),
        CategoryRule(Category.INSURANCE, r("""VERSICHERUNG|AGILA|DEVK|WERTGARANTIE|DOCURA|CARE CONCEPT|ALLIANZ|HUK|ERGO |AXA |GENERALI|DEBEKA|SIGNAL IDUNA|GOTHAER|R\+V|COSMOS|WGV|ADAC"""), r("""VERSICHERUNG|BEITRAGSRECHNUNG""")),
        CategoryRule(Category.HOUSING, r("""VATTENFALL|E\.ON|EON ENERGIE|ENBW|MVV|STADTWERKE|RUNDFUNK|MIETERVEREIN|YELLO|EPRIMO|TECHEM|ISTA |HAUSVERWALTUNG|WOHNBAU|VONOVIA|GBG """), r("""\bMIETE\b|NEBENKOSTEN|STROM|\bGAS\b|ABSCHLAG|HAUSGELD""")),
        CategoryRule(Category.TELECOM, r("""VODAFONE|TELEKOM|TELEFONICA|\bO2\b|1&1|1UND1|CONGSTAR|ALDI TALK|LEBARA|LYCAMOBILE|FREENET|KLARMOBIL|PYUR|UNITYMEDIA"""), r("""TARIFRECHNUNG|FESTNETZ|MOBILFUNK""")),
        CategoryRule(Category.CHILD, r("""MUSIKSCHULE|KINDERPARK|KINDERGARTEN|\bKITA\b|ABENDAKADEMIE|VOLKSHOCH|GOETHE-INSTITUT|NACHHILFE|SPIELWAREN|SMYTHS|\bLEGO\b"""), r("""\bKITA\b|KURSGEB|UNTERRICHT|SCHULE|ESSENGEB|ESSENSGELD|FRUEHSTUECKSGELD|FRÜHSTÜCKSGELD|BETREUUNG|GITARRE|KLAVIER""")),
        CategoryRule(Category.GROCERIES, r("""MARKTKAUF|\bALDI\b|\bREWE\b|KAUFLAND|\bPENNY\b|\bLIDL\b|\bNETTO\b|MIX MARKT|EDEKA|\bNORMA\b|\bREAL\b|GLOBUS|TEGUT|ALNATURA|DENNS|MONOPRIX|AUCHAN|CARREFOUR|MIGROS|\bCOOP\b|SCHECK.?IN|BAECKER|BÄCKER|BACKHAUS|GRIMMINGER|GOERTZ|METZGER|OBSTBAU|GETRAENKE|GETRÄNKE|NAHKAUF|BIOMARKT""")),
        CategoryRule(Category.DRUGSTORE, r("""^DM\b|DM[ -]?DROG|ROSSMANN|MUELLER|MÜLLER|APOTHEKE|BUDNI|DOUGLAS|PARFUM|SHOP APOTHEKE|DOCMORRIS""")),
        CategoryRule(Category.CAR, r("""\bARAL\b|\bESSO\b|\bSHELL\b|\bJET\b|TOTALENERGIES|\bTOTAL\b|\bENI\b|\bAGIP\b|\bAVIA\b|\bBFT\b|\bOMV\b|\bHEM\b|MINERA|TANKSTELLE|TANKST|CARBU|PARKHAUS|PARKEN|EASYPARK|PARCLICK|PARKSTER|^PH |APCOA|CONTIPARK|SANEF|AUTOBAHN|\bATU\b|WASCHSTR|WASCHPARK|KFZ|TUEV|TÜV|DEKRA"""), r("""KFZ-STEUER|KRAFTFAHRZEUGSTEUER""")),
        CategoryRule(Category.TRANSPORT, r("""DB VERTRIEB|DEUTSCHE BAHN|\bRNV\b|VERKEHR|\bVRN\b|\bFLIX|\bUBER\b|\bBOLT\b|FREE ?NOW|GET TAXI|\bTAXI\b|NAVIGO|TRANSPORT|\bTIER\b|\bLIME\b|NEXTBIKE"""), r("""DEUTSCHLANDTICKET|\bABO\b""")),
        CategoryRule(Category.TRAVEL, r("""AIRBNB|BOOKING\.COM|BOOKING COM|\bAVIS\b|\bSIXT\b|EUROPCAR|HERTZ|MIETWAGEN|RYANAIR|EUROWINGS|LUFTHANSA|WIZZ|EASYJET|TURKISH AIR|PEGASUS|KISSANDFLY|CITYTRAVEL|\bHOTEL|HOSTEL|SEILBAHN|EXPEDIA|TRIP\.COM|OPODO|CHECK24|\bC24\b|FRAPORT""")),
        CategoryRule(Category.ONLINE, r("""AMAZON|AMZN|ALIEXPRESS|\bTEMU\b|\bEBAY\b|KLEINANZEIG|ZALANDO|\bSHEIN\b|\bOTTO\b|GALAXUS|LIMANGO|HM\.COM|ABOUT ?YOU|\bETSY\b|VINTED|MEDIAMARKT|MEDIA MARKT|SATURN|THALIA""")),
        CategoryRule(Category.HOME_CLOTHES, r("""^KIK\b|\bTEDI\b|H\+M|H&M|ERNSTING|\bTAKKO\b|\bACTION\b|BAUHAUS|HORNBACH|\bOBI\b|\bIKEA\b|\bJYSK\b|GALERIA|SCHUH|DEICHMANN|EUROSHOP|WOOLWORTH|FOOT LOCKER|UNIQLO|NEW ?YORKER|PRIMARK|\bC\+A\b|\bC&A\b|TK ?MAXX|DECATHLON|INTERSPORT|FUTTERHAUS|FRESSNAPF|\bZARA\b|DEPOT""")),
        CategoryRule(Category.LEISURE, r("""MCDON|BURGER KING|\bKFC\b|FIVE GUYS|SUBWAY|\bCAFE\b|CAFFE|CAFÉ|\bEIS|RISTO|PIZZ|RESTAURANT|GASTRO|BISTRO|IMBISS|DOENER|DÖNER|KEBAB|SUSHI|STARBUCKS|LIEFERANDO|\bWOLT\b|EVENTIM|TICKETMASTER|CINEPLEX|CINEMAXX|\bKINO\b|\bZOO\b|FITNESS|MCFIT|SCHWIMMBAD|THERME|MUSEUM|BOWLING|TRAMPOLIN""")),
    )
}

/**
 * ИИ-подсказка для получателей, которых нет в базе. Чистые функции: сетевой вызов делает приложение.
 * В запрос уходят только названия и города магазинов — ни сумм, ни имён, ни IBAN.
 */
object AiCategorizer {
    data class Answer(val index: Int, val category: Category, val confidence: Double)

    private val allowed = Category.entries.filter { it.isSpending }

    fun buildPrompt(payees: List<Pair<String, String>>): String = buildString {
        append("Ты классифицируешь получателей платежей из выписки немецкого банка (семья с ребёнком). ")
        append("Для каждой строки «название | город» выбери ровно одну категорию из списка: ")
        append(allowed.joinToString(", ") { "${it.name} (${it.title})" })
        append(". Если не уверен — OTHER с низкой уверенностью. ")
        append("Ответь только JSON-объектом вида {\"items\":[{\"i\":0,\"cat\":\"GROCERIES\",\"conf\":0.9}]} без пояснений.\n")
        payees.forEachIndexed { i, (name, city) -> append(i).append(". ").append(name).append(" | ").append(city).append('\n') }
    }

    /** Терпимый разбор ответа: берёт каждый объект {...} с полями i/cat/conf, игнорируя всё, что модель дописала вокруг. */
    fun parseAnswer(text: String, count: Int): List<Answer> {
        val index = Regex(""""i"\s*:\s*(\d+)""")
        val cat = Regex(""""cat"\s*:\s*"([A-Za-z_]+)"""")
        val conf = Regex(""""conf"\s*:\s*([0-9.]+)""")
        return Regex("""\{[^{}]*\}""").findAll(text).mapNotNull { m ->
            val i = index.find(m.value)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0 until count } ?: return@mapNotNull null
            val name = cat.find(m.value)?.groupValues?.get(1)?.uppercase() ?: return@mapNotNull null
            val category = allowed.firstOrNull { it.name == name } ?: return@mapNotNull null
            Answer(i, category, conf.find(m.value)?.groupValues?.get(1)?.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 0.5)
        }.distinctBy { it.index }.toList()
    }
}
