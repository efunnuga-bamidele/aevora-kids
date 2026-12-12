package org.aevora.kids.rules

/** SHARED_RULES.md section 1.3: compare numbers in E.164 Nigerian form (0803... and 234803... become +234803...). */
object Phone {
    private val SEPARATORS = Regex("[\\s\\-()]")
    private val NON_DIGITS = Regex("[^0-9]")

    fun normalise(raw: String): String {
        var d = raw.replace(SEPARATORS, "")
        if (d.startsWith("+")) return "+" + d.substring(1).replace(NON_DIGITS, "")
        d = d.replace(NON_DIGITS, "")
        if (d.startsWith("234")) return "+$d"
        if (d.startsWith("0") && d.length == 11) return "+234" + d.substring(1)
        return "+$d"
    }
}
