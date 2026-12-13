import Link from "next/link";

/** Shown for a device or child that is no longer there, e.g. after Back to a device that was deleted. */
export default function NotFound() {
  return (
    <>
      <h1>This page isn&apos;t here any more</h1>
      <p className="muted">It may have been deleted. Nothing else has changed.</p>
      <p><Link href="/devices">Go to Devices</Link> · <Link href="/">Home</Link></p>
    </>
  );
}
