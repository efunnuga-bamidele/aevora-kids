import { protectionNote } from "@/lib/devices";

export function ProtectionNote({ device }: { device: { owner_status: string; protected: boolean | null; released?: boolean } }) {
  const note = protectionNote(device);
  if (!note) return null;
  return <p className={note.ok ? "muted" : "error"}>{note.text}</p>;
}
