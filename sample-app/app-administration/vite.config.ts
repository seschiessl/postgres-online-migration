import { defineConfig } from "vitest/config";
import path from "node:path";
import tailwindcss from "@tailwindcss/vite";
import vue from "@vitejs/plugin-vue";

// In development the API of the administration service is proxied, so the browser sees one origin (like with nginx in the image).
// ADMINISTRATION_URL=http://localhost:8080 npm run dev
export default defineConfig({
  plugins: [vue(), tailwindcss()],
  resolve: {
    alias: { "@": path.resolve(import.meta.dirname, "./src") },
  },
  server: {
    proxy: {
      "/api": { target: process.env.ADMINISTRATION_URL ?? "http://localhost:8080", changeOrigin: true, secure: true },
    },
  },
  test: {
    environment: "jsdom",
  },
});
