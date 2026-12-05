package vn.flinters.aggregator.service;

import vn.flinters.aggregator.model.AggregationResult;
import vn.flinters.aggregator.model.CampaignAccumulator;
import vn.flinters.aggregator.model.CampaignMetrics;
import vn.flinters.aggregator.service.AsciiFieldParser.SpendResult;
import vn.flinters.aggregator.service.AsciiFieldParser.SpendStatus;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Processes an ad performance CSV across parallel byte slices using positional {@link FileChannel}
 * reads ({@code pread}, avoiding {@code mmap}) with thread-local zero-allocation accumulators.
 */
public final class AdPerformanceAggregator {

    private static final String EXPECTED_HEADER = "campaign_id,date,impressions,clicks,spend,conversions";
    private static final int DEFAULT_TOP_LIMIT = 10;
    private static final int MAX_LOGGED_WARNINGS = 5;
    private static final long DEFAULT_SLICE_BYTES = 8L * 1024 * 1024; // 8 MiB per work unit
    private static final long[] POW10_SCALE4 = {10_000L, 1_000L, 100L, 10L, 1L};

    private static final Comparator<CampaignMetrics> CTR_BEST_FIRST =
            Comparator.comparingDouble(CampaignMetrics::ctr)
                    .reversed()
                    .thenComparing(CampaignMetrics::campaignId);

    private static final Comparator<CampaignMetrics> CPA_BEST_FIRST =
            Comparator.comparingDouble(CampaignMetrics::cpa)
                    .thenComparing(CampaignMetrics::campaignId);

    /**
     * Bounded O(U log K) top-K selector backed by a {@link PriorityQueue} of size {@code limit}.
     * Reversing {@code bestFirst} places the worst currently retained candidate at {@code peek()}
     * so inferior candidates are rejected in O(1) and displaced worst items are evicted in O(log K).
     */
    private static final class TopKSelector<T> {
        private final int limit;
        private final Comparator<T> bestFirst;
        private final PriorityQueue<T> worstAtHeadHeap;

        TopKSelector(int limit, Comparator<T> bestFirst) {
            this.limit = limit;
            this.bestFirst = bestFirst;
            this.worstAtHeadHeap = new PriorityQueue<>(limit, bestFirst.reversed());
        }

        void offer(T candidate) {
            if (worstAtHeadHeap.size() < limit) {
                worstAtHeadHeap.offer(candidate);
            } else if (bestFirst.compare(candidate, worstAtHeadHeap.peek()) < 0) {
                worstAtHeadHeap.poll();
                worstAtHeadHeap.offer(candidate);
            }
        }

        List<T> toSortedList() {
            List<T> sorted = new ArrayList<>(worstAtHeadHeap);
            sorted.sort(bestFirst);
            return List.copyOf(sorted);
        }
    }

    private record SliceWarning(long lineWithinSlice, String reason) {
    }

    private static final class SliceStats {
        long totalLines;
        long processedRows;
        long skippedRows;
        List<SliceWarning> warnings;

        void recordMalformed(long lineWithinSlice, String reason) {
            skippedRows++;
            if (warnings == null) {
                warnings = new ArrayList<>(MAX_LOGGED_WARNINGS);
            }
            if (warnings.size() < MAX_LOGGED_WARNINGS) {
                warnings.add(new SliceWarning(lineWithinSlice, reason));
            }
        }
    }

    public AggregationResult aggregate(Path inputCsv, PrintStream warningStream) throws IOException {
        return aggregate(
                inputCsv,
                DEFAULT_TOP_LIMIT,
                warningStream,
                Runtime.getRuntime().availableProcessors(),
                ChannelSliceReader.DEFAULT_BUFFER_SIZE,
                DEFAULT_SLICE_BYTES
        );
    }

    public AggregationResult aggregate(Path inputCsv, int topLimit, PrintStream warningStream) throws IOException {
        return aggregate(
                inputCsv,
                topLimit,
                warningStream,
                Runtime.getRuntime().availableProcessors(),
                ChannelSliceReader.DEFAULT_BUFFER_SIZE,
                DEFAULT_SLICE_BYTES
        );
    }

    AggregationResult aggregate(
            Path inputCsv,
            int topLimit,
            PrintStream warningStream,
            int parallelism,
            int bufferSize,
            long sliceBytes
    ) throws IOException {
        if (topLimit <= 0) {
            throw new IllegalArgumentException("topLimit must be positive, got: " + topLimit);
        }
        if (parallelism <= 0 || bufferSize <= 0 || sliceBytes <= 0L) {
            throw new IllegalArgumentException("parallelism, bufferSize, and sliceBytes must be positive");
        }

        try (FileChannel channel = FileChannel.open(inputCsv, StandardOpenOption.READ)) {
            long fileSize = channel.size();
            if (fileSize == 0L) {
                return new AggregationResult(List.of(), List.of(), 0, 0L, 0L);
            }

            ChannelSliceReader initialReader = new ChannelSliceReader(channel, fileSize, bufferSize);
            initialReader.reset(0L, fileSize, true);

            long headerLinesConsumed = 0L;
            String headerLine = null;
            while (initialReader.nextLine()) {
                headerLinesConsumed++;
                byte[] buf = initialReader.buffer();
                int start = initialReader.lineStart();
                int end = initialReader.lineEnd();

                if (!isBlankSlice(buf, start, end)) {
                    int bomAdjustedStart = stripUtf8BomBytes(buf, start, end);
                    int trimmedStart = AsciiFieldParser.trimStart(buf, bomAdjustedStart, end);
                    int trimmedEnd = AsciiFieldParser.trimEnd(buf, trimmedStart, end);
                    headerLine = new String(buf, trimmedStart, trimmedEnd - trimmedStart, StandardCharsets.UTF_8);
                    break;
                }
            }

            if (headerLine == null) {
                return new AggregationResult(List.of(), List.of(), 0, 0L, 0L);
            }

            validateHeader(headerLine);

            long dataStartOffset = initialReader.nextLineFileOffset();
            long remainingBytes = fileSize - dataStartOffset;
            if (remainingBytes <= 0L) {
                return new AggregationResult(List.of(), List.of(), 0, 0L, 0L);
            }

            int sliceCount = (int) Math.min(Integer.MAX_VALUE, (remainingBytes + sliceBytes - 1L) / sliceBytes);

            final CampaignTable mergedCampaigns;
            final long totalProcessedRows;
            final long totalSkippedRows;

            if (parallelism == 1 || sliceCount <= 1) {
                CampaignTable campaigns = new CampaignTable();
                SpendResult spendScratch = new SpendResult();
                SliceStats stats = new SliceStats();

                // Continue directly from the already-positioned initialReader with zero extra I/O
                consumeReaderInto(initialReader, campaigns, spendScratch, stats);

                mergedCampaigns = campaigns;
                totalProcessedRows = stats.processedRows;
                totalSkippedRows = stats.skippedRows;
                emitWarnings(warningStream, headerLinesConsumed, new SliceStats[]{stats}, totalSkippedRows);
            } else {
                SliceStats[] allSliceStats = new SliceStats[sliceCount];
                for (int i = 0; i < sliceCount; i++) {
                    allSliceStats[i] = new SliceStats();
                }

                int workerCount = Math.min(parallelism, sliceCount);
                AtomicInteger nextSliceIndex = new AtomicInteger(0);
                List<Future<CampaignTable>> futures = new ArrayList<>(workerCount);

                try (ExecutorService pool = Executors.newFixedThreadPool(workerCount, runnable -> {
                    Thread t = new Thread(runnable, "csv-aggregator-worker");
                    t.setDaemon(true);
                    return t;
                })) {
                    for (int w = 0; w < workerCount; w++) {
                        futures.add(pool.submit(() -> runWorker(
                                channel,
                                fileSize,
                                dataStartOffset,
                                sliceBytes,
                                sliceCount,
                                bufferSize,
                                nextSliceIndex,
                                allSliceStats
                        )));
                    }

                    mergedCampaigns = collectAndMergeWorkers(futures);
                }

                long procSum = 0L;
                long skipSum = 0L;
                for (SliceStats s : allSliceStats) {
                    procSum += s.processedRows;
                    skipSum += s.skippedRows;
                }
                totalProcessedRows = procSum;
                totalSkippedRows = skipSum;
                emitWarnings(warningStream, headerLinesConsumed, allSliceStats, totalSkippedRows);
            }

            return buildResult(mergedCampaigns, topLimit, totalProcessedRows, totalSkippedRows);
        }
    }

    private static CampaignTable runWorker(
            FileChannel channel,
            long fileSize,
            long dataStartOffset,
            long sliceBytes,
            int sliceCount,
            int bufferSize,
            AtomicInteger nextSliceIndex,
            SliceStats[] allSliceStats
    ) throws IOException {
        ChannelSliceReader reader = new ChannelSliceReader(channel, fileSize, bufferSize);
        CampaignTable localCampaigns = new CampaignTable();
        SpendResult spendScratch = new SpendResult();

        while (true) {
            int sliceIdx = nextSliceIndex.getAndIncrement();
            if (sliceIdx >= sliceCount) {
                break;
            }

            long rawStart = dataStartOffset + (long) sliceIdx * sliceBytes;
            long rawEnd = (sliceIdx == sliceCount - 1)
                    ? fileSize
                    : Math.min(fileSize, rawStart + sliceBytes);

            reader.reset(rawStart, rawEnd, sliceIdx == 0);
            consumeReaderInto(reader, localCampaigns, spendScratch, allSliceStats[sliceIdx]);
        }

        return localCampaigns;
    }

    private static CampaignTable collectAndMergeWorkers(List<Future<CampaignTable>> futures) throws IOException {
        CampaignTable primary = null;
        for (Future<CampaignTable> future : futures) {
            try {
                CampaignTable workerTable = future.get();
                if (primary == null) {
                    primary = workerTable;
                } else {
                    primary.mergeFrom(workerTable);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Aggregation interrupted", e);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IOException ioEx) {
                    throw ioEx;
                }
                if (cause instanceof RuntimeException runtimeEx) {
                    throw runtimeEx;
                }
                throw new IOException("Worker failed during CSV aggregation", cause);
            }
        }
        return primary != null ? primary : new CampaignTable();
    }

    private static void consumeReaderInto(
            ChannelSliceReader reader,
            CampaignTable campaigns,
            SpendResult spendScratch,
            SliceStats stats
    ) throws IOException {
        long localLines = 0L;
        long localProcessed = 0L;

        while (reader.nextLine()) {
            localLines++;
            byte[] buf = reader.buffer();
            int start = reader.lineStart();
            int end = reader.lineEnd();

            if (start == end) {
                continue;
            }

            if (tryFastProcessRow(buf, start, end, campaigns)) {
                localProcessed++;
                continue;
            }

            if (isBlankSlice(buf, start, end)) {
                continue;
            }

            if (processRowGeneral(buf, start, end, localLines, campaigns, spendScratch, stats)) {
                localProcessed++;
            }
        }

        stats.totalLines = localLines;
        stats.processedRows = localProcessed;
    }

    private static void emitWarnings(
            PrintStream warningStream,
            long headerLinesConsumed,
            SliceStats[] allSliceStats,
            long totalSkippedRows
    ) {
        if (warningStream == null || totalSkippedRows == 0L) {
            return;
        }

        int printed = 0;
        long lineBase = headerLinesConsumed;
        for (SliceStats slice : allSliceStats) {
            if (slice.warnings != null) {
                for (SliceWarning warning : slice.warnings) {
                    if (printed < MAX_LOGGED_WARNINGS) {
                        long globalLineNumber = lineBase + warning.lineWithinSlice();
                        warningStream.printf("Warning: Skipping malformed row at line %d: %s%n",
                                globalLineNumber, warning.reason());
                        printed++;
                    } else {
                        break;
                    }
                }
            }
            lineBase += slice.totalLines;
            if (printed >= MAX_LOGGED_WARNINGS) {
                break;
            }
        }

        if (totalSkippedRows > MAX_LOGGED_WARNINGS) {
            warningStream.println("Warning: Additional malformed rows omitted from output...");
        }
    }

    private static AggregationResult buildResult(
            CampaignTable campaigns,
            int topLimit,
            long processedRows,
            long skippedRows
    ) {
        TopKSelector<CampaignMetrics> topCtrSelector = new TopKSelector<>(topLimit, CTR_BEST_FIRST);
        TopKSelector<CampaignMetrics> topLowestCpaSelector = new TopKSelector<>(topLimit, CPA_BEST_FIRST);

        campaigns.forEachMetrics(metrics -> {
            topCtrSelector.offer(metrics);
            if (metrics.totalConversions() > 0L && metrics.cpa() != null) {
                topLowestCpaSelector.offer(metrics);
            }
        });

        return new AggregationResult(
                topCtrSelector.toSortedList(),
                topLowestCpaSelector.toSortedList(),
                campaigns.size(),
                processedRows,
                skippedRows
        );
    }

    static boolean isValidIsoDate(String date) {
        if (date == null || date.length() != 10) {
            return false;
        }
        byte[] bytes = date.getBytes(StandardCharsets.UTF_8);
        return AsciiFieldParser.isValidIsoDate(bytes, 0, bytes.length);
    }

    private static boolean isBlankSlice(byte[] buf, int start, int end) {
        return AsciiFieldParser.trimStart(buf, start, end) >= end;
    }

    private static int stripUtf8BomBytes(byte[] buf, int start, int end) {
        if (end - start >= 3
                && (buf[start] & 0xff) == 0xEF
                && (buf[start + 1] & 0xff) == 0xBB
                && (buf[start + 2] & 0xff) == 0xBF) {
            return start + 3;
        }
        return start;
    }

    private static void validateHeader(String headerLine) {
        if (!EXPECTED_HEADER.equalsIgnoreCase(headerLine)) {
            throw new IllegalArgumentException(
                    "Unexpected CSV header: '" + headerLine + "' (expected '" + EXPECTED_HEADER + "')"
            );
        }
    }

    /**
     * Single-pass fast path for standard, untrimmed CSV rows:
     * {@code campaign_id,YYYY-MM-DD,impressions,clicks,spend,conversions}.
     * Returns {@code false} without side effects on whitespace, exotic formats, or malformed input
     * so the general parser can handle trimming, fallbacks, and detailed diagnostics.
     */
    private static boolean tryFastProcessRow(
            byte[] buf,
            int lineStart,
            int lineEnd,
            CampaignTable campaigns
    ) {
        if ((buf[lineStart] & 0xff) <= ' ') {
            return false;
        }
        int i = lineStart;
        int h = 0x811c9dc5;
        while (true) {
            if (i >= lineEnd) {
                return false;
            }
            byte b = buf[i];
            if (b == ',') {
                break;
            }
            h ^= (b & 0xff);
            h *= 0x01000193;
            i++;
        }
        if (i == lineStart || (buf[i - 1] & 0xff) <= ' ') {
            return false;
        }
        int idEnd = i;
        int idHash = h ^ (h >>> 16);

        int dateStart = i + 1;
        int c1 = dateStart + 10;
        if (c1 >= lineEnd || buf[c1] != ',' || !AsciiFieldParser.isValidIsoDate(buf, dateStart, c1)) {
            return false;
        }

        i = c1 + 1;
        long impressions = 0L;
        int impStart = i;
        while (i < lineEnd) {
            byte b = buf[i];
            if (b == ',') {
                break;
            }
            int d = b - '0';
            if (Integer.compareUnsigned(d, 9) > 0) {
                return false;
            }
            impressions = impressions * 10L + d;
            i++;
        }
        int impLen = i - impStart;
        if (i >= lineEnd || impLen == 0 || impLen > 18) {
            return false;
        }

        i++;
        long clicks = 0L;
        int clicksStart = i;
        while (i < lineEnd) {
            byte b = buf[i];
            if (b == ',') {
                break;
            }
            int d = b - '0';
            if (Integer.compareUnsigned(d, 9) > 0) {
                return false;
            }
            clicks = clicks * 10L + d;
            i++;
        }
        int clicksLen = i - clicksStart;
        if (i >= lineEnd || clicksLen == 0 || clicksLen > 18) {
            return false;
        }

        i++;
        long spendInt = 0L;
        int intDigits = 0;
        while (i < lineEnd) {
            byte b = buf[i];
            if (b == ',' || b == '.') {
                break;
            }
            int d = b - '0';
            if (Integer.compareUnsigned(d, 9) > 0) {
                return false;
            }
            spendInt = spendInt * 10L + d;
            intDigits++;
            i++;
        }
        if (i >= lineEnd || intDigits > 13) {
            return false;
        }

        long spendFrac = 0L;
        int fracDigits = 0;
        if (buf[i] == '.') {
            i++;
            while (i < lineEnd) {
                byte b = buf[i];
                if (b == ',') {
                    break;
                }
                int d = b - '0';
                if (Integer.compareUnsigned(d, 9) > 0) {
                    return false;
                }
                spendFrac = spendFrac * 10L + d;
                fracDigits++;
                i++;
            }
            if (i >= lineEnd || fracDigits > 4) {
                return false;
            }
        }
        if (intDigits == 0 && fracDigits == 0) {
            return false;
        }
        long spendScaled4 = spendInt * 10_000L + spendFrac * POW10_SCALE4[fracDigits];

        i++;
        int convLen = lineEnd - i;
        if (convLen <= 0 || convLen > 18) {
            return false;
        }
        long conversions = 0L;
        for (; i < lineEnd; i++) {
            int d = buf[i] - '0';
            if (Integer.compareUnsigned(d, 9) > 0) {
                return false;
            }
            conversions = conversions * 10L + d;
        }

        campaigns.getOrCreateWithHash(buf, lineStart, idEnd, idHash)
                .addScaled(impressions, clicks, spendScaled4, fracDigits, conversions);
        return true;
    }

    private static boolean processRowGeneral(
            byte[] buf,
            int lineStart,
            int lineEnd,
            long lineWithinSlice,
            CampaignTable campaigns,
            SpendResult spendScratch,
            SliceStats stats
    ) {
        int c0 = findComma(buf, lineStart, lineEnd);
        int c1 = (c0 < 0) ? -1 : findComma(buf, c0 + 1, lineEnd);
        int c2 = (c1 < 0) ? -1 : findComma(buf, c1 + 1, lineEnd);
        int c3 = (c2 < 0) ? -1 : findComma(buf, c2 + 1, lineEnd);
        int c4 = (c3 < 0) ? -1 : findComma(buf, c3 + 1, lineEnd);

        if (c4 < 0) {
            stats.recordMalformed(lineWithinSlice,
                    "expected 6 columns, found " + countColumns(buf, lineStart, lineEnd));
            return false;
        }

        long conversions = parseTrimmedLong(buf, c4 + 1, lineEnd);
        if (conversions == AsciiFieldParser.INVALID_NUMBER && findComma(buf, c4 + 1, lineEnd) >= 0) {
            stats.recordMalformed(lineWithinSlice,
                    "expected 6 columns, found " + countColumns(buf, lineStart, lineEnd));
            return false;
        }

        int idStart = AsciiFieldParser.trimStart(buf, lineStart, c0);
        int idEnd = AsciiFieldParser.trimEnd(buf, idStart, c0);
        if (idStart >= idEnd) {
            stats.recordMalformed(lineWithinSlice, "campaign_id is empty");
            return false;
        }

        int dateStart = AsciiFieldParser.trimStart(buf, c0 + 1, c1);
        int dateEnd = AsciiFieldParser.trimEnd(buf, dateStart, c1);
        if (!AsciiFieldParser.isValidIsoDate(buf, dateStart, dateEnd)) {
            String badDate = new String(buf, dateStart, dateEnd - dateStart, StandardCharsets.UTF_8);
            stats.recordMalformed(lineWithinSlice,
                    "invalid date '" + badDate + "' (expected real YYYY-MM-DD)");
            return false;
        }

        long impressions = parseTrimmedLong(buf, c1 + 1, c2);
        long clicks = parseTrimmedLong(buf, c2 + 1, c3);
        SpendStatus spendStatus = parseTrimmedSpend(buf, c3 + 1, c4, spendScratch);

        if (impressions == AsciiFieldParser.INVALID_NUMBER
                || clicks == AsciiFieldParser.INVALID_NUMBER
                || spendStatus == SpendStatus.INVALID
                || conversions == AsciiFieldParser.INVALID_NUMBER) {
            stats.recordMalformed(lineWithinSlice, "invalid numeric value");
            return false;
        }

        if (impressions == AsciiFieldParser.NEGATIVE_VALUE
                || clicks == AsciiFieldParser.NEGATIVE_VALUE
                || spendStatus == SpendStatus.NEGATIVE
                || conversions == AsciiFieldParser.NEGATIVE_VALUE) {
            stats.recordMalformed(lineWithinSlice, "negative metric values are not allowed");
            return false;
        }

        CampaignAccumulator accumulator = campaigns.getOrCreate(buf, idStart, idEnd);
        if (spendStatus == SpendStatus.OK_SCALED) {
            accumulator.addScaled(impressions, clicks, spendScratch.scaledValue, spendScratch.scale, conversions);
        } else {
            accumulator.add(impressions, clicks, spendScratch.fallbackValue, conversions);
        }
        return true;
    }

    private static long parseTrimmedLong(byte[] buf, int rawStart, int rawEnd) {
        int start = AsciiFieldParser.trimStart(buf, rawStart, rawEnd);
        int end = AsciiFieldParser.trimEnd(buf, start, rawEnd);
        return AsciiFieldParser.parseNonNegativeLong(buf, start, end);
    }

    private static SpendStatus parseTrimmedSpend(byte[] buf, int rawStart, int rawEnd, SpendResult out) {
        int start = AsciiFieldParser.trimStart(buf, rawStart, rawEnd);
        int end = AsciiFieldParser.trimEnd(buf, start, rawEnd);
        return AsciiFieldParser.parseSpend(buf, start, end, out);
    }

    private static int findComma(byte[] buf, int start, int end) {
        for (int i = start; i < end; i++) {
            if (buf[i] == ',') {
                return i;
            }
        }
        return -1;
    }

    private static int countColumns(byte[] buf, int start, int end) {
        int columns = 1;
        for (int i = start; i < end; i++) {
            if (buf[i] == ',') {
                columns++;
            }
        }
        return columns;
    }
}
