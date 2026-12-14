import Link from "next/link";
import type { ReactNode } from "react";
import { signOut } from "@/app/actions";
import { BoltIcon, BookIcon, ChatIcon, ChevronIcon, ClockIcon, ShieldIcon, SignalIcon, SignOutIcon, SlidersIcon } from "@/components/icons";

const LINKS: { href: string; label: string; hint: string; icon: ReactNode; soon?: boolean }[] = [
  { href: "/curriculum", label: "Curriculum", hint: "What each child is learning this term", icon: <BookIcon /> },
  { href: "/data", label: "Data limits", hint: "Mobile data allowance per child", icon: <SignalIcon /> },
  { href: "/controls", label: "Phone controls", hint: "Apps, installing, camera and safe browsing", icon: <ShieldIcon /> },
  { href: "/schedule", label: "Schedule and apps", hint: "Bedtime, school times, fun time and app categories", icon: <ClockIcon /> },
  { href: "/settings", label: "Settings", hint: "Parent numbers and SMS commands", icon: <SlidersIcon /> },
  { href: "/commands", label: "Commands", hint: "History of commands sent", icon: <BoltIcon />, soon: true },
  { href: "/messages", label: "Messages", hint: "Messages from your children", icon: <ChatIcon />, soon: true },
];

/** On phones, the sections that do not fit in the tab bar. */
export default function MorePage() {
  return (
    <>
      <h1>More</h1>
      <ul className="list card flush">
        {LINKS.map((l) => (
          <li key={l.href}>
            <Link href={l.href} className="list-link">
              <span className="list-icon">{l.icon}</span>
              <span className="list-main">
                <strong>{l.label}</strong>{l.soon && <> <span className="badge">Soon</span></>}
                <span className="muted">{l.hint}</span>
              </span>
              <ChevronIcon size={20} />
            </Link>
          </li>
        ))}
      </ul>
      <form action={signOut}>
        <button className="btn secondary block"><SignOutIcon size={20} /> Sign out</button>
      </form>
    </>
  );
}
