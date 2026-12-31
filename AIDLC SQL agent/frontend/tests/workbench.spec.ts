// Learning walkthrough: Browser scenarios exercise workbench interactions through the normal UI, including validated query behavior and visible results.
import { test, expect, type Page } from "@playwright/test";
import path from "node:path";

const artifacts = path.resolve("../benchmarks/runs/workbench");
const evidence = `SELECT o.order_id,p.payment_seq,r.record_id,p.amount,r.rating
FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id
JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id
WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND p.amount>0 AND r.rating<=2
ORDER BY o.order_id,p.payment_seq,r.record_id`;
const summary = "Olist · late delivery summary";
const sql = (page: Page) => page.getByRole("textbox", { name: "SQL query" });
const output = (page: Page) => page.locator(".output-card");
async function connect(page: Page, reviewer = false) {
  await page.goto("/");
  const token = process.env[reviewer ? "FQE_REVIEWER_TOKEN" : "FQE_API_TOKEN"];
  if (!token) throw new Error("Required workbench token is missing");
  await page.getByLabel("API token").fill(token);
  await page.getByRole("button", { name: "Connect", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "Query workspace" }),
  ).toBeVisible();
  await expect(page.getByText("API connected", { exact: true })).toBeVisible();
  await expect(
    page.getByRole("button", { name: "feedback.olist_reviews", exact: true }),
  ).toBeVisible();
}
async function run(page: Page) {
  await page.getByRole("button", { name: "Run query", exact: true }).click();
  await expect(
    output(page).getByText("succeeded", { exact: true }),
  ).toBeVisible();
  await expect(page.locator(".data-grid")).toBeVisible();
}
function dataRows(page: Page) {
  return page.locator(".data-grid tbody tr");
}

test("authenticated catalog, three-source aggregation, plans, comparison and durable ownership", async ({
  page,
}) => {
  await page.goto("/");
  await page.getByLabel("API token").fill("invalid-token");
  await page.getByRole("button", { name: "Connect", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText("UNAUTHORIZED");
  await connect(page);
  await page
    .getByRole("textbox", { name: "Search catalog" })
    .fill("olist_reviews");
  await page
    .getByRole("button", { name: "feedback.olist_reviews", exact: true })
    .click();
  await expect(page.getByText("record_id", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Preview query" }).click();
  await expect(sql(page)).toHaveValue(/FROM "mongo"\."feedback"\."olist_reviews"/);
  await run(page);
  await expect(dataRows(page)).toHaveCount(25);
  await page.getByRole("textbox", { name: "Search catalog" }).clear();
  await page.getByLabel("Load example query").selectOption(summary);
  const admission = page.waitForResponse(
    (r) =>
      r.url().endsWith("/v1/queries") &&
      r.request().method() === "POST" &&
      r.status() === 202,
  );
  const started = Date.now();
  await run(page);
  const queryId = (await (await admission).json()).queryId as string;
  await expect(dataRows(page)).toHaveCount(2);
  await expect(dataRows(page).nth(0)).toContainText("3577");
  await expect(dataRows(page).nth(0)).toContainText("635234.56");
  await expect(dataRows(page).nth(1)).toContainText("88484.04");
  console.log(
    `Browser submit-through-visible-summary: ${Date.now() - started} ms`,
  );
  await page.screenshot({
    path: path.join(artifacts, "workbench-results.png"),
    fullPage: false,
  });
  await output(page).getByRole("button", { name: "Execution plan" }).click();
  await expect(output(page).getByText("3 relations")).toBeVisible();
  await expect(
    output(page).getByText("mongo.feedback.olist_reviews", { exact: true }),
  ).toBeVisible();
  await page.screenshot({
    path: path.join(artifacts, "workbench-plan.png"),
    fullPage: true,
  });
  await output(page).getByRole("button", { name: "Metrics" }).click();
  await expect(
    output(page).getByText("124,987", { exact: true }),
  ).toBeVisible();
  await expect(output(page).getByText(/4,162 input rows/)).toBeVisible();
  await page.getByRole("button", { name: "Compare", exact: true }).click();
  await expect(
    output(page).getByText("Exact ordered result digests match"),
  ).toBeVisible({ timeout: 45_000 });
  await expect(
    output(page).getByText("302,551", { exact: true }),
  ).toBeVisible();
  await page.screenshot({
    path: path.join(artifacts, "workbench-compare.png"),
    fullPage: false,
  });
  await page.getByRole("button", { name: "Sign out" }).click();
  await connect(page, true);
  const history = await page.request.get("/v1/queries?limit=30", {
    headers: { Authorization: `Bearer ${process.env.FQE_REVIEWER_TOKEN}` },
  });
  expect(
    (await history.json()).some(
      (job: { queryId: string }) => job.queryId === queryId,
    ),
  ).toBe(false);
  const forbidden = await page.request.get(`/v1/queries/${queryId}`, {
    headers: { Authorization: `Bearer ${process.env.FQE_REVIEWER_TOKEN}` },
  });
  expect(forbidden.status()).toBe(404);
  await expect(
    page.evaluate(() => ({
      local: localStorage.length,
      session: sessionStorage.length,
    })),
  ).resolves.toEqual({ local: 0, session: 0 });
  await page.reload();
  await expect(
    page.getByRole("heading", { name: "Connect to workbench" }),
  ).toBeVisible();
});

test("exact evidence, result pagination, history restoration and validation failure", async ({
  page,
}) => {
  await connect(page);
  await sql(page).fill(evidence);
  await run(page);
  await expect(page.getByText("1–50 of 4,162")).toBeVisible();
  await expect(dataRows(page)).toHaveCount(50);
  await page.getByRole("button", { name: "Next page" }).click();
  await expect(page.getByText("51–100 of 4,162")).toBeVisible();
  await expect(dataRows(page).first().locator("td").first()).toHaveText("51");
  await page.getByRole("button", { name: "Previous page" }).click();
  await expect(page.getByText("1–50 of 4,162")).toBeVisible();
  await sql(page).fill("SELECT invalid_column FROM pg.commerce.olist_orders");
  await page.getByRole("button", { name: "Run query", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText("INVALID_REQUEST");
  await expect(page.locator(".data-grid")).toHaveCount(0);
  await page.getByRole("button", { name: "Dismiss error" }).click();
  await page
    .locator(".history-row")
    .filter({
      hasText: "SELECT o.order_id,p.payment_seq,r.record_id,p.amount,r.rating",
    })
    .first()
    .click();
  await expect(sql(page)).toHaveValue(evidence);
  await expect(page.getByText("1–50 of 4,162")).toBeVisible();
});

test("cancellation and narrow viewport", async ({ page }) => {
  await connect(page);
  await sql(page).fill(evidence);
  await page.getByRole("button", { name: "Run query", exact: true }).click();
  await page.getByRole("button", { name: "Cancel query" }).click();
  await expect(
    output(page).getByText("cancelled", { exact: true }),
  ).toBeVisible();
  await page.setViewportSize({ width: 390, height: 844 });
  await expect(
    page.getByRole("heading", { name: "Query workspace" }),
  ).toBeVisible();
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth),
  ).toBeLessThanOrEqual(390);
  await page.screenshot({
    path: path.join(artifacts, "workbench-mobile.png"),
    fullPage: true,
  });
});

test("local AI proposal can be reviewed and executed explicitly", async ({
  page,
}) => {
  test.skip(
    process.env.FQE_TEST_AI !== "1",
    "Enable FQE_TEST_AI for local inference",
  );
  await connect(page);
  await page.getByRole("button", { name: "AI assistant" }).click();
  await page
    .getByLabel("Describe the data you need")
    .fill(
      "From mongo.feedback.olist_reviews, count review records per rating. Return rating and review_count using COUNT(*) grouped by rating and sorted by rating ascending.",
    );
  let submissions = 0;
  page.on("request", (request) => {
    if (request.url().endsWith("/v1/queries") && request.method() === "POST")
      submissions++;
  });
  const started = Date.now();
  await page.getByRole("button", { name: "Generate SQL" }).click();
  await expect(
    page.getByRole("button", { name: "Use SQL in editor" }),
  ).toBeVisible({ timeout: 125_000 });
  console.log(`Browser AI proposal visible: ${Date.now() - started} ms`);
  expect(submissions).toBe(0);
  await page.screenshot({
    path: path.join(artifacts, "workbench-ai.png"),
    fullPage: false,
  });
  await page.getByRole("button", { name: "Use SQL in editor" }).click();
  await expect(sql(page)).toHaveValue(/COUNT\(\*\)/i);
  expect(submissions).toBe(0);
  await run(page);
  await expect(dataRows(page)).toHaveCount(5);
  const values = await dataRows(page).evaluateAll((rows) =>
    rows.map((row) =>
      Array.from(row.querySelectorAll("td"))
        .slice(1)
        .map((td) => td.textContent),
    ),
  );
  expect(values).toEqual([
    ["1", "11424"],
    ["2", "3151"],
    ["3", "8179"],
    ["4", "19142"],
    ["5", "57328"],
  ]);
});

test("unrelated operations domain returns exact region summaries", async ({
  page,
}) => {
  await connect(page);
  await page
    .getByLabel("Load example query")
    .selectOption("Operations · costs by region");
  await run(page);
  await expect(dataRows(page)).toHaveCount(4);
  const values = await dataRows(page).evaluateAll((rows) =>
    rows.map((row) =>
      Array.from(row.querySelectorAll("td"))
        .slice(1)
        .map((td) => td.textContent),
    ),
  );
  expect(values).toEqual([
    ["east", "31", "18079.89"],
    ["north", "35", "19025.19"],
    ["south", "35", "19336.18"],
    ["west", "38", "20303.40"],
  ]);
});
