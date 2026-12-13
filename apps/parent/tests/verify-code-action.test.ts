import { beforeEach, describe, expect, it, vi } from "vitest";

// verifyCode is a server action: stand in for redirect and the Supabase client.
const redirect = vi.fn((url: string) => { throw new Error(`REDIRECT ${url}`); });
vi.mock("next/navigation", () => ({ redirect: (u: string) => redirect(u) }));
const verifyOtp = vi.fn();
vi.mock("@/lib/supabase/server", () => ({ createClient: async () => ({ auth: { verifyOtp } }) }));

const { verifyCode } = await import("@/app/login/actions");

function form(code: string, email = "parent@example.com") {
  const f = new FormData();
  f.set("email", email);
  f.set("code", code);
  return f;
}

describe("verifyCode", () => {
  beforeEach(() => { verifyOtp.mockReset(); redirect.mockClear(); });

  it("signs in with the email code and goes to the dashboard", async () => {
    verifyOtp.mockResolvedValue({ error: null });
    await expect(verifyCode({}, form(" 123 456 ", " Parent@Example.com "))).rejects.toThrow("REDIRECT /");
    expect(verifyOtp).toHaveBeenCalledWith({ email: "parent@example.com", token: "123456", type: "email" });
  });

  it.each(["12345", "1234567", "12345a", ""])("rejects %j without asking Supabase", async (code) => {
    const res = await verifyCode({}, form(code));
    expect(res.error).toBe("Enter the 6 digits from the email.");
    expect(verifyOtp).not.toHaveBeenCalled();
    expect(redirect).not.toHaveBeenCalled();
  });

  it("says the code did not work when Supabase refuses it", async () => {
    verifyOtp.mockResolvedValue({ error: { code: "otp_expired", status: 403 } });
    const res = await verifyCode({}, form("123456"));
    expect(res.error).toMatch(/That code did not work/);
    expect(redirect).not.toHaveBeenCalled();
  });
});
