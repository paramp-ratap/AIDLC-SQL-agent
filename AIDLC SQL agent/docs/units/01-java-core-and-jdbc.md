# Lesson 2 — Our first Java query engine and real database join

Construction unit F0–F2, first fixed-query fixture · 19 December 2026

## 1. The task and actual outcome

The goal of this unit is to execute the small late-delivery investigation using two separately running databases. We have implemented a Java build, a row model, SQL predicate semantics, local filtering and projection, an in-memory inner hash join, and a JDBC-based source reader. PostgreSQL owns five sample order records; MySQL owns six sample payment records. Both are real Docker database containers with separate read-only accounts. Our Java process reads each source, applies a predetermined investigation plan and combines the data.

The application produced the expected result from both its original in-memory fixture and actual JDBC database sources.

| order_id | payment_seq | amount |
|---|---:|---:|
| A101 | 1 | 500.00 |
| A101 | 2 | 250.00 |
| C103 | 2 | 1500.00 |

These are synthetic sample records. They are distinct from the historical Olist data and have a deliberately small, hand-verifiable result. The test suite passed **18 unit tests and 2 database integration tests**. The F2 historical Olist query and F3/F4 feasibility requirements remain ahead.

## 2. The actual execution path

```mermaid
flowchart TD
    P[PostgreSQL orders: 5 rows] --> R[JdbcRowReader]
    M[MySQL payments: 6 rows] --> S[JdbcRowReader]
    R --> F[Filter late delivered orders]
    S --> G[Filter positive payment rows]
    F --> H[HashJoin matches order_id]
    G --> H
    H --> J[Project order ID, payment sequence and amount]
    J --> O[Three evidence rows]
```

The JDBC route is in [JdbcLateDeliveryDemo.java](../../backend/src/main/java/io/github/jainam2808/fqe/demo/JdbcLateDeliveryDemo.java). It obtains two lists of canonical rows through [JdbcRowReader.java](../../backend/src/main/java/io/github/jainam2808/fqe/connector/JdbcRowReader.java), then invokes [LateDeliveryInvestigation.java](../../backend/src/main/java/io/github/jainam2808/fqe/demo/LateDeliveryInvestigation.java). The investigation uses the same execution operators as the [in-memory demonstration](../../backend/src/main/java/io/github/jainam2808/fqe/demo/LateDeliveryDemo.java), allowing the two input paths to be tested against one another. The source import requests are two separate SQL statements; the combined result is produced by Java, not by either source database's join implementation.

## 3. Java build concepts you should understand

- **JDK** is the toolchain containing `javac`, which compiles Java source, and the `java` command, which runs compiled code using the JVM.
- **Maven** coordinates the build lifecycle, dependency downloads, compilation, tests and packaging. A Maven build reads `pom.xml`, the project's dependency and build description.
- **Maven Wrapper** pins the project's Maven version so contributors can use `mvnw.cmd` without installing global Maven first. We use Wrapper 3.3.4 and Maven 3.9.16. The wrapper archive was verified against its published checksum, and the Maven archive against its published SHA-512; the generated wrapper configuration pins the verified distribution SHA-256.
- **Packages** organize Java classes. Our root package `io.github.jainam2808.fqe` is named after the GitHub account and the project.
- **Dependencies** such as JUnit and JDBC drivers add reusable code. JUnit is scoped to tests; PostgreSQL and MySQL drivers are scoped to the runtime classpath because the application compiles against the standard Java JDBC API. Java selects a registered driver for a JDBC URL when the process runs.
- **JUnit** defines unit and integration assertions. Surefire runs the normal unit tests with `test`; Failsafe runs real database integration tests under the explicitly selected `database-integration` profile.

Read [pom.xml](../../backend/pom.xml). It contains the Java version, JUnit 6.1.1, PostgreSQL JDBC 42.7.15, MySQL Connector/J 26.10.0 and the configuration for the build/test/run plugins. These versions were resolved successfully in the actual Maven build.

## 4. Row and SQL predicate representation

[Row.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/Row.java) is a Java `record`. A record generates common value-object functionality such as an accessor, equality, hash code and string representation from its components. It can also declare a constructor that validates and copies the incoming values. Here each row contains a positional `List<Object>` of canonical SQL scalar values (`String`, `Long`, `BigDecimal`, `Boolean`, `LocalDate`, `Instant` or null). The copy is made unmodifiable, so code cannot accidentally replace a value in a row after its creation.

There is a Java-specific detail: `List.copyOf()` returns an unmodifiable list but rejects null elements. SQL rows are allowed to contain NULL values. We instead wrap a fresh `ArrayList` in `Collections.unmodifiableList`, which preserves those nulls. Tests verify that modifying the original list cannot change the row, and direct modification of the returned values is rejected.

SQL comparisons return three possible logical states. `TRUE` means the condition qualifies, `FALSE` means it fails, and `UNKNOWN` means it cannot be determined from a NULL operand. `WHERE` retains only `TRUE`. We represent the states using the `SqlTruth` enum, and implement the relevant operations in [SqlComparison.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/SqlComparison.java).

For example, if an order's delivery date is missing, `delivered_date > estimated_delivery_date` yields `UNKNOWN`. That row is excluded by the late-delivery filter. The engine does not accidentally treat a missing date as zero, today or an early delivery. Read [RelationalOperators.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/RelationalOperators.java) to see how a `Function<Row, SqlTruth>` lambda is evaluated for each row. Projection creates a new row using selected column indexes; data order and repetitions are preserved.

Money uses `BigDecimal` because floating-point doubles cannot represent all decimal currency values exactly. Another useful distinction: `BigDecimal.equals()` includes scale, so `12.50` and `12.500` are different Java objects for equality. `compareTo()` treats them as numerically equal. We implement comparison semantics deliberately and normalize decimal hash keys with `stripTrailingZeros()` before hashing so comparison and joining agree.

## 5. The inner hash join explained

Imagine the right-hand input contains `(A101, 1, 500)` and `(A101, 2, 250)`. Constructing a `Map<Object, List<Row>>` indexes the two payment rows by their shared order ID. When the left-hand order with ID A101 is processed, one hash lookup retrieves both payment rows. The engine emits two combined rows. A simple `Map<Object, Row>` would overwrite a previous duplicate key and produce an incorrect result.

The implementation in [HashJoin.java](../../backend/src/main/java/io/github/jainam2808/fqe/execution/HashJoin.java) has two phases.

1. **Build:** scan the right input and create the hash index from non-null keys. Check the build-row limit before retaining another row.
2. **Probe:** scan the left input and look up each non-null key. Concatenate each matching right row, checking the output-row limit before emitting another result.

The implementation validates compatible key types. Null keys are skipped because SQL inner equality joins do not match NULL with NULL. Repeated matches preserve SQL bag semantics. We return left columns followed by right columns so the fixed query plan can select the correct output indexes.

A nested-loop join would compare every row on one side against every row on the other, costing O(B×P) comparisons for B build and P probe rows. A hash join has expected O(B+P+O) time, where O is the number of matching rows emitted, under normal hash distribution. The additional hash index uses O(B) space and the materialized output uses O(O) space. Our current input lists are already materialized before the operator begins, so the complete process also retains both source inputs. Our row-count caps are elementary resource limits; precise memory accounting, streaming, cost-based build-side selection and spill-to-disk are later engineering work.

The implementation fails explicitly with `QueryLimitExceededException` when it crosses the build or output cap. It does not return a truncated result as a successful answer. This is important because a partial result could mislead the analyst. The tests cover empty inputs, duplicate combinations, NULL keys, decimal scale, incompatible key types and exact/overflowing limits.

## 6. How JDBC and Docker make the input genuinely federated

The fixture is managed with [infra/compose.yaml](../../infra/compose.yaml). Docker starts one PostgreSQL process and one MySQL process with independent data volumes and private local networks. Only their local loopback ports (15432 and 13306) are exposed to the Java development process. Both use images pinned to the digests verified during planning. The initialization files create their own schema/table, load their own synthetic data and restrict `fqe_reader` to read-only access. We verified both fixture counts and that both readers were denied harmless UPDATE statements.

**JDBC** (Java Database Connectivity) is Java's standard database-access API. The database-specific JDBC drivers translate standard Java calls into each database's wire protocol. Our `JdbcRowReader` opens a `Connection`, creates a `PreparedStatement` for an internally defined SQL request, calls `executeQuery()`, and uses `ResultSet.next()` to iterate records. The `RowMapper` interface converts source fields into canonical Java values such as `LocalDate`, `Long` and `BigDecimal`.

The `try-with-resources` syntax automatically closes a connection, statement and result set at scope exit, including when an exception is thrown. This is an important Java skill for database access. See how nested resources are closed in reverse order. Reader credentials enforce the source permissions; `setReadOnly(true)` adds the connection-level intention. We also configure a short query timeout and bounded source row count. `setMaxRows(maxRows + 1)` lets us detect an extra record and fail rather than hide a result truncation. The integration test proves this behavior on PostgreSQL.

We read both complete tiny relations sequentially for this first vertical slice and perform the filter and join in Java. A later supported SQL parser and physical planner will decide which operations may be delegated to the sources. JDBC drivers may buffer results, so we are not claiming robust stream/backpressure behavior at this milestone. There is no connection pool, concurrent scheduling or configurable remote source admission yet.

## 7. Actual challenges encountered and fixes

| Challenge | Root cause | Resolution and evidence |
|---|---|---|
| Maven wrapper checksum retrieval failed | The official wrapper distribution had a published SHA-1 file but no SHA-256 or SHA-512 sidecar at its Maven Central location | Checked the published checksum options, verified the wrapper's published SHA-1, separately validated the Maven distribution's published SHA-512, and pinned its computed SHA-256 in wrapper configuration. Maven validation passed. |
| The wrapper archive contained an extra debug script | The standard wrapper distribution includes more files than our project needs | Extracted the required two official scripts, checking an already extracted file against the same archive, and retained the minimal wrapper properties. |
| PostgreSQL rejected `Asia/Calcutta` during the first Java connection | PgJDBC uses the JVM default time zone during startup; the local Debian-based PostgreSQL image did not recognize that legacy Windows tzdata alias | Set the Maven launcher and forked test JVM default time zone to UTC, without changing Windows' global setting. Database integration tests then passed. This is a known driver behavior. [PgJDBC issue](https://github.com/pgjdbc/pgjdbc/issues/2311). |
| The initial `exec:java` demo produced a MySQL driver background-thread warning | `exec:java` runs the application in Maven's JVM; the driver keeps a cleanup thread in that JVM beyond the demo's connection closure | Changed the runnable demo to a separate Java process using `exec:exec`, the same approach documented for separate process execution by the [Exec Maven plugin](https://www.mojohaus.org/exec-maven-plugin/usage.html). The actual database results remained correct and the demo exited cleanly. |

These are real issues encountered during this unit. They matter in interviews because they show how to identify the failing layer, verify the cause, change the appropriate configuration, and rerun the original failing test. None of them is a claim about production deployment or benchmark performance.

## 8. How to reproduce the milestone

From the project root, start the two database sources if they are stopped and then run the verification script. On this machine, local password settings already exist in `infra/.env`. For a fresh checkout, see [infra/README.md](../../infra/README.md) to create an ignored local environment file before starting the containers.

```powershell
docker compose --env-file infra/.env -f infra/compose.yaml up -d --wait
.\infra\verify-federation.ps1
```

For a unit-test-only run without connecting to a database:

```powershell
Set-Location backend
.\mvnw.cmd -B -ntp test
```

`verify-federation.ps1` restores the initial process-level credential values after execution. It uses reader credentials only and prints the fixture result, never passwords. Database health was verified before running tests. The raw Olist archive remains outside Git, and this unit does not modify hosted databases.

## 9. Interview questions for this unit

[Read the questions and answers in the interview handbook](18-software-engineering-interviews.md#unit-01-questions).

## 10. What's next

Proceed with source catalog and SQL parsing for the first explicit grammar subset, while keeping the current fixed investigation as a regression oracle. Introduce Calcite parsing and the binding/lowering step, then measure safe predicate and projection pushdown on identical queries. Expand source limits and workloads, execute the historical Olist fixture with exact independent counts, and tackle cancellation and scheduling in their dedicated feasibility units. MongoDB, the agentic interface and web app will follow proven core behavior.
