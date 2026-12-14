package org.novrin.parent.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.novrin.parent.domain.ChildForm
import org.novrin.parent.domain.Curriculum

@Serializable data class ClassLevel(val code: String, val name: String)
@Serializable data class Subject(val id: String, @SerialName("class_level") val classLevel: String, val name: String)

/** The class ladder and every subject of the curriculum (the website's loadClassesAndSubjects). */
data class CurriculumIndex(val classLevels: List<ClassLevel>, val subjects: List<Subject>)

/** What the Curriculum page reads; [CurriculumRepository] in the app, a fake in the screen's tests. */
interface CurriculumSource {
    fun index(): CurriculumIndex
    /** One subject's term as the 13-week view. */
    fun term(subjectId: String, term: Int): List<Curriculum.TermWeek>
}

/** The website's read-only Curriculum page (apps/parent/app/(app)/curriculum), with the parent's own session. */
class CurriculumRepository(private val supabase: Supabase) : CurriculumSource {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    override fun index() = CurriculumIndex(
        json.decodeFromString(supabase.get("/rest/v1/class_level?select=code,name,ord&order=ord")),
        json.decodeFromString(supabase.get("/rest/v1/subject?select=id,class_level,name&curriculum_id=eq.${ChildForm.CURRICULUM_ID}&order=name")),
    )

    override fun term(subjectId: String, term: Int): List<Curriculum.TermWeek> = Curriculum.buildTerm(
        json.decodeFromString(supabase.get("/rest/v1/curriculum_week?select=week,kind&subject_id=eq.$subjectId&term=eq.$term")),
        json.decodeFromString(supabase.get("/rest/v1/topic?select=week,ord,title,subtopics,status&subject_id=eq.$subjectId&term=eq.$term")),
    )
}
