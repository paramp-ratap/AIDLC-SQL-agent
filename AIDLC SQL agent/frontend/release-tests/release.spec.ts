// Learning walkthrough: End-to-end test: connect with a reviewer token, select an example, run SQL, verify exact result rows and inspect plan and comparison UI. This exercises the browser, API and actual databases together.
import { expect, test } from "@playwright/test";
import path from "node:path";

test("single-origin release serves React and exact three-source operations data", async ({page}) => {
  await page.goto("/");
  const token = process.env.FQE_REVIEWER_TOKEN;
  if (!token) throw new Error("Reviewer token not configured");
  await page.getByLabel("API token").fill(token);
  await page.getByRole("button", {name:"Connect", exact:true}).click();
  await expect(page.getByRole("heading", {name:"Query workspace"})).toBeVisible();
  await expect(page.getByText("API connected", {exact:true})).toBeVisible();
  await page.getByRole("region", {name:"Interactive demo"}).getByRole("button", {name:/Operations · costs by region/}).click();
  await expect(page.getByLabel("SQL query")).toHaveValue(/JOIN ops_mongo.operations.asset_signals/);
  await page.getByRole("button", {name:"Run query", exact:true}).click();
  const rows = page.locator(".data-grid tbody tr");
  await expect(rows).toHaveCount(4);
  expect(await rows.evaluateAll(elements=>elements.map(row=>Array.from(row.querySelectorAll("td")).slice(1).map(cell=>cell.textContent)))).toEqual([
    ["east","31","18079.89"], ["north","35","19025.19"], ["south","35","19336.18"], ["west","38","20303.40"]
  ]);
  await page.getByRole("button", {name:"Execution plan", exact:true}).click();
  await expect(page.locator(".scan-transfer")).toHaveCount(3);
  await page.getByLabel("Filter query history").fill("nonexistent-query-filter");
  await expect(page.getByText("No matching queries.")).toBeVisible();
  await page.getByLabel("Filter query history").clear();
  await page.getByRole("button", {name:"Compare", exact:true}).click();
  await expect(page.getByText("Exact ordered result digests match")).toBeVisible();
  await expect(page.locator(".compare-change")).toHaveCount(3);
  await page.screenshot({path:path.resolve("../benchmarks/runs/cloud/release-workbench.png")});
});
