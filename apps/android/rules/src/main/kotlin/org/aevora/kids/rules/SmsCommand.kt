package org.aevora.kids.rules

import java.math.BigInteger

/** SHARED_RULES.md section 1.3: `AEVORA <COMMAND> [ARGUMENT] <CODE>`. */
enum class SmsCommand { LOCK, UNLOCK, BEDTIME, BONUS, DATA, STATUS }

enum class ParseStatus(val wire: String) {
    OK("ok"),
    NOT_AEVORA("not_aevora"),
    UNKNOWN_COMMAND("unknown_command"),
    BAD_ARGUMENT("bad_argument"),
    BAD_CODE_FORMAT("bad_code_format"),
}

/** [command], [argument] and [code] are set only when [status] is OK; [argument] is null for commands without one. */
data class SmsParseResult(
    val status: ParseStatus,
    val command: SmsCommand? = null,
    val argument: String? = null,
    val code: String? = null,
)

object SmsParser {
    // (?U): Unicode whitespace, matching JavaScript's \s in the reference implementation.
    private val SPACES = Regex("(?U)\\s+")
    private val CODE = Regex("[0-9]{6}")
    private val DIGITS = Regex("[0-9]+")
    private val PLUS_DIGITS = Regex("\\+([0-9]+)")
    private val NO_ARGUMENT = setOf(SmsCommand.LOCK, SmsCommand.UNLOCK, SmsCommand.BEDTIME, SmsCommand.STATUS)

    fun parse(text: String): SmsParseResult {
        val tok = text.trim().split(SPACES)
        if (tok.isEmpty() || tok[0].uppercase() != "AEVORA") return SmsParseResult(ParseStatus.NOT_AEVORA)
        if (tok.size < 2) return SmsParseResult(ParseStatus.UNKNOWN_COMMAND)
        val cmd = SmsCommand.entries.firstOrNull { it.name == tok[1].uppercase() }
            ?: return SmsParseResult(ParseStatus.UNKNOWN_COMMAND)
        val code = tok.last()
        if (tok.size < 3 || !CODE.matches(code)) return SmsParseResult(ParseStatus.BAD_CODE_FORMAT)
        val args = tok.subList(2, tok.size - 1)
        if (cmd in NO_ARGUMENT) {
            return if (args.isEmpty()) SmsParseResult(ParseStatus.OK, cmd, null, code) else bad()
        }
        if (args.size != 1) return bad()
        val a = args[0].uppercase()
        if (cmd == SmsCommand.BONUS) {
            if (!DIGITS.matches(a)) return bad()
            val n = BigInteger(a)
            return if (n in 1..240) SmsParseResult(ParseStatus.OK, cmd, n.toString(), code) else bad()
        }
        // DATA
        if (a == "ON" || a == "OFF") return SmsParseResult(ParseStatus.OK, cmd, a, code)
        val m = PLUS_DIGITS.matchEntire(a)
        if (m != null) {
            val n = BigInteger(m.groupValues[1])
            if (n in 1..2048) return SmsParseResult(ParseStatus.OK, cmd, "+$n", code)
        }
        return bad()
    }

    private fun bad() = SmsParseResult(ParseStatus.BAD_ARGUMENT)

    private operator fun IntRange.contains(n: BigInteger): Boolean =
        n >= BigInteger.valueOf(first.toLong()) && n <= BigInteger.valueOf(last.toLong())
}
