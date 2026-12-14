package org.novrin.parent.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.novrin.parent.domain.Curriculum.TopicRow
import org.novrin.parent.domain.Curriculum.WeekRow

/** The website's tests/curriculum.test.ts cases for buildTerm. */
class CurriculumTest {
    private val topics = listOf(
        TopicRow(2, 2, "B", emptyList(), "approved"),
        TopicRow(2, 1, "A", listOf("x"), "draft"),
        TopicRow(7, 1, "ignored", emptyList(), "approved"),
    )
    private val weeks = listOf(WeekRow(7, "midterm_break"), WeekRow(12, "revision"), WeekRow(13, "exam"))
    private val term = Curriculum.buildTerm(weeks, topics)

    @Test fun `returns weeks 1-13 in order`() {
        assertEquals((1..13).toList(), term.map { it.week })
    }

    @Test fun `lists a lesson week's topics by ord`() {
        assertEquals(listOf("A", "B"), term[1].topics.map { it.title })
        assertNull(term[1].label)
    }

    @Test fun `labels non-lesson weeks and drops their topics`() {
        assertEquals("Mid-term break", term[6].label)
        assertEquals(emptyList<TopicRow>(), term[6].topics)
        assertEquals("Revision", term[11].label)
        assertEquals("Exams", term[12].label)
    }

    @Test fun `an unknown week kind is shown as itself`() {
        assertEquals("holiday", Curriculum.buildTerm(listOf(WeekRow(3, "holiday")), emptyList())[2].label)
    }
}
