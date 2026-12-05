package vn.flinters.aggregator.io;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.flinters.aggregator.model.CampaignMetrics;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CsvReportWriterTest {

    @TempDir
    Path tempDir;

    private final CsvReportWriter writer = new CsvReportWriter();

    @Test
    void formatsReadmeExpectedOutputAndZeroEdgeCasesCorrectly() throws IOException {
        List<CampaignMetrics> rows = List.of(
                new CampaignMetrics("CMP042", 125_000L, 6_250L, new BigDecimal("12500.5"), 625L, 0.05, 20.0008),
                new CampaignMetrics("CMP015", 340_000L, 15_300L, new BigDecimal("30600.25"), 1_530L, 0.045, 20.00016),
                new CampaignMetrics("CMP_ZERO_CONV", 10_000L, 500L, new BigDecimal("100"), 0L, 0.05, null),
                new CampaignMetrics("CMP_ZERO_IMP", 0L, 0L, new BigDecimal("25.50"), 5L, 0.0, 5.10)
        );

        Path outputFile = tempDir.resolve("top10_ctr.csv");
        writer.writeCsv(outputFile, rows);

        List<String> lines = Files.readAllLines(outputFile);
        assertEquals(List.of(
                "campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA",
                "CMP042,125000,6250,12500.50,625,0.0500,20.00",
                "CMP015,340000,15300,30600.25,1530,0.0450,20.00",
                "CMP_ZERO_CONV,10000,500,100.00,0,0.0500,null",
                "CMP_ZERO_IMP,0,0,25.50,5,0.0000,5.10"
        ), lines);
    }

    @Test
    void formatsHalfUpRoundingAndValuesAboveIntegerMaxValue() throws IOException {
        // CTR: 5005 / 100000 = 0.05005 -> HALF_UP -> 0.0501
        // CPA: 10.05 / 2 = 5.025 -> HALF_UP -> 5.03 (avoids binary double 5.024999... pitfall)
        CampaignMetrics roundingCase = new CampaignMetrics(
                "CMP_ROUND", 100_000L, 5_005L, new BigDecimal("10.05"), 2L, 0.05005, 5.025
        );
        CampaignMetrics largeTotalsCase = new CampaignMetrics(
                "CMP_LARGE", 5_000_000_000L, 250_000_000L, new BigDecimal("9876543210.99"), 3_000_000_000L,
                0.05, 3.29218107033
        );

        Path outputFile = tempDir.resolve("rounding_and_large.csv");
        writer.writeCsv(outputFile, List.of(roundingCase, largeTotalsCase));

        List<String> lines = Files.readAllLines(outputFile);
        assertEquals(List.of(
                "campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA",
                "CMP_ROUND,100000,5005,10.05,2,0.0501,5.03",
                "CMP_LARGE,5000000000,250000000,9876543210.99,3000000000,0.0500,3.29"
        ), lines);
    }

    @Test
    void writesBothReportFilesIncludingEmptyReportWithHeaderOnly() throws IOException {
        Path nestedOut = tempDir.resolve("out/reports");
        List<CampaignMetrics> ctrList = List.of(
                new CampaignMetrics("CMP007", 450_000L, 13_500L, new BigDecimal("13500.00"), 1_350L, 0.03, 10.0)
        );

        writer.writeReports(nestedOut, ctrList, List.of());

        Path ctrFile = nestedOut.resolve(CsvReportWriter.TOP_CTR_FILENAME);
        Path cpaFile = nestedOut.resolve(CsvReportWriter.TOP_CPA_FILENAME);
        assertTrue(Files.isRegularFile(ctrFile));
        assertTrue(Files.isRegularFile(cpaFile));

        assertEquals(2, Files.readAllLines(ctrFile).size());
        assertEquals(
                List.of("campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA"),
                Files.readAllLines(cpaFile)
        );
    }
}
