// Learning walkthrough: This configuration points Chromium at the already running packaged release and writes JSON evidence for CI.
import { defineConfig } from "@playwright/test";
import path from "node:path";

const artifacts = path.resolve("../benchmarks/runs/cloud");
export default defineConfig({
  testDir: "./release-tests",
  workers: 1,
  timeout: 120_000,
  expect: { timeout: 35_000 },
  outputDir: path.join(artifacts, "browser-output"),
  reporter: [["list"], ["json", { outputFile: path.join(artifacts, "browser-results.json") }]],
  use: {
    baseURL: process.env.FQE_RELEASE_URL,
    channel: process.env.FQE_BROWSER_CHANNEL || undefined,
    viewport: { width: 1440, height: 1000 },
    trace: "off", screenshot: "off", video: "off",
  },
});
