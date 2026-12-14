package org.novrin.parent.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One subject of the curriculum, as the website's SubjectOption (apps/parent/lib/child-form.ts). */
@Serializable data class SubjectOption(
    val id: String,
    @SerialName("class_level") val classLevel: String,
    val code: String,
    val name: String,
    val category: String,
    @SerialName("choose_group") val chooseGroup: String? = null,
)

/**
 * The add / edit child form's checks, ported from the website's apps/parent/lib/child-form.ts with the same rules and words.
 * The form is a list of (field, value) pairs, as the website's FormData: name, birth_year, profile_type, class_level,
 * pick_<group> (subject id) and optional (subject ids).
 */
object ChildForm {
    const val CURRICULUM_ID = "NERDC-2025"
    const val CURRENT_SESSION = "2026/2027"
    val PROFILES = listOf("senior", "early")
    val CHOOSE_GROUP_LABELS = mapOf(
        "religion" to "Religion",
        "nigerian_language" to "Nigerian language",
        "trade" to "Trade subject",
    )

    /** Same shape check the edit page uses before looking a child up. */
    val UUID_RE = Regex("^[0-9a-f-]{36}$", RegexOption.IGNORE_CASE)

    data class Input(
        val name: String,
        val birthYear: Int?,
        val profileType: String,
        val classLevel: String,
        /** Every subject the child will take this session. */
        val subjectIds: List<String>,
    )

    sealed interface Result {
        data class Ok(val value: Input) : Result
        data class Invalid(val errors: Map<String, String>) : Result
    }

    /** Every subject a child takes: all core subjects of the class, then the validated picks (no repeats). */
    fun subjectIdsFor(classSubjects: List<SubjectOption>, picks: List<String>): List<String> {
        val ids = classSubjects.filter { it.category == "core" }.map { it.id }.toMutableList()
        for (id in picks) if (id !in ids) ids += id
        return ids
    }

    /**
     * Checks the submitted form against the class levels and the subjects of the chosen class.
     * Subjects: every `core` subject of the class, exactly one pick from each choose_group, plus any `optional` subjects ticked.
     */
    fun parse(form: List<Pair<String, String>>, classLevels: List<String>, subjects: List<SubjectOption>, thisYear: Int): Result {
        fun get(key: String) = form.firstOrNull { it.first == key }?.second ?: ""
        fun getAll(key: String) = form.filter { it.first == key }.map { it.second }
        val errors = linkedMapOf<String, String>()

        val name = get("name").trim()
        if (name.isEmpty() || name.length > 60) errors["name"] = "Enter the child's name (up to 60 letters)."

        val by = get("birth_year").trim()
        var birthYear: Int? = null
        if (by.isNotEmpty()) {
            birthYear = if (Regex("^[0-9]{4}$").matches(by)) by.toInt() else null
            if (birthYear == null || birthYear < thisYear - 25 || birthYear > thisYear) {
                errors["birth_year"] = "Enter a year between ${thisYear - 25} and $thisYear."
            }
        }

        val profileType = get("profile_type")
        if (profileType !in PROFILES) errors["profile_type"] = "Choose a profile."

        val classLevel = get("class_level")
        if (classLevel !in classLevels) errors["class_level"] = "Choose a class."

        val ofClass = subjects.filter { it.classLevel == classLevel }
        val picks = mutableListOf<String>()

        val groups = ofClass.mapNotNull { it.chooseGroup?.takeIf(String::isNotEmpty) }.distinct()
        for (g in groups) {
            val picked = getAll("pick_$g")
            val valid = picked.filter { id -> ofClass.any { it.id == id && it.chooseGroup == g } }
            if (picked.size != 1 || valid.size != 1) errors["pick_$g"] = "Choose one ${(CHOOSE_GROUP_LABELS[g] ?: g).lowercase()}."
            else picks += valid[0]
        }

        for (id in getAll("optional")) {
            if (ofClass.any { it.id == id && it.category == "optional" && it.chooseGroup.isNullOrEmpty() }) {
                picks += id
            } else errors["optional"] = "One of the optional subjects is not offered in this class."
        }

        if (errors.isNotEmpty()) return Result.Invalid(errors)
        return Result.Ok(Input(name, birthYear, profileType, classLevel, subjectIdsFor(ofClass, picks)))
    }
}
