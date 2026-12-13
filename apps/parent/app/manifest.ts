import type { MetadataRoute } from "next";

// Lets parents add Novrin Parent to the home screen and open it full screen, like an app.
// Served at /manifest.webmanifest; proxy.ts leaves it public because browsers fetch it without cookies.
export default function manifest(): MetadataRoute.Manifest {
  return {
    id: "/",
    name: "Novrin Parent",
    short_name: "Novrin",
    description: "Manage your children's learning on Novrin Kids.",
    start_url: "/",
    scope: "/",
    display: "standalone",
    orientation: "portrait",
    background_color: "#f7f7f4",
    theme_color: "#ffffff",
    icons: [
      { src: "/icons/icon-192.png", sizes: "192x192", type: "image/png", purpose: "any" },
      { src: "/icons/icon-512.png", sizes: "512x512", type: "image/png", purpose: "any" },
      { src: "/icons/icon-512.png", sizes: "512x512", type: "image/png", purpose: "maskable" },
    ],
  };
}
