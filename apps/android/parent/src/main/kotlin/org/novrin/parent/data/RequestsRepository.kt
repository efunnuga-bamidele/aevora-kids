package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.novrin.parent.auth.SignIn
import org.novrin.parent.domain.Requests
import java.io.IOException
import java.time.Instant

@Serializable data class RequestItem(
    val id: String,
    @SerialName("child_id") val childId: String,
    val kind: String,
    val detail: JsonObject? = null,
    val status: String = "pending",
    @SerialName("created_at") val createdAt: String,
    @SerialName("decided_at") val decidedAt: String? = null,
)

/** The Requests tab: what is waiting (oldest first), the last 20 decided, and each child's name. */
data class RequestsPage(val names: Map<String, String>, val pending: List<RequestItem>, val decided: List<RequestItem>)

/** A decision's result: the website's notice words, and whether it is an error. */
data class Decision(val message: String, val error: Boolean)

/** What the Requests tab and the background check read and do; [RequestsRepository] in the app, a fake in tests. */
interface RequestsSource {
    fun load(): RequestsPage
    fun decide(id: String, approve: Boolean): Decision
}

@Serializable private data class DecidedRow(@SerialName("child_id") val childId: String, val kind: String, val detail: JsonObject? = null)
@Serializable private data class ParentIdRow(val id: String)
@Serializable private data class ActiveDeviceRow(val id: String, val platform: String? = null)

/** The website's Requests page and its decideRequest action (apps/parent/app/(app)/requests), with the parent's own session. */
class RequestsRepository(
    private val supabase: Supabase,
    private val devices: DevicesSource,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : RequestsSource {
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): RequestsPage {
        val children = json.decodeFromString<List<ChildNameRow>>(supabase.get("/rest/v1/child?select=id,name"))
        val pending = json.decodeFromString<List<RequestItem>>(
            supabase.get("/rest/v1/request?select=id,child_id,kind,detail,created_at&status=eq.pending&order=created_at"),
        )
        val decided = json.decodeFromString<List<RequestItem>>(
            supabase.get("/rest/v1/request?select=id,child_id,kind,detail,status,created_at,decided_at&status=neq.pending&order=decided_at.desc&limit=20"),
        )
        return RequestsPage(children.associate { it.id to it.name }, pending, decided)
    }

    /**
     * Records the decision on a still-pending request only (a double tap or a second parent cannot decide it twice).
     * Approving more_time / more_data then sends bonus / data add to each active device of the child that has not had it
     * yet; if any fails the request goes back to pending so the parent can try again, with the devices that did get it
     * recorded in detail.sent_to so trying again does not send them a second bonus. Approving install_app sends
     * approve_install the same way, to the child's active Android phones only; with none, it is approved with a note
     * saying there is no phone to send it to. Keep in step with the website's
     * decideRequest (apps/parent/app/(app)/requests/actions.ts).
     */
    override fun decide(id: String, approve: Boolean): Decision = try {
        val userId = supabase.session()?.userId ?: throw SignedOutException()
        val parent = json.decodeFromString<List<ParentIdRow>>(supabase.get("/rest/v1/parent?select=id&auth_user_id=eq.$userId")).firstOrNull()
            ?: return Decision(Requests.ERROR, true)
        val body = buildJsonObject {
            put("status", if (approve) "approved" else "denied")
            put("decided_by", parent.id)
            put("decided_at", Instant.ofEpochMilli(nowMs()).toString())
        }
        val row = json.decodeFromString<List<DecidedRow>>(
            supabase.patch("/rest/v1/request?id=eq.$id&status=eq.pending&select=child_id,kind,detail", body.toString(), prefer = "return=representation"),
        ).firstOrNull()
        when {
            row == null -> Decision(Requests.ALREADY, false)
            !approve -> Decision(Requests.DENIED, false)
            else -> {
                val cmd = Requests.approvalCommand(row.kind, row.detail)
                val already = Requests.sentTo(row.detail)
                if (cmd == null && row.kind == "install_app") return Decision(Requests.NOTHING_TO_SEND, false)
                val sent = if (cmd == null) null else sendToActive(row.childId, cmd, already)
                if (sent == null || sent.ok) {
                    Decision(if (sent?.none == true) Requests.NO_PHONE else Requests.APPROVED, false)
                } else {
                    val sentTo = JsonArray((already + sent.done).distinct().map(::JsonPrimitive))
                    val back = buildJsonObject {
                        put("status", "pending"); put("decided_by", JsonNull); put("decided_at", JsonNull)
                        put("detail", JsonObject(row.detail.orEmpty() + (Requests.SENT_TO to sentTo)))
                    }
                    supabase.patch("/rest/v1/request?id=eq.$id&status=eq.approved", back.toString(), prefer = "return=minimal")
                    Decision(if (Requests.androidOnly(cmd!!)) Requests.SEND_FAILED_INSTALL else Requests.SEND_FAILED, true)
                }
            }
        }
    } catch (e: SignedOutException) {
        throw e
    } catch (_: HttpException) {
        Decision(Requests.ERROR, true)
    } catch (_: IOException) {
        Decision(SignIn.OFFLINE, true)
    } catch (_: IllegalArgumentException) {
        Decision(Requests.ERROR, true)
    }

    /**
     * What [sendToActive] did: [ok] when every device it tried got the command, [done] the ids that got it, [none] when an
     * Android-only command had no active Android phone to go to.
     */
    private class Sent(val ok: Boolean, val done: List<String>, val none: Boolean = false)

    /**
     * Sends the command to every active device of the child not in [skip] (none left is fine), Android phones only for
     * an Android-only kind. Every device is tried.
     */
    private fun sendToActive(childId: String, cmd: Requests.Command, skip: List<String>): Sent {
        val androidOnly = Requests.androidOnly(cmd)
        val all = try {
            val rows = json.decodeFromString<List<ActiveDeviceRow>>(
                supabase.get("/rest/v1/device?select=${if (androidOnly) "id,platform" else "id"}&child_id=eq.$childId&owner_status=eq.active"),
            )
            rows.filter { !androidOnly || it.platform == "android" }.map { it.id }
        } catch (e: SignedOutException) {
            throw e
        } catch (_: Exception) {
            return Sent(false, emptyList())
        }
        if (androidOnly && all.isEmpty()) return Sent(true, emptyList(), none = true)
        val ids = all.filterNot { it in skip }
        // One device failing, even unexpectedly, must not make us forget the ones that got it (a retry would give them the bonus twice).
        val done = ids.filter {
            try {
                devices.sendCommand(it, cmd.kind, cmd.input) is Outcome.Done
            } catch (e: SignedOutException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        return Sent(done.size == ids.size, done)
    }
}
