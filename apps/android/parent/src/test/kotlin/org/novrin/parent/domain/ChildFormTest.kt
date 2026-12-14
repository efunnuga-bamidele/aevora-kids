package org.novrin.parent.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The website's tests/child-form.test.ts, case for case. */
class ChildFormTest {
    private fun s(id: String, classLevel: String, category: String, chooseGroup: String? = null) = SubjectOption(id, classLevel, id, id, category, chooseGroup)
    private val subjects = listOf(
        s("mth1", "JSS1", "core"), s("eng1", "JSS1", "core"),
        s("crs1", "JSS1", "religion", "religion"), s("irs1", "JSS1", "religion", "religion"),
        s("yor1", "JSS1", "nigerian_language", "nigerian_language"), s("igb1", "JSS1", "nigerian_language", "nigerian_language"),
        s("tsp1", "JSS1", "trade", "trade"), s("tfg1", "JSS1", "trade", "trade"),
        s("frn1", "JSS1", "optional"), s("arb1", "JSS1", "optional"),
        s("mth2", "JSS2", "core"), s("crs2", "JSS2", "religion", "religion"),
    )
    private val classes = listOf("KG2", "JSS1", "JSS2")
    private val base = listOf("name" to " Tolu ", "birth_year" to "2014", "profile_type" to "senior", "class_level" to "JSS1")
    private val picks = listOf("pick_religion" to "crs1", "pick_nigerian_language" to "yor1", "pick_trade" to "tsp1")
    private fun parse(form: List<Pair<String, String>>) = ChildForm.parse(form, classes, subjects, 2026)
    private fun errors(r: ChildForm.Result) = (r as ChildForm.Result.Invalid).errors

    @Test fun `takes every core subject, one pick per group and the ticked optional subjects`() {
        assertEquals(
            ChildForm.Result.Ok(ChildForm.Input("Tolu", 2014, "senior", "JSS1", listOf("mth1", "eng1", "crs1", "yor1", "tsp1", "frn1"))),
            parse(base + picks + ("optional" to "frn1")),
        )
    }

    @Test fun `rejects a missing pick for a choose_group`() {
        val r = parse(base + listOf("pick_religion" to "crs1", "pick_trade" to "tsp1"))
        assertEquals("Choose one nigerian language.", errors(r)["pick_nigerian_language"])
    }

    @Test fun `rejects two picks in the same group`() {
        assertEquals("Choose one religion.", errors(parse(base + picks + ("pick_religion" to "irs1")))["pick_religion"])
    }

    @Test fun `rejects a pick from another group or another class`() {
        assertFalse(parse(base + listOf("pick_religion" to "yor1", "pick_nigerian_language" to "yor1", "pick_trade" to "tsp1")) is ChildForm.Result.Ok)
        assertFalse(parse(base + listOf("pick_religion" to "crs2", "pick_nigerian_language" to "yor1", "pick_trade" to "tsp1")) is ChildForm.Result.Ok)
    }

    @Test fun `rejects a core or choose-group subject sent as optional`() {
        assertEquals("One of the optional subjects is not offered in this class.", errors(parse(base + picks + ("optional" to "irs1")))["optional"])
    }

    @Test fun `allows a class with no subjects loaded yet (KG2)`() {
        assertEquals(
            ChildForm.Result.Ok(ChildForm.Input("Ada", null, "early", "KG2", emptyList())),
            parse(listOf("name" to "Ada", "profile_type" to "early", "class_level" to "KG2")),
        )
    }

    @Test fun `validates name, birth year, profile and class, in the website's words`() {
        val e = errors(parse(listOf("name" to "", "birth_year" to "20x4", "profile_type" to "adult", "class_level" to "SS9")))
        assertEquals(listOf("birth_year", "class_level", "name", "profile_type"), e.keys.sorted())
        assertEquals("Enter the child's name (up to 60 letters).", e["name"])
        assertEquals("Enter a year between 2001 and 2026.", e["birth_year"])
        assertEquals("Choose a profile.", e["profile_type"])
        assertEquals("Choose a class.", e["class_level"])
    }

    @Test fun `birth year bounds and name length match the website`() {
        val kg = listOf("profile_type" to "early", "class_level" to "KG2")
        assertTrue(parse(kg + ("name" to "A".repeat(60)) + ("birth_year" to "2001")) is ChildForm.Result.Ok)
        assertTrue(parse(kg + ("name" to "A") + ("birth_year" to "2026")) is ChildForm.Result.Ok)
        assertEquals(setOf("name"), errors(parse(kg + ("name" to "A".repeat(61)))).keys)
        assertEquals(setOf("birth_year"), errors(parse(kg + ("name" to "A") + ("birth_year" to "2000"))).keys)
        assertEquals(setOf("birth_year"), errors(parse(kg + ("name" to "A") + ("birth_year" to "2027"))).keys)
        assertEquals(setOf("name"), errors(parse(kg + ("name" to "   "))).keys)
    }

    @Test fun `subjectIdsFor is every core subject of the class plus the picks, without repeats`() {
        val jss1 = subjects.filter { it.classLevel == "JSS1" }
        assertEquals(listOf("mth1", "eng1", "crs1", "yor1"), ChildForm.subjectIdsFor(jss1, listOf("crs1", "yor1", "mth1")))
    }

    @Test fun `edit validation yields core + validated picks only`() {
        assertEquals(listOf("mth1", "eng1", "crs1", "yor1", "tsp1"), (parse(base + picks) as ChildForm.Result.Ok).value.subjectIds)
    }

    @Test fun `UUID_RE accepts a uuid and rejects junk`() {
        assertTrue(ChildForm.UUID_RE.matches("123e4567-e89b-12d3-a456-426614174000"))
        assertFalse(ChildForm.UUID_RE.matches("not-a-uuid"))
    }
}
