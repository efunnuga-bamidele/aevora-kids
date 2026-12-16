package org.novrin.parent.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.novrin.parent.auth.SignIn
import org.novrin.parent.data.ClassLevel
import org.novrin.parent.data.CurriculumIndex
import org.novrin.parent.data.CurriculumSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.data.Subject
import org.novrin.parent.domain.Curriculum
import java.io.IOException

private class FakeCurriculum : CurriculumSource {
    var index = CurriculumIndex(
        listOf(ClassLevel("JSS1", "JSS 1"), ClassLevel("JSS2", "JSS 2")),
        listOf(Subject("m1", "JSS1", "Mathematics"), Subject("e1", "JSS1", "English"), Subject("m2", "JSS2", "Mathematics")),
    )
    var failure: Exception? = null
    var termFailure: Exception? = null
    val termCalls = mutableListOf<Pair<String, Int>>()
    override fun index(): CurriculumIndex {
        failure?.let { throw it }
        return index
    }
    override fun term(subjectId: String, term: Int): List<Curriculum.TermWeek> {
        termCalls += subjectId to term
        termFailure?.let { throw it }
        return listOf(Curriculum.TermWeek(1, "lesson", null, listOf(Curriculum.TopicRow(1, 1, "$subjectId t$term"))))
    }
}

class CurriculumStateTest {
    private var signedOut = 0

    private fun holder(fake: FakeCurriculum, scope: CoroutineScope) =
        CurriculumState(fake, scope, onSignedOut = { signedOut++ }, io = Dispatchers.Unconfined)

    @Test fun `refresh loads the index`() = runBlocking {
        val fake = FakeCurriculum()
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals(fake.index, h.state.value.index)
        assertFalse(h.state.value.loading)
        assertNull(h.state.value.error)
    }

    @Test fun `a second refresh while loading does nothing`() = runBlocking {
        val h = holder(FakeCurriculum(), this)
        val first = h.refresh()!!
        assertNull(h.refresh())
        first.join()
    }

    @Test fun `refresh offline shows the offline message`() = runBlocking {
        val fake = FakeCurriculum().apply { failure = IOException("down") }
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals(SignIn.OFFLINE, h.state.value.error)
        assertNull(h.state.value.index)
        assertFalse(h.state.value.loading)
    }

    @Test fun `refresh with another failure shows the generic message`() = runBlocking {
        val fake = FakeCurriculum().apply { failure = IllegalStateException("boom") }
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals("Something went wrong loading the curriculum. Pull down to try again.", h.state.value.error)
    }

    @Test fun `refresh signed out calls onSignedOut`() = runBlocking {
        val fake = FakeCurriculum().apply { failure = SignedOutException() }
        val h = holder(fake, this)
        h.refresh()!!.join()
        assertEquals(1, signedOut)
        assertNull(h.state.value.error)
    }

    @Test fun `subjects are those of the chosen class`() = runBlocking {
        val h = holder(FakeCurriculum(), this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        assertEquals(listOf("m1", "e1"), h.state.value.classSubjects.map { it.id })
        h.selectClass("JSS2")
        assertEquals(listOf("m2"), h.state.value.classSubjects.map { it.id })
    }

    @Test fun `choosing a term loads its weeks`() = runBlocking {
        val fake = FakeCurriculum()
        val h = holder(fake, this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        h.selectSubject("m1")
        assertEquals("Mathematics", h.state.value.subject!!.name)
        h.selectTerm(2)!!.join()
        assertEquals(listOf("m1" to 2), fake.termCalls)
        assertEquals(2, h.state.value.term)
        assertEquals("m1 t2", h.state.value.weeks!!.single().topics.single().title)
    }

    @Test fun `choosing a term without a subject does nothing`() = runBlocking {
        val fake = FakeCurriculum()
        val h = holder(fake, this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        assertNull(h.selectTerm(1))
        assertNull(h.state.value.term)
        assertEquals(emptyList<Pair<String, Int>>(), fake.termCalls)
    }

    @Test fun `a subject that is not in the chosen class is not selected`() = runBlocking {
        val h = holder(FakeCurriculum(), this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        h.selectSubject("m2")
        assertNull(h.state.value.subject)
        assertNull(h.selectTerm(1))
    }

    @Test fun `changing the class or subject clears the term and weeks`() = runBlocking {
        val h = holder(FakeCurriculum(), this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        h.selectSubject("m1")
        h.selectTerm(1)!!.join()
        h.selectSubject("e1")
        assertNull(h.state.value.term)
        assertNull(h.state.value.weeks)
        h.selectTerm(3)!!.join()
        h.selectClass("JSS2")
        assertNull(h.state.value.subjectId)
        assertNull(h.state.value.term)
        assertNull(h.state.value.weeks)
    }

    @Test fun `a term load offline shows the offline message`() = runBlocking {
        val fake = FakeCurriculum().apply { termFailure = IOException("down") }
        val h = holder(fake, this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        h.selectSubject("m1")
        h.selectTerm(1)!!.join()
        assertEquals(SignIn.OFFLINE, h.state.value.error)
        assertNull(h.state.value.weeks)
    }

    @Test fun `a term load signed out calls onSignedOut`() = runBlocking {
        val fake = FakeCurriculum().apply { termFailure = SignedOutException() }
        val h = holder(fake, this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        h.selectSubject("m1")
        h.selectTerm(1)!!.join()
        assertEquals(1, signedOut)
    }

    @Test fun `refresh reloads the chosen term`() = runBlocking {
        val fake = FakeCurriculum()
        val h = holder(fake, this)
        h.refresh()!!.join()
        h.selectClass("JSS1")
        h.selectSubject("m1")
        h.selectTerm(1)!!.join()
        h.refresh()!!.join()
        kotlinx.coroutines.yield()
        assertEquals(listOf("m1" to 1, "m1" to 1), fake.termCalls)
    }
}
