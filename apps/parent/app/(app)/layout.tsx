import Link from "next/link";
import { signOut } from "@/app/actions";

const LIVE = [
  { href: "/", label: "Children" },
  { href: "/curriculum", label: "Curriculum" },
];
// Next slice: these show "Coming soon" for now.
const SOON = [
  { href: "/devices", label: "Devices" },
  { href: "/commands", label: "Commands" },
  { href: "/requests", label: "Requests" },
  { href: "/messages", label: "Messages" },
  { href: "/data", label: "Data limits" },
];

export default function AppLayout({ children }: LayoutProps<"/">) {
  return (
    <>
      <header className="header">
        <div className="bar row">
          <Link href="/" className="brand">Aevora Parent</Link>
          <form action={signOut}><button className="btn secondary">Sign out</button></form>
        </div>
        <nav className="nav" aria-label="Main">
          {LIVE.map((l) => <Link key={l.href} href={l.href}>{l.label}</Link>)}
          {SOON.map((l) => <Link key={l.href} href={l.href} className="soon">{l.label}</Link>)}
        </nav>
      </header>
      <main>{children}</main>
    </>
  );
}
