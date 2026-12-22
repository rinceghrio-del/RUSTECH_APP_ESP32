package com.example.facerobot

/** Ginagawang English words ang LAHAT ng numero bago ipasa sa TTS (hal. "-25.3" -> "negative twenty five point three"). */
object SpeechNumbers {
    private val ones = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    private fun words(n: Long): String = when {
        n < 20 -> ones[n.toInt()]
        n < 100 -> tens[(n / 10).toInt()] + if (n % 10 == 0L) "" else " " + ones[(n % 10).toInt()]
        n < 1_000 -> ones[(n / 100).toInt()] + " hundred" + rest(n % 100)
        n < 1_000_000 -> words(n / 1_000) + " thousand" + rest(n % 1_000)
        n < 1_000_000_000 -> words(n / 1_000_000) + " million" + rest(n % 1_000_000)
        else -> words(n / 1_000_000_000) + " billion" + rest(n % 1_000_000_000)
    }

    private fun rest(n: Long) = if (n == 0L) "" else " " + words(n)

    private fun digits(s: String) = s.map { ones[it - '0'] }.joinToString(" ")

    /** May leading zero (cellphone) o sobrang haba -> isa-isang digit. */
    private fun whole(s: String): String =
        if ((s.length > 1 && s[0] == '0') || s.length > 12) digits(s) else words(s.toLong())

    private val peso = Regex("(?:₱|\\bPHP(?=\\s?\\d))\\s?(\\d[\\d,]*(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    private val thousands = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
    private val time = Regex("(?<![\\d:])([01]?\\d|2[0-3]):([0-5]\\d)(?![\\d:])(\\s?[AaPp]\\.?[Mm]\\b)?")
    private val dotted = Regex("\\d+(?:\\.\\d+){2,}")          // IP address o version
    private val ordinal = Regex("(?<![\\d.])(\\d{1,9})(st|nd|rd|th)\\b", RegexOption.IGNORE_CASE)
    private val number = Regex("((?<![\\p{L}\\d])[-−])?(\\d+)(?:\\.(\\d+))?")

    private fun ordinalWords(n: Long): String {
        val w = words(n)
        val head = w.substringBeforeLast(' ', "")
        val last = w.substringAfterLast(' ')
        val o = when (last) {
            "one" -> "first"; "two" -> "second"; "three" -> "third"; "five" -> "fifth"
            "eight" -> "eighth"; "nine" -> "ninth"; "twelve" -> "twelfth"
            else -> if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        }
        return if (head.isEmpty()) o else "$head $o"
    }

    fun toEnglish(text: String): String {
        if (text.none { it in '0'..'9' }) return text
        var s = thousands.replace(text, "")
        s = peso.replace(s) { "${it.groupValues[1]} pesos" }
        s = s.replace(Regex("(?<=\\d)\\s?%"), " percent")
            .replace(Regex("(?<=\\d)\\s?°\\s?C\\b"), " degrees Celsius")
        s = time.replace(s) {
            val h = words(it.groupValues[1].toLong())
            val m = it.groupValues[2].toInt()
            val ap = it.groupValues[3]
            val mm = when {
                m == 0 -> if (ap.isEmpty()) " o'clock" else ""
                m < 10 -> " oh " + ones[m]
                else -> " " + words(m.toLong())
            }
            h + mm + ap
        }
        s = dotted.replace(s) { m -> m.value.split(".").joinToString(" dot ") { whole(it) } }
        s = ordinal.replace(s) { ordinalWords(it.groupValues[1].toLong()) }

        // Ang natitirang numero; lagyan ng space kung nakadikit sa letra (ESP32 -> ESP thirty two)
        val src = s
        return number.replace(src) { m ->
            val sign = if (m.groupValues[1].isEmpty()) "" else "negative "
            val frac = m.groupValues[3]
            val body = sign + whole(m.groupValues[2]) + if (frac.isEmpty()) "" else " point " + digits(frac)
            val before = if (m.range.first > 0 && src[m.range.first - 1].isLetter()) " " else ""
            val after = if (m.range.last + 1 < src.length && src[m.range.last + 1].isLetter()) " " else ""
            before + body + after
        }
    }
}
