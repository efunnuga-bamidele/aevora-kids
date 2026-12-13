import { beforeEach, describe, expect, it, vi } from "vitest";

const signInWithOtp = vi.fn();
vi.mock("@/lib/supabase/server", () => ({ createClient: async () => ({ auth: { signInWithOtp } }) }));

import { sendMagicLink } from "@/app/login/actions";

function form(email: string) {
  const f = new FormData();
  f.set("email", email);
  return f;
}

describe("sendMagicLink", () => {
  beforeEach(() => {
    process.env.SITE_URL = "https://parent.example";
    signInWithOtp.mockReset();
  });

  it("says to wait up to an hour when the email sender's hourly limit is reached", async () => {
    signInWithOtp.mockResolvedValue({ error: { code: "over_email_send_rate_limit", status: 429 } });
    const res = await sendMagicLink({}, form("parent@example.com"));
    expect(res.error).toMatch(/wait up to an hour/);
  });

  it("keeps the short retry message for other failures", async () => {
    signInWithOtp.mockResolvedValue({ error: { code: "unexpected_failure", status: 500 } });
    const res = await sendMagicLink({}, form("parent@example.com"));
    expect(res.error).toBe("We could not send the link. Please try again in a minute.");
  });

  it("sends the link back to the auth callback", async () => {
    signInWithOtp.mockResolvedValue({ error: null });
    const res = await sendMagicLink({}, form(" Parent@Example.com "));
    expect(res).toEqual({ sent: "parent@example.com" });
    expect(signInWithOtp).toHaveBeenCalledWith({
      email: "parent@example.com",
      options: { emailRedirectTo: "https://parent.example/auth/callback" },
    });
  });
});
