# Prompts Log

Raw, unedited prompts used during development in chronological order:

## Prompt 1

```text
Read README.md in fv-sec-001-software-engineer-challenge to understand the requirements. I want to solve this in Java 21 with Maven, using only standard Java libraries and JUnit 5 for tests. Can you set up the Maven project structure and a simple CLI entrypoint for --input and --output first?
```

## Prompt 2

```text
Looks good. Now let's implement a clean, straightforward version that streams the CSV line by line with BufferedReader and aggregates by campaign_id in memory so it won't blow up RAM on the 1GB file. Keep the code simple and easy to read for now.
```

## Prompt 3

```text
I checked AdPerformanceAggregator.processRow and noticed `date` is only checked with `date.isEmpty()`, so invalid dates like `abc` or `2025-13-45` would still pass through. Let's validate that `date` is a real calendar date in `YYYY-MM-DD` format (check digits and month/day bounds directly rather than slow DateTimeFormatter parsing if possible).

After that, please write thorough JUnit 5 tests for AdPerformanceAggregator and CsvReportWriter (sample rows from README, zero conversions, zero impressions, malformed rows including bad dates and negative values, UTF-8 BOM, > Integer.MAX_VALUE totals, and tie-breaking) and run `mvn test`.
```

## Prompt 4

```text
I ran it on the 1GB file with `/usr/bin/time -l` (with `-Xmx256m`) and got:
Processed 26,843,544 rows (50 unique campaigns, 0 skipped) in 3.42 s
3.46 real, 307396608 maximum resident set size, 89145423304 instructions retired.

~300 MB RSS and 89B instructions looks abnormally high when the map only holds 50 campaigns. It seems `line.split(",", -1)` and creating/adding `BigDecimal` on every single row is causing massive temporary object allocation and GC churn. Can you optimize this hot path for both memory and speed while keeping the code clean and preserving all our validation rules?
```

## Prompt 5

```text
This result is good, down to 1.23s and ~53MB RSS, but this is still single thread. Please split the file into byte chunks to process in multithread (avoid mmap so RSS stays low).
```

## Prompt 6

```text
let's wrap up for submission: add a multi-stage Dockerfile, check .gitignore so ad_data.csv and build artifacts aren't committed (keep the csv files in results/), and update README.md with setup/run instructions, design decisions, and our 3-step benchmark progression (3.42s -> 1.23s -> 0.25s).
```

## Prompt 7

```text
finally, create `PROMPTS.md` in the root of this repository containing all of my prompts from this conversation in chronological order, pasted raw and verbatim exactly as I typed them (do not edit, polish, summarize, or fix typos).
```

## Prompt 8

```text
one thing I noticed while reviewing the ranking step: we're still calling `.sorted().limit(topLimit)` on all campaigns. For 50 campaigns it's instant, but if a dataset has millions of unique campaigns, a bounded `PriorityQueue` of size `topLimit` (`O(U log K)`) would be much better than sorting everything. Can you switch the top-K selection to a bounded `PriorityQueue` (be careful with comparator direction so we evict the worst item in the heap, and keep exact tie-breaking) and re-run `mvn test`?
```


