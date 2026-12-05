# FV-SEC001 — Ad Performance Aggregator (Java 21)

High-throughput, low-memory CLI application in **Java 21** that aggregates ~1 GB advertising performance CSV datasets (`26,843,544` rows) by `campaign_id` and produces:

- [`results/top10_ctr.csv`](results/top10_ctr.csv) — Top 10 campaigns with the highest Click-Through Rate (`CTR = total_clicks / total_impressions`)
- [`results/top10_cpa.csv`](results/top10_cpa.csv) — Top 10 campaigns with the lowest Cost Per Acquisition (`CPA = total_spend / total_conversions`, excluding zero-conversion campaigns)

Processes the full **1.04 GB (`26.8M` rows)** dataset in **~0.25 s** with **~64 MB Max RSS** (`~41 MB` macOS peak memory footprint) using **zero external runtime libraries**.

---

## Tech Stack & Libraries Used

- **Language**: Java 21 (`--release 21`)
- **Build Tool**: Apache Maven (`3.9+`)
- **Runtime Dependencies**: **None** — 100% standard JDK (`java.nio`, `java.io`, `java.math`, `java.util.concurrent`)
- **Test Framework**: JUnit 5 (`org.junit.jupiter:junit-jupiter:5.11.4`, `test` scope only — 56 unit & integration tests)

---

## Project Structure

```text
.
├── Dockerfile                                  # Multi-stage Maven build + JRE 21 Alpine runtime
├── pom.xml                                     # Java 21 Maven configuration
├── results/
│   ├── top10_ctr.csv                           # Generated Top 10 Highest CTR report
│   └── top10_cpa.csv                           # Generated Top 10 Lowest CPA report
└── src/
    ├── main/java/vn/flinters/aggregator/
    │   ├── AdAggregatorCli.java                # CLI entrypoint & I/O validation
    │   ├── cli/CliOptions.java                 # --input / --output / --help argument parser
    │   ├── io/CsvReportWriter.java             # Exact HALF_UP CSV formatter & writer
    │   ├── model/
    │   │   ├── AggregationResult.java          # Summary record (rankings + row counters)
    │   │   ├── CampaignAccumulator.java        # Scaled-long + BigDecimal fallback accumulator
    │   │   └── CampaignMetrics.java            # Immutable per-campaign aggregated metrics
    │   └── service/
    │       ├── AdPerformanceAggregator.java    # Parallel pread slice coordinator & row parser
    │       ├── AsciiFieldParser.java           # Zero-allocation ASCII number & calendar validator
    │       ├── CampaignTable.java              # Open-addressing UTF-8 byte-slice hash table
    │       └── ChannelSliceReader.java         # Positional FileChannel line reader (no mmap)
    └── test/java/vn/flinters/aggregator/       # 56 JUnit 5 unit & end-to-end tests
```

---

## Setup & How to Run

### 1. Prepare the Dataset

Unzip `ad_data.csv.zip` from the challenge folder:

```bash
unzip fv-sec-001-software-engineer-challenge/ad_data.csv.zip -d fv-sec-001-software-engineer-challenge/
```

### 2. Build & Run Tests (Local Maven)

Requires **JDK 21+** and **Maven 3.9+**:

```bash
mvn clean package
```

To run only the JUnit 5 test suite:

```bash
mvn test
```

### 3. Run the CLI

```bash
java -Xmx256m -jar target/ad-performance-aggregator-1.0.0.jar \
  --input fv-sec-001-software-engineer-challenge/ad_data.csv \
  --output results/
```

CLI options (`--help` / `-h`):

```text
Usage: java -jar ad-performance-aggregator-1.0.0.jar --input <csv-file> --output <output-dir>

Options:
  --input <path>    Path to input CSV file (e.g., ad_data.csv)
  --output <path>   Directory where top10_ctr.csv and top10_cpa.csv will be written
  -h, --help        Show this help message
```

### 4. Run with Docker

Build the multi-stage image (compiles source and runs all JUnit 5 tests during build):

```bash
docker build -t ad-performance-aggregator .
```

Run against a host directory containing `ad_data.csv`:

```bash
docker run --rm \
  -v "$(pwd)/fv-sec-001-software-engineer-challenge:/data:ro" \
  -v "$(pwd)/results:/out" \
  ad-performance-aggregator --input /data/ad_data.csv --output /out
```

---

## Architecture & Key Design Decisions

1. **Positional `FileChannel` (`pread`) Parallelism Without `mmap`**
   - Memory-mapping (`MappedByteBuffer`) maps the entire 1 GB file into the process's virtual address space, inflating resident set size (RSS) past 1 GB as pages fault in.
   - Instead, `ChannelSliceReader` shares a single `FileChannel` across worker threads and issues concurrent positional `FileChannel.read(ByteBuffer, offset)` (`pread`) calls into a single reusable `128 KiB` `byte[]` buffer per worker, keeping process RSS around **~64 MB**.
   - **Exact Line Ownership**: The data region `[dataStartOffset, fileSize)` is partitioned into `8 MiB` logical slices. A line belongs to slice `k` if and only if its first byte starts in `[rawStart_k, rawEnd_k)`. Slices `k > 0` scan forward from `rawStart_k - 1` past the first `\n`, and slices read past `rawEnd_k` when needed to complete a line that started inside their boundary.
   - **Dynamic Work Pulling**: Worker threads pull `8 MiB` slice indices via an `AtomicInteger`, naturally load-balancing faster Performance cores and slower Efficiency cores without stragglers.

2. **Zero-Allocation Hot Path & Byte-Slice Hash Table**
   - `BufferedReader.readLine()`, `String.split(",")`, and `HashMap<String, ...>` allocate hundreds of millions of short-lived objects across 26.8M rows.
   - `AdPerformanceAggregator` scans raw UTF-8 bytes in a single left-to-right pass per row, computing an inline FNV-1a hash on `campaign_id` and probing `CampaignTable` (an open-addressing hash table keyed by raw `byte[]` slices). `String` keys and `CampaignAccumulator` instances are allocated **once per unique campaign** (50 times total, not 26.8M times), with zero lock contention via thread-local tables merged at completion.

3. **Exact Decimal Arithmetic & 64-Bit Overflow Safety**
   - Per-campaign `total_impressions` in `ad_data.csv` reach `~13.7 billion`, overflowing 32-bit `int` (`2.14 billion`); all count totals use 64-bit `long`.
   - To avoid allocating `53.6M` `BigDecimal` instances while avoiding IEEE-754 binary floating-point drift, `CampaignAccumulator` sums standard USD `spend` values (up to 4 fractional digits, safe up to `~$461 trillion`) as exact `10^-4` scaled `long`s while tracking `maxSpendScale`, converting to `BigDecimal` once per campaign at the end (with automatic `BigDecimal` fallback for `>4` fractional digits, scientific notation, or extreme magnitudes).
   - Output CSV values use exact `BigDecimal` `RoundingMode.HALF_UP` formatting (`%.2f` for `total_spend` and `CPA`, `%.4f` for `CTR`, and `null` CPA when `total_conversions == 0`), while top-K selection streams campaigns through bounded `PriorityQueue` heaps (`O(U log K)` time, `O(K)` memory) using full unrounded precision and deterministic `campaign_id` ascending tie-breaking.

4. **Strict Validation & Deterministic Multithreaded Diagnostics**
   - Validates the CSV header (handling UTF-8 BOM `\uFEFF` and `\r\n` / `\n` line endings).
   - Validates `date` as a real Gregorian calendar `YYYY-MM-DD` date directly from ASCII digits (checking month lengths and `4 / 100 / 400` leap-year rules with zero object allocations) rather than `DateTimeFormatter`.
   - Malformed rows (wrong column count, empty IDs, invalid dates, non-numeric or negative metrics) are skipped gracefully; each slice tracks its line count so warnings are emitted in exact 1-based global line-number order even in multithreaded mode.

---

## Performance & Benchmark Progression

Measured on the unzipped **1.04 GB (`1,043,304,870` bytes, `26,843,544` data rows, `50` unique campaigns)** `ad_data.csv` on Apple Silicon macOS (15 logical cores: 5P + 10E, OpenJDK, `-Xmx256m`) using `/usr/bin/time -l`:

| Iteration | Approach | Processing Time | Wall Time (`real`) | Max RSS | Instructions Retired |
|---|---|---:|---:|---:|---:|
| **Step 1 — Baseline** | `BufferedReader.readLine()` + `String.split` + per-row `BigDecimal` + `HashMap` | `3.42 s` | `3.46 s` | `307.4 MB` (`307,396,608` B) | `89.1B` (`89,145,423,304`) |
| **Step 2 — Zero-Alloc Single-Thread** | Reusable byte buffer + `CampaignTable` + scaled-`long` spend + single-pass row scan | `1.20 s` | `1.23 s` | `55.4 MB` (`55,410,688` B) | `32.8B` (`32,794,730,908`) |
| **Step 3 — Multithreaded `pread` Slices** | Shared `FileChannel` positional `pread` (`8 MiB` dynamic slices, thread-local tables, no `mmap`) | **`0.18 s – 0.26 s`** (~`0.25 s`) | **`0.23 s – 0.30 s`** | **`63.8 – 68.0 MB`** (`41–45 MB` peak footprint) | **`33.6B – 34.9B`** |

**Overall improvement**: **~13.5x faster** processing time (`3.42 s` -> `~0.25 s`), **~4.7x lower** resident memory (`307.4 MB` -> `~64 MB`), and **~2.6x fewer** CPU instructions (`89.1B` -> `~33.6B`), with bit-for-bit identical output CSVs across all three versions.

### Sample Benchmark Log (`/usr/bin/time -l`)

```text
$ /usr/bin/time -l java -Xmx256m -jar target/ad-performance-aggregator-1.0.0.jar \
    --input fv-sec-001-software-engineer-challenge/ad_data.csv --output results/
Processed 26,843,544 rows (50 unique campaigns, 0 skipped) in 0.18 s
Wrote /Users/hwngnt/coding/flinters-challenge/results/top10_ctr.csv
Wrote /Users/hwngnt/coding/flinters-challenge/results/top10_cpa.csv
        0.23 real         2.26 user         0.10 sys
            63766528  maximum resident set size
                5595  page reclaims
                   4  page faults
         33590519540  instructions retired
         10077940728  cycles elapsed
            40960792  peak memory footprint
```
