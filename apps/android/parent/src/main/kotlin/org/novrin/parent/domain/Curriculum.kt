package org.novrin.parent.domain

import kotlinx.serialization.Serializable

/** Ported from the website's lib/curriculum.ts: curriculum rows shaped into the 13-week term view. Keep the two in step. */
object Curriculum {
    const val WEEKS = 13
    val KIND_LABELS = mapOf("midterm_break" to "Mid-term break", "revision" to "Revision", "exam" to "Exams")

    @Serializable data class WeekRow(val week: Int, val kind: String)
    @Serializable data class TopicRow(val week: Int, val ord: Int, val title: String, val subtopics: List<String> = emptyList(), val status: String = "")
    data class TermWeek(val week: Int, val kind: String, val label: String?, val topics: List<TopicRow>)

    /** Weeks 1-13 in order. A week with no curriculum_week row is treated as a lesson week; topics sort by ord. */
    fun buildTerm(weeks: List<WeekRow>, topics: List<TopicRow>): List<TermWeek> {
        val kindOf = weeks.associate { it.week to it.kind }
        return (1..WEEKS).map { week ->
            val kind = kindOf[week] ?: "lesson"
            TermWeek(
                week, kind,
                label = if (kind == "lesson") null else KIND_LABELS[kind] ?: kind,
                topics = if (kind == "lesson") topics.filter { it.week == week }.sortedBy { it.ord } else emptyList(),
            )
        }
    }
}
