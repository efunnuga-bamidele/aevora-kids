import "server-only";
import type { requireParent } from "@/lib/dal";
import { CURRICULUM_ID } from "@/lib/child-form";

type Client = Awaited<ReturnType<typeof requireParent>>["supabase"];

/** Class ladder and every subject of the curriculum, for the child form and the curriculum browser. */
export async function loadClassesAndSubjects(supabase: Client) {
  const [levels, subjects] = await Promise.all([
    supabase.from("class_level").select("code, name, ord").order("ord"),
    supabase.from("subject").select("id, class_level, code, name, category, choose_group").eq("curriculum_id", CURRICULUM_ID).order("name"),
  ]);
  if (levels.error) throw new Error(levels.error.message);
  if (subjects.error) throw new Error(subjects.error.message);
  return { classLevels: levels.data, subjects: subjects.data };
}
