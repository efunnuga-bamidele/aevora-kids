import { Suspense } from "react";
import Link from "next/link";
import { signOut } from "@/app/actions";
import { requireParent } from "@/lib/dal";

const LIVE = [
  { href: "/", label: "Children" },
  { href: "/curriculum", label: "Curriculum" },
  { href: "/devices", label: "Devices" },
  { href: "/data", label: "Data limits" },
  { href: "/settings", label: "Settings" },
];
// Next slice: these show "Coming soon" for now.
const SOON = [
  { href: "/commands", label: "Commands" },
  { href: "/messages", label: "Messages" },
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
          {LIVE.slice(0, 2).map((l) => <Link key={l.href} href={l.href}>{l.label}</Link>)}
          <Suspense fallback={<Link href="/requests">Requests</Link>}><RequestsLink /></Suspense>
          {LIVE.slice(2).map((l) => <Link key={l.href} href={l.href}>{l.label}</Link>)}
          {SOON.map((l) => <Link key={l.href} href={l.href} className="soon">{l.label}</Link>)}
        </nav>
      </header>
      <main>{children}</main>
    </>
  );
}

/** Requests, with the number of requests waiting for a decision. */
async function RequestsLink() {
  const { supabase } = await requireParent();
  const { count } = await supabase.from("request").select("id", { count: "exact", head: true }).eq("status", "pending");
  return (
    <Link href="/requests">
      Requests{count ? <> <span className="badge" aria-label={`${count} waiting`}>{count}</span></> : null}
    </Link>
  );
}
