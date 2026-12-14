package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.novrin.parent.auth.SignIn
import org.novrin.parent.domain.ChildForm
import org.novrin.parent.domain.SubjectOption
import java.io.IOException

@Serializable data class ChildFullRow(
    val id: String,
    val name: String,
    @SerialName("birth_year") val birthYear: Int? = null,
    @SerialName("profile_type") val profileType: String,
    @SerialName("current_class_level") val classLevel: String,
)

@Serializable private data class ChildIdRow(@SerialName("child_id") val childId: String)
@Serializable private data class EnrolmentIdRow(val id: String)
@Serializable private data class SubjectIdRow(@SerialName("subject_id") val subjectId: String)

/** The Children tab: each child, their class's name and how many devices they have (not retired). */
data class ChildrenList(
    val children: List<ChildFullRow>,
    val levelNames: Map<String, String>,
    val deviceCounts: Map<String, Int>,
    val fetchedAtMs: Long,
    val fromCache: Boolean,
)

/** One child's page: details, their devices (as the website's child page lists them) and this session's subjects. */
data class ChildDetail(
    val child: ChildFullRow,
    val levelName: String,
    val devices: List<DeviceRow>,
    val released: Set<String>,
    val subjectIds: List<String>,
    val fetchedAtMs: Long,
    val fromCache: Boolean,
)

/** The add / edit form's choices: class levels in order, and the curriculum's subjects by name. */
data class ChildFormOptions(val levels: List<LevelRow>, val subjects: List<SubjectOption>)

sealed interface SaveOutcome {
    /** Saved; [childId] is the new child's id after an add (null after an edit, or if the answer was not an id). */
    data class Saved(val childId: String? = null) : SaveOutcome
    data class Failed(val message: String) : SaveOutcome
}

/** What the Children screens read and do; [ChildrenRepository] in the app, a fake in the screens' tests. */
interface ChildrenSource {
    fun list(): ChildrenList
    fun detail(id: String): ChildDetail?
    fun formOptions(): ChildFormOptions
    fun add(input: ChildForm.Input): SaveOutcome
    fun update(childId: String, input: ChildForm.Input): SaveOutcome
}

/** The website's Children pages and saveChild action (apps/parent/app/(app)/children), with the parent's own session. */
class ChildrenRepository(
    private val supabase: Supabase,
    private val cache: JsonCache,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : ChildrenSource {
    private val json = Json { ignoreUnknownKeys = true }

    override fun list(): ChildrenList {
        val now = nowMs()
        val parts = mutableListOf<Fetched>()
        fun fetch(key: String, path: String) = cache.fetchOrCached(key, now) { supabase.get(path) }.also { parts += it }.body
        val children = json.decodeFromString<List<ChildFullRow>>(fetch("children_child", "/rest/v1/child?select=id,name,birth_year,profile_type,current_class_level&order=created_at"))
        val levels = json.decodeFromString<List<LevelRow>>(fetch("class_level", "/rest/v1/class_level?select=code,name"))
        val devices = json.decodeFromString<List<ChildIdRow>>(fetch("children_device", "/rest/v1/device?select=child_id&owner_status=neq.retired"))
        return ChildrenList(
            children, levels.associate { it.code to it.name }, devices.groupingBy { it.childId }.eachCount(),
            parts.minOf { it.fetchedAtMs }, parts.any { it.fromCache },
        )
    }

    /** null when the child is gone (deleted, not this family's, or not an id). */
    override fun detail(id: String): ChildDetail? {
        if (!ChildForm.UUID_RE.matches(id)) return null
        val now = nowMs()
        val parts = mutableListOf<Fetched>()
        fun fetch(key: String, path: String) = cache.fetchOrCached("child_${id}_$key", now) { supabase.get(path) }.also { parts += it }.body
        val child = json.decodeFromString<List<ChildFullRow>>(
            fetch("row", "/rest/v1/child?select=id,name,birth_year,profile_type,current_class_level&id=eq.$id"),
        ).firstOrNull() ?: return null
        val level = json.decodeFromString<List<LevelRow>>(fetch("level", "/rest/v1/class_level?select=code,name&code=eq.${child.classLevel}")).firstOrNull()
        val devices = json.decodeFromString<List<DeviceRow>>(
            fetch("devices", "/rest/v1/device?select=id,child_id,platform,model,owner_status,last_seen,battery,protected&child_id=eq.$id&order=created_at"),
        )
        val released = json.decodeFromString<List<DeviceIdRow>>(fetch("released", "/rest/v1/command?select=device_id&kind=eq.release&status=eq.done"))
        val enrolment = json.decodeFromString<List<EnrolmentIdRow>>(
            fetch("enrolment", "/rest/v1/enrolment?select=id&child_id=eq.$id&session=eq.${ChildForm.CURRENT_SESSION}"),
        ).firstOrNull()
        val subjects = enrolment?.let {
            json.decodeFromString<List<SubjectIdRow>>(fetch("subjects", "/rest/v1/child_subject?select=subject_id&enrolment_id=eq.${it.id}")).map { s -> s.subjectId }
        }.orEmpty()
        return ChildDetail(
            child, level?.name ?: child.classLevel, devices, released.map { it.deviceId }.toSet(), subjects,
            parts.minOf { it.fetchedAtMs }, parts.any { it.fromCache },
        )
    }

    override fun formOptions(): ChildFormOptions {
        val now = nowMs()
        fun fetch(key: String, path: String) = cache.fetchOrCached(key, now) { supabase.get(path) }.body
        val levels = json.decodeFromString<List<LevelRow>>(fetch("form_class_level", "/rest/v1/class_level?select=code,name,ord&order=ord"))
        val subjects = json.decodeFromString<List<SubjectOption>>(
            fetch("form_subject", "/rest/v1/subject?select=id,class_level,code,name,category,choose_group&curriculum_id=eq.${ChildForm.CURRICULUM_ID}&order=name"),
        )
        return ChildFormOptions(levels, subjects)
    }

    /** One transaction on the server: child, active enrolment and subjects are all saved or none are. */
    override fun add(input: ChildForm.Input): SaveOutcome = saving("Could not add the child. Nothing was saved; please try again.") {
        val answer = json.parseToJsonElement(supabase.rpc("add_child", rpcArgs(null, input)))
        val id = (answer as? JsonPrimitive)?.takeIf { it.isString }?.content
        SaveOutcome.Saved(id?.takeIf { ChildForm.UUID_RE.matches(it) })
    }

    /** One transaction on the server: child, active enrolment's class and the subject diff are all saved or none are. */
    override fun update(childId: String, input: ChildForm.Input): SaveOutcome {
        if (!ChildForm.UUID_RE.matches(childId)) return SaveOutcome.Failed("Could not save the changes. Please try again.")
        return saving("Could not save the changes. Nothing was changed; please try again.") {
            supabase.rpc("update_child", rpcArgs(childId, input))
            SaveOutcome.Saved()
        }
    }

    /** Runs a save; a refusal is said in [failed]'s words, an unreachable server plainly. A lost session is rethrown. */
    private inline fun saving(failed: String, block: () -> SaveOutcome): SaveOutcome = try {
        block()
    } catch (e: SignedOutException) {
        throw e
    } catch (_: HttpException) {
        SaveOutcome.Failed(failed)
    } catch (_: IOException) {
        SaveOutcome.Failed(SignIn.OFFLINE)
    } catch (_: IllegalArgumentException) {
        SaveOutcome.Failed(failed)
    }

    companion object {
        /** The website's add_child (childId null) / update_child arguments, exactly. */
        fun rpcArgs(childId: String?, v: ChildForm.Input): JsonObject = buildJsonObject {
            if (childId != null) put("p_child_id", childId)
            put("p_name", v.name)
            put("p_birth_year", v.birthYear)
            put("p_profile", v.profileType)
            put("p_class_level", v.classLevel)
            put("p_session", ChildForm.CURRENT_SESSION)
            put("p_subject_ids", JsonArray(v.subjectIds.map(::JsonPrimitive)))
        }
    }
}
