package org.novrin.parent.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.data.ChildDetail
import org.novrin.parent.data.ChildFormOptions
import org.novrin.parent.data.ChildFullRow
import org.novrin.parent.data.ChildrenList
import org.novrin.parent.data.ChildrenSource
import org.novrin.parent.data.LevelRow
import org.novrin.parent.data.SaveOutcome
import org.novrin.parent.domain.ChildForm
import org.novrin.parent.domain.SubjectOption

private class FakeChildren : ChildrenSource {
    val added = mutableListOf<ChildForm.Input>()
    val updated = mutableListOf<Pair<String, ChildForm.Input>>()
    var outcome: SaveOutcome = SaveOutcome.Saved("123e4567-e89b-12d3-a456-426614174000")
    var detail: ChildDetail? = null
    val options = ChildFormOptions(
        listOf(LevelRow("KG2", "KG 2"), LevelRow("JSS1", "JSS 1")),
        listOf(
            SubjectOption("mth1", "JSS1", "MTH", "Mathematics", "core"),
            SubjectOption("crs1", "JSS1", "CRS", "Christian Religious Studies", "religion", "religion"),
            SubjectOption("irs1", "JSS1", "IRS", "Islamic Religious Studies", "religion", "religion"),
            SubjectOption("frn1", "JSS1", "FRN", "French", "optional"),
        ),
    )
    override fun list() = ChildrenList(emptyList(), emptyMap(), emptyMap(), 0, false)
    override fun detail(id: String) = detail
    override fun formOptions() = options
    override fun add(input: ChildForm.Input) = outcome.also { added += input }
    override fun update(childId: String, input: ChildForm.Input) = outcome.also { updated += childId to input }
}

class ChildrenStateTest {
    private fun holder(fake: FakeChildren, scope: kotlinx.coroutines.CoroutineScope) =
        ChildrenState(fake, scope, onSignedOut = {}, io = Dispatchers.Unconfined, thisYear = { 2026 })

    @Test fun `an invalid form shows the website's errors and calls nothing`() = runBlocking {
        val fake = FakeChildren()
        val h = holder(fake, this)
        h.startAdd()!!.join()
        h.setClass("JSS1")
        h.setBirthYear("1990")
        assertNull(h.save())
        assertTrue(fake.added.isEmpty())
        assertEquals(
            mapOf(
                "name" to "Enter the child's name (up to 60 letters).",
                "birth_year" to "Enter a year between 2001 and 2026.",
                "profile_type" to "Choose a profile.",
                "pick_religion" to "Choose one religion.",
            ),
            h.form.value!!.errors,
        )
    }

    @Test fun `a valid add sends core, picks and optional subjects, then opens the new child`() = runBlocking {
        val fake = FakeChildren()
        val h = holder(fake, this)
        h.startAdd()!!.join()
        h.setName(" Tolu ")
        h.setProfile("senior")
        h.setClass("JSS1")
        h.pick("religion", "irs1")
        h.toggleOptional("frn1")
        h.save()!!.join()
        assertEquals(listOf(ChildForm.Input("Tolu", null, "senior", "JSS1", listOf("mth1", "irs1", "frn1"))), fake.added)
        assertNull(h.form.value)
        assertEquals("123e4567-e89b-12d3-a456-426614174000", h.page.value!!.childId)
        assertEquals("Added Tolu. Now add their phone or laptop.", h.message.value)
    }

    @Test fun `edit starts from the child's saved subjects and a refused save stays on the form`() = runBlocking {
        val fake = FakeChildren().apply {
            detail = ChildDetail(ChildFullRow("123e4567-e89b-12d3-a456-426614174000", "Ada", 2015, "senior", "JSS1"), "JSS 1", emptyList(), emptySet(), listOf("mth1", "crs1", "frn1"), 0, false)
            outcome = SaveOutcome.Failed("Could not save the changes. Nothing was changed; please try again.")
        }
        val h = holder(fake, this)
        h.open("123e4567-e89b-12d3-a456-426614174000")!!.join()
        h.startEdit()!!.join()
        assertEquals(mapOf("religion" to "crs1"), h.form.value!!.picks)
        assertEquals(setOf("frn1"), h.form.value!!.optional)
        h.save()!!.join()
        assertEquals(listOf("123e4567-e89b-12d3-a456-426614174000" to ChildForm.Input("Ada", 2015, "senior", "JSS1", listOf("mth1", "crs1", "frn1"))), fake.updated)
        assertEquals("Could not save the changes. Nothing was changed; please try again.", h.form.value!!.errors["form"])
    }
}
