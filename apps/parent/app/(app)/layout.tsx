import { Suspense, type ReactNode } from "react";
import Link from "next/link";
import { signOut } from "@/app/actions";
import { requireParent } from "@/lib/dal";
import { NavLink } from "@/components/NavLink";
import {
  BoltIcon, BookIcon, BrandMark, ChatIcon, ChildrenIcon, ClockIcon, DeviceIcon, HomeIcon, InboxIcon, MoreIcon, ShieldIcon, SignalIcon, SignOutIcon, SlidersIcon,
} from "@/components/icons";

type Item = { href: string; label: string; icon: ReactNode; also?: string[]; soon?: boolean; badge?: ReactNode };

const MORE_SECTIONS = ["/curriculum", "/data", "/controls", "/schedule", "/settings", "/commands", "/messages"];

/** The phone tab bar shows these five; from 900px wide they head the sidebar (without More). */
const PRIMARY: Item[] = [
  { href: "/", label: "Home", icon: <HomeIcon /> },
  { href: "/devices", label: "Devices", icon: <DeviceIcon /> },
  { href: "/requests", label: "Requests", icon: <InboxIcon />, badge: <Suspense fallback={null}><PendingCount /></Suspense> },
  { href: "/children", label: "Children", icon: <ChildrenIcon /> },
];
const MORE: Item = { href: "/more", label: "More", icon: <MoreIcon />, also: MORE_SECTIONS };
/** Sidebar only; on phones they are listed on the More page. */
const WIDE: Item[] = [
  { href: "/curriculum", label: "Curriculum", icon: <BookIcon /> },
  { href: "/data", label: "Data limits", icon: <SignalIcon /> },
  { href: "/controls", label: "Phone controls", icon: <ShieldIcon /> },
  { href: "/schedule", label: "Schedule and apps", icon: <ClockIcon /> },
  { href: "/settings", label: "Settings", icon: <SlidersIcon /> },
  // Next slice: these show "Coming soon" for now.
  { href: "/commands", label: "Commands", icon: <BoltIcon />, soon: true },
  { href: "/messages", label: "Messages", icon: <ChatIcon />, soon: true },
];

export default function AppLayout({ children }: LayoutProps<"/">) {
  return (
    <div className="shell">
      <header className="header">
        <div className="bar row">
          <Link href="/" className="brand"><BrandMark /> <span>Novrin <span className="brand-sub">Parent</span></span></Link>
          <form action={signOut} className="wide-only">
            <button className="btn secondary small"><SignOutIcon size={18} /> Sign out</button>
          </form>
        </div>
      </header>
      <nav className="nav" aria-label="Main">
        <ul>
          {PRIMARY.map((i) => <NavItem key={i.href} item={i} />)}
          <NavItem item={MORE} className="phone-only" />
          {WIDE.map((i) => <NavItem key={i.href} item={i} className="wide-only" />)}
        </ul>
      </nav>
      <main>{children}</main>
    </div>
  );
}

function NavItem({ item, className }: { item: Item; className?: string }) {
  const body = (
    <>
      {item.icon}
      <span className="nav-label">{item.label}</span>
      {item.soon && <span className="soon-tag">Soon</span>}
    </>
  );
  const cls = item.soon ? "soon" : undefined;
  return (
    <li className={className}>
      {/* The link reads the URL to mark the current page, so it waits in Suspense; until then it shows unmarked. */}
      <Suspense fallback={<Link href={item.href} className={cls}>{body}</Link>}>
        <NavLink href={item.href} also={item.also} className={cls}>{body}</NavLink>
      </Suspense>
      {item.badge}
    </li>
  );
}

/** The number of requests waiting for a decision, as a badge on the Requests tab. */
async function PendingCount() {
  const { supabase } = await requireParent();
  const { count } = await supabase.from("request").select("id", { count: "exact", head: true }).eq("status", "pending");
  return count ? <span className="nav-badge" aria-label={`${count} requests waiting`}>{count > 99 ? "99+" : count}</span> : null;
}
