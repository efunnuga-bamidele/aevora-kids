package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.novrin.parent.auth.SignIn
import org.novrin.parent.domain.ParentNumbers
import java.io.IOException

@Serializable data class ParentNumber(
    val id: String,
    val phone: String,
    @SerialName("can_send_sms_commands") val canSendSmsCommands: Boolean = false,
)

/** What the Settings page reads and does; [SettingsRepository] in the app, a fake in the screen's tests. */
interface SettingsSource {
    /** The family's parent numbers, by phone. */
    fun numbers(): List<ParentNumber>
    /** Adds a number; an error Decision carries the website's words (a bad number, a duplicate, or a failed write). */
    fun add(raw: String, canSendSmsCommands: Boolean): Decision
    fun setSmsCommands(id: String, can: Boolean): Decision
    fun remove(id: String): Decision
}

@Serializable private data class FamilyRow(@SerialName("family_id") val familyId: String)
@Serializable private data class FamilyIdRow(val id: String)

/**
 * The website's Settings page and its actions (apps/parent/app/(app)/settings): parent_number rows of the parent's
 * family. Phones read parent_number when they sync rules, so after each change every active device in the family is
 * sent apply_rules; the notice says whether they could all be told now.
 */
class SettingsRepository(private val supabase: Supabase, private val devices: DevicesSource) : SettingsSource {
    private val json = Json { ignoreUnknownKeys = true }

    override fun numbers(): List<ParentNumber> =
        json.decodeFromString(supabase.get("/rest/v1/parent_number?select=id,phone,can_send_sms_commands&order=phone"))

    override fun add(raw: String, canSendSmsCommands: Boolean): Decision {
        val phone = when (val p = ParentNumbers.parse(raw)) {
            is ParentNumbers.Parsed.Error -> return Decision(p.message, true)
            is ParentNumbers.Parsed.Ok -> p.phone
        }
        return writing(ParentNumbers.ADD_FAILED) { familyId ->
            val body = buildJsonObject { put("family_id", familyId); put("phone", phone); put("can_send_sms_commands", canSendSmsCommands) }
            try {
                supabase.post("/rest/v1/parent_number", body.toString(), prefer = "return=minimal")
            } catch (e: HttpException) {
                if (e.errorCode == "23505") return@writing Decision(ParentNumbers.DUPLICATE, true)
                throw e
            }
            changed(ParentNumbers.SAVED, ParentNumbers.SAVED_OFFLINE)
        }
    }

    override fun setSmsCommands(id: String, can: Boolean): Decision = writing(ParentNumbers.ERROR) { familyId ->
        val body = buildJsonObject { put("can_send_sms_commands", can) }
        supabase.patch("/rest/v1/parent_number?id=eq.$id&family_id=eq.$familyId", body.toString(), prefer = "return=minimal")
        changed(ParentNumbers.SAVED, ParentNumbers.SAVED_OFFLINE)
    }

    override fun remove(id: String): Decision = writing(ParentNumbers.ERROR) { familyId ->
        supabase.delete("/rest/v1/parent_number?id=eq.$id&family_id=eq.$familyId", prefer = "return=minimal")
        changed(ParentNumbers.REMOVED, ParentNumbers.REMOVED_OFFLINE)
    }

    private fun changed(ok: String, offline: String) = Decision(if (tellFamilyDevices()) ok else offline, false)

    /** Runs [block] with the parent's family id; a failed request becomes [failed] (or the offline words), never a throw. */
    private fun writing(failed: String, block: (String) -> Decision): Decision = try {
        val userId = supabase.session()?.userId ?: throw SignedOutException()
        val family = json.decodeFromString<List<FamilyRow>>(supabase.get("/rest/v1/parent?select=family_id&auth_user_id=eq.$userId")).firstOrNull()
        if (family == null) Decision(failed, true) else block(family.familyId)
    } catch (e: SignedOutException) {
        throw e
    } catch (_: HttpException) {
        Decision(failed, true)
    } catch (_: IOException) {
        Decision(SignIn.OFFLINE, true)
    } catch (_: IllegalArgumentException) {
        Decision(failed, true)
    }

    /** apply_rules to every active device of every child in the family; true when all were queued (or there are none). Every device is tried. */
    private fun tellFamilyDevices(): Boolean = try {
        val children = json.decodeFromString<List<FamilyIdRow>>(supabase.get("/rest/v1/child?select=id"))
        if (children.isEmpty()) {
            true
        } else {
            json.decodeFromString<List<FamilyIdRow>>(
                supabase.get("/rest/v1/device?select=id&child_id=in.(${children.joinToString(",") { it.id }})&owner_status=eq.active"),
            ).map { devices.sendCommand(it.id, "apply_rules") is Outcome.Done }.all { it }
        }
    } catch (e: SignedOutException) {
        throw e
    } catch (_: Exception) {
        false
    }
}
