// Learning walkthrough: Vite provides the local development server and production bundle. Its proxy connects local frontend requests to the backend while the packaged app serves both from one origin.
import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

const apiTarget = process.env.FQE_API_TARGET ?? "http://127.0.0.1:18080";

export default defineConfig({
  plugins: [react()],
  server: {
    host: "127.0.0.1",
    port: 5173,
    strictPort: true,
    proxy: { "/v1": apiTarget },
  },
  preview: {
    host: "127.0.0.1",
    port: 4173,
    strictPort: true,
    proxy: { "/v1": apiTarget },
  },
});
