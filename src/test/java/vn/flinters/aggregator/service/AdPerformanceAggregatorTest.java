package vn.flinters.aggregator.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import vn.flinters.aggregator.model.AggregationResult;
import vn.flinters.aggregator.model.CampaignMetrics;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdPerformanceAggregatorTest {

    @TempDir
    Path tempDir;

    private final AdPerformanceAggregator aggregator = new AdPerformanceAggregator();

    @Test
    void aggregatesSampleRowsFromReadmeAccurately() throws IOException {
        Path csv = Files.writeString(tempDir.resolve("readme_sample.csv"), """
                campaign_id,date,impressions,clicks,spend,conversions
                CMP001,2025-01-01,12000,300,45.50,12
                CMP002,2025-01-01,8000,120,28.00,4
                CMP001,2025-01-02,14000,340,48.20,15
                CMP003,2025-01-01,5000,60,15.00,3
                CMP002,2025-01-02,8500,150,31.00,5
                """);

        AggregationResult result = aggregator.aggregate(csv, null);

        assertEquals(3, result.uniqueCampaigns());
        assertEquals(5L, result.processedRows());
        assertEquals(0L, result.skippedMalformedRows());

        // CMP001: imp=26000, clicks=640, spend=93.70, conv=27 -> CTR=0.024615..., CPA=3.4703...
        // CMP002: imp=16500, clicks=270, spend=59.00, conv=9  -> CTR=0.016363..., CPA=6.5555...
        // CMP003: imp=5000,  clicks=60,  spend=15.00, conv=3  -> CTR=0.012000,    CPA=5.0000
        List<CampaignMetrics> topCtr = result.topCtrCampaigns();
        assertEquals(List.of("CMP001", "CMP002", "CMP003"),
                topCtr.stream().map(CampaignMetrics::campaignId).toList());

        CampaignMetrics cmp001 = topCtr.get(0);
        assertEquals(26_000L, cmp001.totalImpressions());
        assertEquals(640L, cmp001.totalClicks());
        assertEquals(new BigDecimal("93.70"), cmp001.totalSpend());
        assertEquals(27L, cmp001.totalConversions());
        assertEquals(640.0 / 26_000.0, cmp001.ctr(), 1e-12);
        assertEquals(93.70 / 27.0, cmp001.cpa(), 1e-12);

        CampaignMetrics cmp002 = topCtr.get(1);
        assertEquals(16_500L, cmp002.totalImpressions());
        assertEquals(270L, cmp002.totalClicks());
        assertEquals(new BigDecimal("59.00"), cmp002.totalSpend());
        assertEquals(9L, cmp002.totalConversions());

        CampaignMetrics cmp003 = topCtr.get(2);
        assertEquals(5_000L, cmp003.totalImpressions());
        assertEquals(60L, cmp003.totalClicks());
        assertEquals(new BigDecimal("15.00"), cmp003.totalSpend());
        assertEquals(3L, cmp003.totalConversions());

        List<CampaignMetrics> lowestCpa = result.topLowestCpaCampaigns();
        assertEquals(List.of("CMP001", "CMP003", "CMP002"),
                lowestCpa.stream().map(CampaignMetrics::campaignId).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "2025-01-01",
            "2025-12-31",
            "2024-02-29", // divisible by 4 leap year
            "2000-02-29", // divisible by 400 leap year
            "2025-04-30",
            "2025-06-30",
            "2025-09-30",
            "2025-11-30",
            "0001-01-01",
            "9999-12-31"
    })
    void acceptsValidCalendarIsoDates(String validDate) {
        assertTrue(AdPerformanceAggregator.isValidIsoDate(validDate));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "abc",
            "2025/01/01",
            "2025-1-01",
            "2025-01-1",
            "25-01-01",
            "2025-01-010",
            "0000-01-01", // year 0 invalid
            "2025-00-10", // month 0
            "2025-13-45", // month > 12, day > 31
            "2025-13-01", // month > 12
            "2025-01-00", // day 0
            "2025-01-32", // Jan has 31 days
            "2025-02-29", // 2025 is not a leap year
            "1900-02-29", // century not divisible by 400 is not a leap year
            "2024-02-30", // Feb never has 30 days
            "2025-04-31", // Apr has 30 days
            "2025-06-31", // Jun has 30 days
            "2025-09-31", // Sep has 30 days
            "2025-11-31", // Nov has 30 days
            "202a-01-01", // non-digit year
            "2025-0a-01", // non-digit month
            "2025-01-0a", // non-digit day
            "٢٠٢٥-٠١-٠١" // non-ASCII Arabic-Indic digits
    })
    void rejectsInvalidCalendarIsoDates(String invalidDate) {
        assertFalse(AdPerformanceAggregator.isValidIsoDate(invalidDate));
    }

    @Test
    void handlesZeroConversionsAndZeroImpressionsAndTopTenTruncation() throws IOException {
        StringBuilder sb = new StringBuilder("campaign_id,date,impressions,clicks,spend,conversions\n");
        // Zero conversions campaign with high CTR (10%)
        sb.append("CMP_ZERO_CONV,2025-01-01,1000,100,50.00,0\n");
        // Zero impressions campaign (CTR = 0.0, CPA = 5.00)
        sb.append("CMP_ZERO_IMP,2025-01-01,0,0,10.00,2\n");
        // Both zero impressions and zero conversions
        sb.append("CMP_ALL_ZERO,2025-01-01,0,0,0.00,0\n");
        // 11 standard campaigns with conversions (CPA from 2.00 to 22.00)
        for (int i = 1; i <= 11; i++) {
            String id = String.format("CMP%03d", i);
            long clicks = i * 10L;
            String spend = (i * 10) + ".00";
            sb.append(id).append(",2025-01-01,10000,").append(clicks).append(",").append(spend).append(",5\n");
        }

        Path csv = Files.writeString(tempDir.resolve("edge_cases.csv"), sb.toString());
        AggregationResult result = aggregator.aggregate(csv, 10, null);

        assertEquals(14, result.uniqueCampaigns());
        assertEquals(10, result.topCtrCampaigns().size());
        assertEquals(10, result.topLowestCpaCampaigns().size());

        // CMP_ZERO_CONV has highest CTR (0.10) so it leads topCtr with null CPA
        CampaignMetrics highestCtr = result.topCtrCampaigns().getFirst();
        assertEquals("CMP_ZERO_CONV", highestCtr.campaignId());
        assertEquals(0.10, highestCtr.ctr(), 1e-12);
        assertNull(highestCtr.cpa());

        // Zero-conversion campaigns must be excluded from lowest CPA
        assertTrue(result.topLowestCpaCampaigns().stream()
                .noneMatch(m -> "CMP_ZERO_CONV".equals(m.campaignId()) || "CMP_ALL_ZERO".equals(m.campaignId())));

        // CMP_ZERO_IMP has CTR=0.0 and CPA=5.00 (ranks in lowest CPA)
        CampaignMetrics zeroImpInCpa = result.topLowestCpaCampaigns().stream()
                .filter(m -> "CMP_ZERO_IMP".equals(m.campaignId()))
                .findFirst()
                .orElseThrow();
        assertEquals(0.0, zeroImpInCpa.ctr());
        assertEquals(5.0, zeroImpInCpa.cpa(), 1e-12);
    }

    @Test
    void skipsMalformedRowsIncludingBadDatesAndNegativeValuesAndCapsWarnings() throws IOException {
        Path csv = Files.writeString(tempDir.resolve("malformed.csv"), """
                campaign_id,date,impressions,clicks,spend,conversions
                CMP001,2025-01-01,1000,50,25.00,5
                too,few,columns
                too,many,columns,1,2,3,4
                ,2025-01-01,1000,50,25.00,5
                CMP001,,1000,50,25.00,5
                CMP001,abc,1000,50,25.00,5
                CMP001,2025-13-45,1000,50,25.00,5
                CMP001,2025-02-29,1000,50,25.00,5
                CMP001,2025-04-31,1000,50,25.00,5
                CMP001,2025-01-02,not_a_number,50,25.00,5
                CMP001,2025-01-02,1000,bad_clicks,25.00,5
                CMP001,2025-01-02,1000,50,bad_spend,5
                CMP001,2025-01-02,1000,50,25.00,bad_conv
                CMP001,2025-01-03,-1,50,25.00,5
                CMP001,2025-01-03,1000,-1,25.00,5
                CMP001,2025-01-03,1000,50,-0.01,5
                CMP001,2025-01-03,1000,50,25.00,-5
                CMP001,2024-02-29,2000,100,35.00,10
                """);

        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        AggregationResult result = aggregator.aggregate(
                csv, new PrintStream(errBuf, true, StandardCharsets.UTF_8));

        assertEquals(2L, result.processedRows());
        assertEquals(16L, result.skippedMalformedRows());
        assertEquals(1, result.uniqueCampaigns());

        CampaignMetrics cmp001 = result.topCtrCampaigns().getFirst();
        assertEquals(3_000L, cmp001.totalImpressions());
        assertEquals(150L, cmp001.totalClicks());
        assertEquals(new BigDecimal("60.00"), cmp001.totalSpend());
        assertEquals(15L, cmp001.totalConversions());

        String warnings = errBuf.toString(StandardCharsets.UTF_8);
        assertTrue(warnings.contains("Skipping malformed row"));
        assertTrue(warnings.contains("Additional malformed rows omitted from output..."));
    }

    @Test
    void handlesUtf8BomCrlfBlankLinesEmptyAndHeaderOnlyFiles() throws IOException {
        Path bomAndCrlfCsv = Files.writeString(tempDir.resolve("bom_crlf.csv"),
                "\uFEFFcampaign_id,date,impressions,clicks,spend,conversions\r\n"
                        + "\r\n"
                        + "CMP010,2025-05-10,4000,200,80.25,10\r\n"
                        + "   \r\n");

        AggregationResult bomResult = aggregator.aggregate(bomAndCrlfCsv, null);
        assertEquals(1, bomResult.uniqueCampaigns());
        assertEquals(1L, bomResult.processedRows());
        assertEquals("CMP010", bomResult.topCtrCampaigns().getFirst().campaignId());

        Path emptyCsv = Files.writeString(tempDir.resolve("empty.csv"), "   \n\n");
        AggregationResult emptyResult = aggregator.aggregate(emptyCsv, null);
        assertEquals(0, emptyResult.uniqueCampaigns());
        assertTrue(emptyResult.topCtrCampaigns().isEmpty());
        assertTrue(emptyResult.topLowestCpaCampaigns().isEmpty());

        Path headerOnlyCsv = Files.writeString(tempDir.resolve("header_only.csv"),
                "campaign_id,date,impressions,clicks,spend,conversions\n");
        AggregationResult headerOnlyResult = aggregator.aggregate(headerOnlyCsv, null);
        assertEquals(0, headerOnlyResult.uniqueCampaigns());
        assertEquals(0L, headerOnlyResult.processedRows());
    }

    @Test
    void accumulatesTotalsExceedingIntegerMaxValueWithoutOverflow() throws IOException {
        // Two rows whose impressions, clicks, and conversions sum above Integer.MAX_VALUE (2,147,483,647)
        Path largeCsv = Files.writeString(tempDir.resolve("large_totals.csv"), """
                campaign_id,date,impressions,clicks,spend,conversions
                CMP_BIG,2025-01-01,2000000000,1500000000,1234567890.12,1200000000
                CMP_BIG,2025-01-02,2000000000,1500000000,1234567890.38,1200000000
                """);

        AggregationResult result = aggregator.aggregate(largeCsv, null);

        CampaignMetrics big = result.topCtrCampaigns().getFirst();
        assertEquals(4_000_000_000L, big.totalImpressions());
        assertEquals(3_000_000_000L, big.totalClicks());
        assertEquals(new BigDecimal("2469135780.50"), big.totalSpend());
        assertEquals(2_400_000_000L, big.totalConversions());
        assertEquals(0.75, big.ctr(), 1e-12);
    }

    @Test
    void breaksTiesDeterministicallyByCampaignIdAscendingAndUsesUnroundedMetrics() throws IOException {
        Path tiesCsv = Files.writeString(tempDir.resolve("ties.csv"), """
                campaign_id,date,impressions,clicks,spend,conversions
                CMP_C,2025-01-01,10000,500,100.00,10
                CMP_A,2025-01-01,20000,1000,200.00,20
                CMP_B,2025-01-01,10000,500,100.00,10
                CMP_SLIGHTLY_HIGHER_CTR,2025-01-01,100000,5004,1000.00,10
                """);

        AggregationResult result = aggregator.aggregate(tiesCsv, null);

        // CMP_SLIGHTLY_HIGHER_CTR has 0.05004 (rounds to 0.0500 in CSV, but strictly > 0.05000)
        // CMP_A, CMP_B, CMP_C all have exact CTR = 0.05 and exact CPA = 10.00 -> ordered alphabetically
        assertEquals(
                List.of("CMP_SLIGHTLY_HIGHER_CTR", "CMP_A", "CMP_B", "CMP_C"),
                result.topCtrCampaigns().stream().map(CampaignMetrics::campaignId).toList()
        );

        assertEquals(
                List.of("CMP_A", "CMP_B", "CMP_C", "CMP_SLIGHTLY_HIGHER_CTR"),
                result.topLowestCpaCampaigns().stream().map(CampaignMetrics::campaignId).toList()
        );
    }

    @Test
    void rejectsUnexpectedHeaderAndInvalidTopLimit() throws IOException {
        Path badHeaderCsv = Files.writeString(tempDir.resolve("bad_header.csv"), "wrong,header,columns\n1,2,3\n");
        assertThrows(IllegalArgumentException.class, () -> aggregator.aggregate(badHeaderCsv, null));
        assertThrows(IllegalArgumentException.class, () -> aggregator.aggregate(badHeaderCsv, 0, null));
    }

    @Test
    void streamsCorrectlyAcrossTinyBufferBoundariesRehashesAndHandlesExoticSpendFormats() throws IOException {
        StringBuilder sb = new StringBuilder("campaign_id,date,impressions,clicks,spend,conversions\r\n");
        // 200 unique campaigns to exercise CampaignTable rehashing past initial capacity (128)
        for (int i = 1; i <= 200; i++) {
            sb.append(String.format("CMP_%04d,2025-03-15,1000,50,12.34,5\r\n", i));
        }
        // High-precision (>4 decimals), scientific notation, leading '+', and -0.00
        sb.append("CMP_SPECIAL,2025-03-16,+2000,+200,12.345678,10\r\n");
        sb.append("CMP_SPECIAL,2025-03-17,3000,150,1.5e2,15\r\n");
        sb.append("CMP_SPECIAL,2025-03-18,500,25,-0.00,5\n");
        // Final line without trailing newline + long overflow malformed row
        sb.append("CMP_SPECIAL,2025-03-19,99999999999999999999999,10,5.00,1\n");
        sb.append("CMP_SPECIAL,2025-03-20,500,25,0.654322,5");

        Path csv = Files.writeString(tempDir.resolve("tiny_buffer.csv"), sb.toString());

        // Initial buffer of 8 bytes and 29-byte slices across 6 threads forces buffer growth
        // and splits lines and CRLF across both read refills and parallel slice boundaries
        AggregationResult parallelResult = aggregator.aggregate(csv, 10, null, 6, 8, 29L);
        AggregationResult singleResult = aggregator.aggregate(csv, 10, null, 1, 8, 1_000_000L);

        assertEquals(singleResult, parallelResult);
        assertEquals(201, parallelResult.uniqueCampaigns());
        assertEquals(204L, parallelResult.processedRows());
        assertEquals(1L, parallelResult.skippedMalformedRows());

        CampaignMetrics special = parallelResult.topCtrCampaigns().getFirst();
        assertEquals("CMP_SPECIAL", special.campaignId());
        assertEquals(6_000L, special.totalImpressions());
        assertEquals(400L, special.totalClicks());
        assertEquals(new BigDecimal("163.000000"), special.totalSpend());
        assertEquals(35L, special.totalConversions());
    }

    @Test
    void preservesExactGlobalLineNumbersAndOrderForWarningsInMultithreadedMode() throws IOException {
        Path csv = Files.writeString(tempDir.resolve("parallel_warnings.csv"),
                "campaign_id,date,impressions,clicks,spend,conversions\r\n"
                        + "CMP001,2025-01-01,1000,50,10.00,5\r\n"
                        + "BAD_COL_COUNT,2025-01-01\r\n"
                        + "\r\n"
                        + "CMP001,2025-99-99,1000,50,10.00,5\r\n"
                        + "CMP002,2025-01-02,2000,100,20.00,10\r\n"
                        + "CMP002,2025-01-03,-50,100,20.00,10\r\n");

        ByteArrayOutputStream singleErr = new ByteArrayOutputStream();
        AggregationResult single = aggregator.aggregate(
                csv, 10, new PrintStream(singleErr, true, StandardCharsets.UTF_8), 1, 64, 1_000_000L);

        ByteArrayOutputStream parallelErr = new ByteArrayOutputStream();
        AggregationResult parallel = aggregator.aggregate(
                csv, 10, new PrintStream(parallelErr, true, StandardCharsets.UTF_8), 4, 16, 23L);

        assertEquals(single, parallel);
        assertEquals(
                singleErr.toString(StandardCharsets.UTF_8),
                parallelErr.toString(StandardCharsets.UTF_8)
        );
        assertTrue(parallelErr.toString(StandardCharsets.UTF_8).contains("line 3:"));
        assertTrue(parallelErr.toString(StandardCharsets.UTF_8).contains("line 5:"));
        assertTrue(parallelErr.toString(StandardCharsets.UTF_8).contains("line 7:"));
    }

    @Test
    void trimsWhitespaceAroundColumnsViaGeneralFallback() throws IOException {
        Path csv = Files.writeString(tempDir.resolve("whitespace.csv"), """
                campaign_id,date,impressions,clicks,spend,conversions
                  CMP_TRIM , 2025-06-15 , 5000 , 250 , .75 , 10
                CMP_TRIM,2025-06-16,5000,250,99.25,10
                """);

        AggregationResult result = aggregator.aggregate(csv, null);
        assertEquals(1, result.uniqueCampaigns());
        assertEquals(2L, result.processedRows());
        assertEquals(0L, result.skippedMalformedRows());

        CampaignMetrics metrics = result.topCtrCampaigns().getFirst();
        assertEquals("CMP_TRIM", metrics.campaignId());
        assertEquals(10_000L, metrics.totalImpressions());
        assertEquals(500L, metrics.totalClicks());
        assertEquals(new BigDecimal("100.00"), metrics.totalSpend());
        assertEquals(20L, metrics.totalConversions());
    }

    @Test
    void boundedPriorityQueueEvictsWorstItemsAndPreservesBoundaryTieBreaking() throws IOException {
        // topLimit = 3:
        // - 1 clear leader (CTR = 0.10, CPA = 1.00)
        // - 5 tied contenders at the cutoff (CTR = 0.05, CPA = 5.00): Z, M, B, A, D -> must keep A and B
        // - Several worse campaigns (CTR = 0.01, CPA = 20.00) that must be rejected/evicted
        Path csv = Files.writeString(tempDir.resolve("topk_heap_eviction.csv"), """
                campaign_id,date,impressions,clicks,spend,conversions
                CMP_WORSE_1,2025-01-01,10000,100,200.00,10
                CMP_TIE_Z,2025-01-01,10000,500,50.00,10
                CMP_TIE_M,2025-01-01,10000,500,50.00,10
                CMP_WORSE_2,2025-01-01,10000,200,150.00,10
                CMP_TIE_B,2025-01-01,10000,500,50.00,10
                CMP_LEADER,2025-01-01,10000,1000,10.00,10
                CMP_TIE_D,2025-01-01,10000,500,50.00,10
                CMP_TIE_A,2025-01-01,10000,500,50.00,10
                CMP_WORSE_3,2025-01-01,10000,50,300.00,10
                """);

        AggregationResult result = aggregator.aggregate(csv, 3, null);

        assertEquals(9, result.uniqueCampaigns());
        assertEquals(
                List.of("CMP_LEADER", "CMP_TIE_A", "CMP_TIE_B"),
                result.topCtrCampaigns().stream().map(CampaignMetrics::campaignId).toList()
        );
        assertEquals(
                List.of("CMP_LEADER", "CMP_TIE_A", "CMP_TIE_B"),
                result.topLowestCpaCampaigns().stream().map(CampaignMetrics::campaignId).toList()
        );
    }
}
