"use client";
import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { refreshDelayMs } from "@/lib/auto-refresh";

/**
 * Re-reads the page's server data on a timer while it is on screen: quickly while a command
 * is still waiting for the device, slowly otherwise, and at once when the page comes back
 * into view. Novrin Parent's WebView has no pull-to-refresh of its own before v0.2.3.
 */
export function AutoRefresh({ waiting }: { waiting: boolean }) {
  const router = useRouter();
  useEffect(() => {
    const delay = refreshDelayMs(waiting);
    const tick = () => { if (document.visibilityState === "visible") router.refresh(); };
    const timer = window.setInterval(tick, delay);
    const onShow = () => { if (document.visibilityState === "visible") router.refresh(); };
    document.addEventListener("visibilitychange", onShow);
    return () => { window.clearInterval(timer); document.removeEventListener("visibilitychange", onShow); };
  }, [router, waiting]);
  return null;
}
