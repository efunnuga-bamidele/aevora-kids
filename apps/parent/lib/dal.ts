import "server-only";
import { cache } from "react";
import { redirect } from "next/navigation";
import { createClient } from "@/lib/supabase/server";

/** The signed-in user, or a redirect to /login. Re-checks the session with Supabase Auth. */
export const requireUser = cache(async () => {
  const supabase = await createClient();
  const { data } = await supabase.auth.getUser();
  if (!data.user) redirect("/login");
  return { supabase, user: data.user };
});

/** The signed-in parent and their family id, or a redirect to /onboarding if they have no family yet. */
export const requireParent = cache(async () => {
  const { supabase, user } = await requireUser();
  const { data: parent, error } = await supabase
    .from("parent").select("id, family_id, name").eq("auth_user_id", user.id).maybeSingle();
  if (error) throw new Error(error.message);
  if (!parent) redirect("/onboarding");
  return { supabase, user, parent };
});

/** The time of this request, the same for every component that renders it (for "5 min ago" labels). */
export const requestTime = cache((): number => Date.now());
