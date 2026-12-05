package family.budget.core

import kotlin.math.abs

/** Все суммы хранятся в центах (Long): никаких ошибок округления Double. */
object Money {
    /** "1.903,17" -> 190317, "-4,40" -> -440, "3559,11" -> 355911. Возвращает null, если это не сумма. */
    fun parseGerman(text: String): Long? {
        val s = text.trim().replace("\u00a0", "").replace(" ", "").removeSuffix("EUR").removeSuffix("€")
        val m = Regex("""^([+-]?)(\d{1,3}(?:\.\d{3})*|\d+)(?:,(\d{1,2}))?$""").matchEntire(s) ?: return null
        val euros = m.groupValues[2].replace(".", "").toLong()
        val centsPart = m.groupValues[3].let { if (it.length == 1) it + "0" else it }.ifEmpty { "0" }.toLong()
        val value = euros * 100 + centsPart
        return if (m.groupValues[1] == "-") -value else value
    }

    /** Ввод с клавиатуры: «275», «275,5», «275.50», «1 250» — всё понимаем как евро. */
    fun parseInput(text: String): Long? {
        val s = text.trim().replace(" ", "").replace("\u00a0", "")
        val normalized = if (Regex("""^[+-]?\d+\.\d{1,2}$""").matches(s)) s.replace('.', ',') else s
        return parseGerman(normalized)
    }

    /** Для разборов и сводок, где центы только мешают: 190317 -> "1 903 €". */
    fun round(cents: Long): String {
        val euros = (abs(cents) + 50) / 100
        val text = euros.toString().reversed().chunked(3).joinToString("\u00a0").reversed()
        return (if (cents < 0 && euros > 0) "−" else "") + text + "\u00a0€"
    }

    /** 190317 -> "1 903,17 €" */
    fun format(cents: Long, withSign: Boolean = false): String {
        val a = abs(cents)
        val euros = (a / 100).toString().reversed().chunked(3).joinToString("\u00a0").reversed()
        val sign = when {
            cents < 0 -> "−"
            withSign && cents > 0 -> "+"
            else -> ""
        }
        return "$sign$euros,${(a % 100).toString().padStart(2, '0')}\u00a0€"
    }
}
