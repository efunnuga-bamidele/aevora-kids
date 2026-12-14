package org.novrin.parent.auth

import org.novrin.parent.data.HttpException
import org.novrin.parent.data.Supabase
import java.io.IOException

/** Sign-in with the code from the sign-in email, with the website's checks and wording (apps/parent/app/login/actions.ts). */
class SignIn(private val supabase: Supabase) {
    sealed interface Result {
        data class Sent(val email: String) : Result
        data object SignedIn : Result
        data class Error(val message: String) : Result
    }

    fun sendCode(rawEmail: String): Result {
        val email = rawEmail.trim().lowercase()
        if (!validEmail(email)) return Result.Error("Enter a valid email address.")
        return try {
            supabase.sendCode(email)
            Result.Sent(email)
        } catch (e: HttpException) {
            if (e.errorCode == "over_email_send_rate_limit") {
                Result.Error("Too many sign-in emails were sent this hour. Please wait up to an hour, then try again. If you already have a code from the last hour, you can use that one.")
            } else {
                Result.Error("We could not send the email. Please try again in a minute.")
            }
        } catch (_: IOException) {
            Result.Error(OFFLINE)
        }
    }

    fun verify(email: String, rawCode: String): Result {
        val code = rawCode.replace(Regex("\\s+"), "")
        if (!Regex("^\\d{6}$").matches(code)) return Result.Error("Enter the 6 digits from the email.")
        if (!validEmail(email)) return Result.Error("Ask for a new sign-in email, then try again.")
        return try {
            supabase.verifyCode(email, code)
            Result.SignedIn
        } catch (_: HttpException) {
            // Supabase answers otp_expired for a wrong code as well as an old one, so one message covers both.
            Result.Error("That code did not work. It may be mistyped, used already or too old. Check the 6 digits, or ask for a new sign-in email.")
        } catch (_: IOException) {
            Result.Error(OFFLINE)
        } catch (_: Exception) {
            // Keeping the session failed (a Keystore error on this phone) or Supabase's answer could not be read.
            Result.Error(NOT_KEPT)
        }
    }

    companion object {
        const val NOT_KEPT = "Could not save your sign-in on this phone. Please try again."
        const val OFFLINE = "Novrin Parent can't reach the internet. Check your Wi-Fi or mobile data, then try again."
        private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        fun validEmail(email: String) = EMAIL.matches(email) && email.length <= 254
    }
}
