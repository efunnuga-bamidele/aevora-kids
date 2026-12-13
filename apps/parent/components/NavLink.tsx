"use client";
import Link from "next/link";
import { usePathname } from "next/navigation";
import type { ReactNode } from "react";
import { isCurrent } from "@/lib/nav";

/** A main-navigation link marked aria-current="page" on its own section. Render it inside <Suspense> (it reads the URL). */
export function NavLink({ href, also, className, children }: { href: string; also?: string[]; className?: string; children: ReactNode }) {
  const current = isCurrent(usePathname(), href, also);
  return <Link href={href} className={className} aria-current={current ? "page" : undefined}>{children}</Link>;
}
