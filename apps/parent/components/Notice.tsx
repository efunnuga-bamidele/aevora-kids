import { noticeFor } from "@/lib/notices";

/** The status line for a ?notice= code after a server action redirected back. */
export function Notice({ code }: { code: string | string[] | undefined }) {
  const n = noticeFor(code);
  if (!n) return null;
  return <p className={n.error ? "notice danger" : "notice"} role="status">{n.text}</p>;
}
