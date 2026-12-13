"use client";

import Link from "next/link";

/** Shown when a page could not load, usually a weak connection. "Try again" reloads just this page. */
export default function PageError({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  return (
    <>
      <h1>This page didn&apos;t load</h1>
      <p className="muted">Check the internet connection, then try again.</p>
      <p><button type="button" onClick={() => reset()}>Try again</button> · <Link href="/">Home</Link></p>
    </>
  );
}
