// Subset of the output of `supabase gen types typescript --project-id thvgyskqesvrnzcjzviw`
// covering only the tables and functions this app uses. Regenerate and trim when the schema changes.
type Table<Row, Insert = Partial<Row>> = { Row: Row; Insert: Insert; Update: Partial<Row>; Relationships: [] };

export type Database = {
  public: {
    Tables: {
      family: Table<{ id: string; name: string; created_at: string }>;
      parent: Table<{ id: string; family_id: string; auth_user_id: string; name: string; created_at: string }>;
      child: Table<
        { id: string; family_id: string; name: string; birth_year: number | null; profile_type: string; current_class_level: string; curriculum_id: string; created_at: string },
        { family_id: string; name: string; birth_year?: number | null; profile_type: string; current_class_level: string; curriculum_id?: string }
      >;
      enrolment: Table<
        { id: string; child_id: string; class_level: string; session: string; status: string; stream: string | null; created_at: string },
        { child_id: string; class_level: string; session: string; status?: string }
      >;
      child_subject: Table<{ enrolment_id: string; subject_id: string; hidden: boolean }, { enrolment_id: string; subject_id: string; hidden?: boolean }>;
      class_level: Table<{ code: string; name: string; stage: string; ord: number }>;
      subject: Table<{ id: string; curriculum_id: string; class_level: string; code: string; name: string; category: string; choose_group: string | null }>;
      curriculum_week: Table<{ subject_id: string; term: number; week: number; kind: string }>;
      topic: Table<{ id: string; subject_id: string; term: number; week: number; ord: number; title: string; subtopics: string[]; status: string }>;
    };
    Views: { [_ in never]: never };
    Functions: {
      create_family: { Args: { family_name: string; parent_name: string }; Returns: string };
      add_child: {
        Args: { p_name: string; p_birth_year: number | null; p_profile: string; p_class_level: string; p_session: string; p_subject_ids: string[] };
        Returns: string;
      };
      update_child: {
        Args: { p_child_id: string; p_name: string; p_birth_year: number | null; p_profile: string; p_class_level: string; p_session: string; p_subject_ids: string[] };
        Returns: undefined;
      };
    };
    Enums: { [_ in never]: never };
    CompositeTypes: { [_ in never]: never };
  };
};
