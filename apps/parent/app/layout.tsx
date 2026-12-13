import type { Metadata, Viewport } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "Novrin Parent",
  description: "Manage your children's learning on Novrin Kids.",
  applicationName: "Novrin Parent",
  icons: { apple: "/icons/apple-touch-icon.png" },
  appleWebApp: { capable: true, title: "Novrin Parent", statusBarStyle: "default" },
};

// viewportFit "cover" lets the CSS read env(safe-area-inset-*) in the Android app WebView and installed PWA.
export const viewport: Viewport = { width: "device-width", initialScale: 1, viewportFit: "cover", themeColor: "#ffffff" };

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="en-NG">
      <body>{children}</body>
    </html>
  );
}
