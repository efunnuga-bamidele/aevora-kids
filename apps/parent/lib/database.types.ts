// Subset of the output of `supabase gen types typescript --project-id thvgyskqesvrnzcjzviw`
// covering only the tables and functions this app uses. Regenerate and trim when the schema changes.
export type Json = string | number | boolean | null | { [key: string]: Json | undefined } | Json[];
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
      device: Table<
        { id: string; child_id: string; auth_user_id: string | null; platform: string; model: string | null; push_token: string | null; owner_status: string; last_seen: string | null; battery: number | null; protected: boolean | null; created_at: string },
        { child_id: string; platform: string }
      >;
      // bytea columns arrive from PostgREST as "\x<hex>" strings.
      device_secret: Table<{ device_id: string; hotp_secret: string; hotp_counter: number; totp_secret: string; command_key: string; created_at: string }>;
      command: Table<
        { id: string; device_id: string; kind: string; payload: Json; signature: string; status: string; created_at: string; done_at: string | null },
        { id: string; device_id: string; kind: string; payload: Json; signature: string }
      >;
      request: Table<{ id: string; child_id: string; kind: string; detail: Record<string, unknown>; status: string; decided_by: string | null; created_at: string; decided_at: string | null }>;
      data_rule: Table<
        { id: string; child_id: string; kind: string; network: string; app: string | null; on_date: string | null; weekday: number | null; limit_mb: number | null; time_window: { from: string; to: string } | null },
        { child_id: string; kind: string; network?: string; app?: string | null; on_date?: string | null; weekday?: number | null; limit_mb?: number | null; time_window?: { from: string; to: string } | null }
      >;
      data_usage: Table<{ id: string; child_id: string; device_id: string; day: string; app: string; network: string; bytes: number }>;
      rule_set: Table<
        { child_id: string; modes: Json; app_categories: Json; earn_rate: number; daily_caps: Json; device_controls: Json; updated_at: string },
        { child_id: string; modes?: Json; app_categories?: Json; daily_caps?: Json; device_controls?: Json }
      >;
      device_app: Table<{ device_id: string; package: string; label: string; system: boolean; updated_at: string }>;
      device_location: Table<{ device_id: string; lat: number; lng: number; accuracy_m: number | null; at: string }>;
      message: Table<{ id: string; child_id: string; device_id: string | null; source: string; sender: string; approved: boolean; body: string | null; media_kind: string | null; received_at: string }>;
      sms_command: Table<{ id: string; device_id: string; from_number: string; command: string; code_ok: boolean; result: string | null; received_at: string }>;
      parent_number: Table<{ id: string; family_id: string; phone: string; can_send_sms_commands: boolean }, { family_id: string; phone: string; can_send_sms_commands?: boolean }>;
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
      create_enrolment_code: { Args: { p_child_id: string; p_platform: string }; Returns: { device_id: string; code: string; expires_at: string }[] };
      renew_enrolment_code: { Args: { p_device_id: string }; Returns: { code: string; expires_at: string }[] };
      next_sms_counter: { Args: { p_device_id: string }; Returns: number };
    };
    Enums: { [_ in never]: never };
    CompositeTypes: { [_ in never]: never };
  };
};
