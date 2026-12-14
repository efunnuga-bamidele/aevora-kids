import type { ReactNode } from "react";

/** Small line icons drawn on a 24×24 grid in the current text colour. Decorative: the text next to them carries the meaning. */
function Icon({ children, size = 24 }: { children: ReactNode; size?: number }) {
  return (
    <svg className="icon" width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2"
      strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
      {children}
    </svg>
  );
}

type P = { size?: number };
export const HomeIcon = (p: P) => <Icon {...p}><path d="M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z" /></Icon>;
export const DeviceIcon = (p: P) => <Icon {...p}><rect x="6.5" y="2.5" width="11" height="19" rx="2.5" /><path d="M11 18h2" /></Icon>;
export const InboxIcon = (p: P) => <Icon {...p}><path d="M5 4h14l2 9v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-6z" /><path d="M3 13h5l1.5 2.5h5L16 13h5" /></Icon>;
export const ChildrenIcon = (p: P) => (
  <Icon {...p}><circle cx="9" cy="8" r="3.5" /><path d="M2.5 20c.6-3.6 3.2-6 6.5-6s5.9 2.4 6.5 6" /><circle cx="17" cy="8.5" r="2.5" /><path d="M16.5 13.7c2.6.3 4.4 2.5 5 6.3" /></Icon>
);
export const MoreIcon = (p: P) => <Icon {...p}><circle cx="5" cy="12" r="1.2" /><circle cx="12" cy="12" r="1.2" /><circle cx="19" cy="12" r="1.2" /></Icon>;
export const BookIcon = (p: P) => <Icon {...p}><path d="M5 5.5A2.5 2.5 0 0 1 7.5 3H19v15H7.5A2.5 2.5 0 0 0 5 20.5z" /><path d="M5 20.5A2.5 2.5 0 0 1 7.5 18H19v3H7.5" /></Icon>;
export const SignalIcon = (p: P) => <Icon {...p}><path d="M5 20v-3M10 20v-7M15 20V9M20 20V5" /></Icon>;
export const SlidersIcon = (p: P) => <Icon {...p}><path d="M4 7h9M17 7h3M4 17h3M11 17h9" /><circle cx="15" cy="7" r="2" /><circle cx="9" cy="17" r="2" /></Icon>;
export const BoltIcon = (p: P) => <Icon {...p}><path d="M13 3 5 14h6l-1 7 8-11h-6z" /></Icon>;
export const ChatIcon = (p: P) => <Icon {...p}><path d="M4 5h16v11H9.5L4 20z" /></Icon>;
export const ChevronIcon = (p: P) => <Icon {...p}><path d="m9 6 6 6-6 6" /></Icon>;
export const PlusIcon = (p: P) => <Icon {...p}><path d="M12 5v14M5 12h14" /></Icon>;
export const SignOutIcon = (p: P) => <Icon {...p}><path d="M15 4h3a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-3M10 8l-4 4 4 4M6 12h10" /></Icon>;
export const ShieldIcon = (p: P) => <Icon {...p}><path d="M12 3 5 6v5c0 4.5 3 8.5 7 10 4-1.5 7-5.5 7-10V6z" /></Icon>;
export const ClockIcon = (p: P) => <Icon {...p}><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></Icon>;
export const MailIcon = (p: P) => <Icon {...p}><rect x="3" y="5" width="18" height="14" rx="2" /><path d="m4 7 8 6 8-6" /></Icon>;

/** The app icon (public/icons/icon.svg) inline, so the header and sign-in page need no extra download. */
export function BrandMark({ size = 32 }: { size?: number }) {
  return (
    <svg className="brand-mark" width={size} height={size} viewBox="100 100 312 312" aria-hidden="true" focusable="false">
      <rect x="100" y="100" width="312" height="312" rx="68" fill="#12724a" />
      <path d="M150 232 L256 136 L362 232 V384 H150 Z" fill="none" stroke="#fff" strokeWidth="48" strokeLinejoin="round" />
      <path d="M256 226 Q264 282 320 290 Q264 298 256 354 Q248 298 192 290 Q248 282 256 226 Z" fill="#f5c542" />
    </svg>
  );
}
