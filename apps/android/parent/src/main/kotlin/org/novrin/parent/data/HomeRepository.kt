package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.novrin.parent.domain.Devices

@Serializable data class ParentRow(val id: String, @SerialName("family_id") val familyId: String, val name: String)

@Serializable data class ChildRow(
    val id: String,
    val name: String,
    @SerialName("profile_type") val profileType: String,
    @SerialName("current_class_level") val classLevel: String,
)

@Serializable data class LevelRow(val code: String, val name: String)

@Serializable data class DeviceRow(
    val id: String,
    @SerialName("child_id") val childId: String,
    val platform: String,
    val model: String? = null,
    @SerialName("owner_status") val ownerStatus: String,
    @SerialName("last_seen") val lastSeen: String? = null,
    val battery: Int? = null,
    val protected: Boolean? = null,
)

@Serializable data class RequestRow(val id: String, @SerialName("child_id") val childId: String, val kind: String)

@Serializable data class DeviceIdRow(@SerialName("device_id") val deviceId: String)

/** What Home shows, and when the oldest part of it was fetched. */
sealed interface HomeData {
    val fetchedAtMs: Long
    val fromCache: Boolean

    /** Signed in, but no family yet: the website's onboarding sets it up. */
    data class NoFamily(override val fetchedAtMs: Long, override val fromCache: Boolean) : HomeData

    data class Family(
        val firstName: String,
        val children: List<ChildRow>,
        val levelNames: Map<String, String>,
        /** Not retired and not released, as on the website's home page (released phones show as Removed under Devices). */
        val devices: List<DeviceRow>,
        val pending: List<RequestRow>,
        override val fetchedAtMs: Long,
        override val fromCache: Boolean,
    ) : HomeData {
        fun needsAttention(nowMs: Long) =
            devices.count { Devices.health(it.ownerStatus, it.lastSeen, released = false, nowMs).tone != Devices.Tone.OK }
    }
}

/** Home's queries, the same ones the website's home page (apps/parent/app/(app)/page.tsx) makes, each cached on disk. */
class HomeRepository(
    private val supabase: Supabase,
    private val cache: JsonCache,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Fresh data when online; otherwise the last data fetched, with its age. Throws when offline with nothing cached. */
    fun load(): HomeData {
        val userId = supabase.session()?.userId ?: throw SignedOutException()
        val now = nowMs()
        val parts = mutableListOf<Fetched>()
        fun fetch(key: String, path: String) = cache.fetchOrCached(key, now) { supabase.get(path) }.also { parts += it }

        val parents = json.decodeFromString<List<ParentRow>>(fetch("parent", "/rest/v1/parent?select=id,family_id,name&auth_user_id=eq.$userId").body)
        val parent = parents.firstOrNull() ?: return HomeData.NoFamily(parts.minOf { it.fetchedAtMs }, parts.any { it.fromCache })
        val children = json.decodeFromString<List<ChildRow>>(fetch("child", "/rest/v1/child?select=id,name,profile_type,current_class_level&order=created_at").body)
        val levels = json.decodeFromString<List<LevelRow>>(fetch("class_level", "/rest/v1/class_level?select=code,name").body)
        val devices = json.decodeFromString<List<DeviceRow>>(
            fetch("device", "/rest/v1/device?select=id,child_id,platform,model,owner_status,last_seen,battery,protected&owner_status=neq.retired&order=created_at").body,
        )
        val pending = json.decodeFromString<List<RequestRow>>(fetch("request_pending", "/rest/v1/request?select=id,child_id,kind&status=eq.pending&order=created_at").body)
        val released = json.decodeFromString<List<DeviceIdRow>>(fetch("command_released", "/rest/v1/command?select=device_id&kind=eq.release&status=eq.done").body)
            .map { it.deviceId }.toSet()
        return HomeData.Family(
            firstName = parent.name.trim().split(Regex("\\s+")).first(),
            children = children,
            levelNames = levels.associate { it.code to it.name },
            devices = devices.filter { it.id !in released },
            pending = pending,
            fetchedAtMs = parts.minOf { it.fetchedAtMs },
            fromCache = parts.any { it.fromCache },
        )
    }
}
