// Learning walkthrough: Playwright configuration defines the local browser test environment, timeouts and web server behavior.
import { defineConfig } from "@playwright/test";
import path from "node:path";

const port = Number(process.env.FQE_FRONTEND_PORT ?? 4173);
const artifactDir = path.resolve("../benchmarks/runs/workbench");
export default defineConfig({
  testDir: "./tests",
  workers: 1,
  timeout: 150_000,
  expect: { timeout: 25_000 },
  reporter: [
    ["list"],
    ["json", { outputFile: path.join(artifactDir, "results.json") }],
  ],
  outputDir: path.join(artifactDir, "test-output"),
  use: {
    baseURL: `http://127.0.0.1:${port}`,
    viewport: { width: 1440, height: 1000 },
    channel: process.env.FQE_BROWSER_CHANNEL || undefined,
    trace: "off",
    screenshot: "off",
    video: "off",
  },
  webServer: {
    command: `npm run preview -- --port ${port}`,
    url: `http://127.0.0.1:${port}`,
    timeout: 30_000,
    reuseExistingServer: false,
  },
});
