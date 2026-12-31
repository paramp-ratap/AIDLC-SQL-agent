# What are we building?

An explanation in 20 points, intended to be read before the detailed architecture and interview notes. The application is still under construction, with the Java query engine, three-source historical Olist execution, persistent REST jobs, local AI planning, API authentication, and runtime database catalog/schema discovery implemented. The tiny records below are teaching examples. See [the exact current project scope and Trino/BigQuery comparison](PROJECT-SCOPE-AND-QUERY-ENGINES.md) and the maintained [reading guide](LEARNING-GUIDE.md).

## 1. The problem we are solving

Organizations often have related information in different systems, which makes it difficult to ask a question that requires data from two or more of them. Our project will give a user one place to ask that question and retrieve a combined answer from the relevant databases.

Example: A marketplace wants to investigate orders which arrived late, had a recorded payment and received negative customer feedback. The information may be spread across independent order, payment and feedback systems.

## 2. Why would a company have multiple databases?

Large organizations often divide applications into independently maintained services. An order service may have its own PostgreSQL database, a billing service may use MySQL, and a feedback service may store documents in MongoDB. Different teams, older systems and separate requirements explain these choices. Related data can also be split between databases that use the same technology.

A small business can often achieve the same application functionality with one relational database. Our project targets circumstances where the sources already exist independently, and consolidating them would require additional engineering or change how teams access their data.

## 3. Who would use this project?

The primary user is a data engineer, analyst or backend engineer who investigates information across systems. For example, an analyst wants to identify delivery issues, an engineer wants to check records across a service boundary, or an internal tool needs to produce a cross-system report. The users have authorized, read-only access to the relevant source records.

An ordinary shopper continues using the marketplace’s normal website. The query engine is an internal infrastructure tool for answering operational questions, rather than a service that every checkout or payment depends on.

## 4. Let us understand the data with a tiny example

Imagine these fictional database records. They deliberately use the same `order_id`, allowing related data to be located across the systems.

**PostgreSQL — order records**

| Order | Estimated delivery | Actual delivery |
|---|---|---|
| A101 | 10 June | 13 June |
| A102 | 10 June | 10 June |
| A103 | 10 June | 15 June |

**MySQL — payment records**

| Order | Recorded amount |
|---|---:|
| A101 | ₹1,000 |
| A102 | ₹500 |
| A103 | ₹1,500 |

**MongoDB — review records**

| Order | Rating out of 5 |
|---|---:|
| A101 | 1 |
| A102 | 2 |
| A103 | 4 |

If the question is “Which orders arrived late, have a positive recorded payment and received a rating of 1 or 2?”, the correct result from this example is **A101**. A102 arrived on time, and A103 received a high rating. The real Olist dataset uses Brazilian reais (BRL); the rupee amounts here are fictional teaching examples.

## 5. How would someone answer this question today without our engine?

They could write a script which calls PostgreSQL for late orders, calls MySQL for payment records, calls MongoDB for reviews, and then uses application code to match order IDs and apply the remaining conditions. A developer can also build a dedicated API endpoint that performs those steps for a fixed business feature.

That is a perfectly reasonable design for a small, stable set of questions. The drawback becomes important when analysts repeatedly ask different cross-system questions, because someone must keep implementing and maintaining source-specific data retrieval and combination logic.

## 6. Why would someone want to write one query?

A single SQL statement gives the person a convenient, declarative way to express **what result they want**. The federation engine handles **how to obtain and combine it**. The user does not need to manually coordinate database clients, move intermediate data, match keys or write a new endpoint for each supported investigation.

One query does not mean only one operation reaches a database. Our engine will still execute multiple smaller source-specific database requests behind the scenes when needed. It combines their results centrally and returns one result set.

The benefit is reusable automation and a consistent query interface. Performance still depends on the plan, network, database load and available resources.

## 7. Why a general query engine instead of one fixed report?

Suppose the same team needs other questions tomorrow. They might ask for late orders paid above a certain amount, orders with low review ratings in a particular state, or payment totals by customer region. These questions change the selected columns, filtering conditions, joins and sometimes grouping. An engine that supports those SQL operations can answer the new combinations without the application developer adding bespoke code for each question.

Our current version deliberately supports only a carefully defined subset of these operations. The runtime catalog now discovers configured readable sources and typed fields at startup, and the engine has been independently verified on an IT operations dataset as well as expanded Olist data. A user's question requiring an unavailable SQL feature will produce a clear validation error or clarification.

## 8. Why not copy all the data into one warehouse?

A data warehouse is often the better choice for repeated large analytical reports, because it can optimize data for that purpose. It requires ingestion or replication and may introduce a delay between an operational record changing and its appearance in analytical storage.

Federated querying is useful when an authorized engineer needs to inspect data where it already lives, ask ad-hoc questions, or explore data before building a permanent pipeline. It can avoid copying entire datasets for each investigation. It may put extra load on operational databases and cannot guarantee the same point-in-time snapshot across independently managed sources. 
These are concrete design trade-offs we will demonstrate.

## 9. What exactly is our product?

The product is a **workload-aware federated SQL engine with an optional AI query assistant**. It is a Java backend that accepts a supported query, identifies the relevant source databases, plans an efficient execution, retrieves and joins data, and returns the result with information about how it was obtained.

The web application will give the user a place to enter the query, inspect the available databases, view results, see the execution plan, and compare baseline and optimized execution. It is the interface to the engine.

## 10. How will the user interact with the finished application?

The user opens our web app and sees connected data sources and their available tables or logical collections. They can enter SQL directly, or use the AI assistant to turn an English question into a proposed query.

The application validates the proposal, displays the query and relevant assumptions, executes an accepted query, and shows the returned rows. The user can inspect execution details, including source operations, rows transferred, timings, and the query status. If a source is down or the request exceeds its allowed budget, the user sees a useful error.

## 11. What might a real submitted query look like?

Using the project’s logical Olist schema, the user can express the rule in a single SQL query.

```sql
SELECT o.order_id, p.payment_seq, r.record_id, p.amount, r.rating
FROM pg.commerce.olist_orders AS o
JOIN mysql.billing.olist_payments AS p ON o.order_id = p.order_id
JOIN mongo.feedback.olist_reviews AS r ON o.order_id = r.order_id
WHERE o.status = 'delivered'
  AND o.delivered_date > o.estimated_delivery_date
  AND p.amount > 0
  AND r.rating <= 2
ORDER BY o.order_id, p.payment_seq, r.record_id
LIMIT 100
```

The names `pg`, `mysql` and `mongo` tell the engine where each relation is located. `JOIN` specifies how records are related. `WHERE` describes which records qualify. `LIMIT` bounds the number of rows presented. An order with multiple qualifying payments or reviews can legitimately appear several times; the rows represent evidence pairs, and a distinct order count is a separate operation.

## 12. What happens internally when someone submits that single query?

```mermaid
flowchart TD
    Q[One SQL query] --> P[Our Java engine parses and plans it]
    P --> O[PostgreSQL: eligible orders]
    P --> B[MySQL: eligible payments]
    P --> V[MongoDB: eligible reviews]
    O --> J[Our Java engine joins matching order IDs]
    B --> J
    V --> J
    J --> R[One combined result and execution details]
```

Conceptually, the engine recognizes the three sources, creates source-specific requests for the needed fields and filters, and retrieves intermediate rows. It applies any remaining filters and joins them using matching identifiers. It sorts and limits the result according to the supported query. The precise sequence depends on the plan and must preserve the original query's meaning.

## 13. What does federated actually mean?

Federation means that multiple independent data sources participate in the same submitted query. They remain separate systems, while the query engine translates, coordinates and combines their results through a common interface. A useful analogy is a single SQL interface over data owned by different services.

Our first version uses one Java process to coordinate the work and can run eligible source operations concurrently. That is source federation. A future implementation with multiple execution processes would separately address distributed computation. We do not need multiple execution servers to demonstrate federation itself.

## 14. What is the main backend algorithm we will write?

We will implement a hash join. One input's rows are placed in a hash map keyed by `order_id`. The engine reads the other input, looks up its key in the map, and emits the combinations of matching rows. For example, if one order has two payments and two qualifying reviews, the three-way evidence result can contain four payment/review pairs. Returning only one match would lose valid records.

This involves Java data structures, type handling, duplicate preservation, null behavior, memory limits and tests. It is meaningful backend programming beyond retrieving a few records with a database driver.

## 15. Why does query optimization matter?

There is a difference between reading all records into Java and filtering later, versus asking each database to return only relevant records and columns. The latter is called predicate and projection pushdown when the connector supports equivalent behavior.

In the verified historical Olist data, the three relations contain 302,551 records in total. Applying the separate eligibility filters independently leaves 124,986 records. That difference gives us a concrete opportunity to reduce adapter-emitted data. It is an expectation calculated from the dataset; our future engine must prove the same results and measure the actual row and byte reductions. We will also compare join ordering and the amount of intermediate data handled.

## 16. Why do we need workload protection and failure handling?

Imagine ten analysts submit queries at once, one source database responds slowly, and another receives more connections than it can safely handle. Allowing every request to run without limits can exhaust connection pools or memory and affect other work.

Our backend will have bounded concurrent operations, a waiting queue, per-source limits, deadlines and cancellation. It will report failed queries accurately and release resources when an execution finishes or is interrupted. We will test source failure, cancellation and overload in a controlled environment. This is the workload-aware aspect of the project, and a major reason to study concurrency and reliability.

## 17. Where does Agentic AI fit?

The agent is a companion to the SQL engine. When the user asks a question in natural language, it can inspect relevant table schemas, identify available fields and relationships, propose a query, and use our validation tool to correct a limited number of mistakes. It can request clarification if a business term is ambiguous.

For example, “paid orders” could mean positive recorded payment rows or full settlement of an invoice. The agent should clarify the intended meaning rather than asserting a business fact the data does not establish. Every accepted SQL proposal goes through our deterministic validator and our real query engine. No AI-generated answer should invent a result.

## 18. Where are we getting the data, and is this an actual company system?

We downloaded and inspected version 2 of the public Olist marketplace dataset from Kaggle. It contains 99,441 order records, 103,886 payment records and 99,224 review records. It is anonymized historical commerce data and is licensed for noncommercial use. [Olist dataset](https://www.kaggle.com/datasets/olistbr/brazilian-ecommerce)

We will deliberately load related files into PostgreSQL, MySQL and MongoDB to simulate independently managed sources. The real Olist database topology is unknown. The verified archive contains 3,985 distinct historical orders meeting the three filtered conditions and 4,162 evidence pairs, calculated independently during data inspection. Our engine must reproduce these results on the corresponding full historical fixture when the initial SQL scope supports the query. Use original synthetic data for the public hosted demo; keep Olist local and respect its license.

## 19. Why build this when Trino and BigQuery already exist?

Existing production query engines are substantial platforms with more capabilities and years of engineering.

Our project is a focused implementation to learn and prove engineering fundamentals: building a correct physical query engine, measuring safe optimizations, and designing bounded concurrency and failure behavior in Java. That is valuable for a portfolio if we can explain and demonstrate the implementation and trade-offs. A company may appropriately choose Trino or another mature engine in production. Our project's commercial differentiation is unproven, and we will describe it honestly.

Shopify documents production use of Trino, and Google BigQuery documents federation across external databases. Trino's documentation also explains query workload resource controls. [Shopify engineering](https://shopify.engineering/faster-trino-query-execution-infrastructure), [BigQuery federated queries](https://docs.cloud.google.com/bigquery/docs/federated-queries-intro), [Trino resource groups](https://trino.io/docs/current/admin/resource-groups.html).

## 20. What will we actually deliver and how will we know this project is worth it?

We first deliver a Java execution engine that reads and correctly joins records from PostgreSQL and MySQL. Then we add a supported SQL parser, safe optimizations and bounded execution. Once that works, we add MongoDB, an AI proposal interface, an explanatory web workbench, reproducible tests, performance reports and a small free-hosted demo.

Three early go/no-go checks keep this project meaningful: exact cross-database query results, a measured optimization that preserves those results while reducing unnecessary transfers, and predictable behavior when a source fails or a query is cancelled. Our eventual GitHub portfolio will show the source code, test cases, design choices, actual measurements, and limitations. You will be able to explain what you built, why each component exists, and what happened during implementation.

**In one sentence:** we are building a Java backend that accepts one data question spanning independent databases and executes it correctly, efficiently and within explicit resource limits, with AI helping the user formulate an executable query.

For implementation detail, continue with the [Inception Foundation](00-inception-foundation.md). For progressive Java and interview explanations, use the [interview handbook](docs/units/18-software-engineering-interviews.md).
