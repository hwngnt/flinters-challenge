package vn.flinters.aggregator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.flinters.aggregator.io.CsvReportWriter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdAggregatorCliTest {

    @TempDir
    Path tempDir;

    @Test
    void runsEndToEndAndWritesBothReportFiles() throws IOException {
        Path inputCsv = Files.writeString(tempDir.resolve("sample.csv"), """
                campaign_id,date,impressions,clicks,spend,conversions
                CMP042,2025-01-01,125000,6250,12500.50,625
                CMP007,2025-01-01,450000,13500,13500.00,1350
                CMP_NO_CONV,2025-01-01,1000,80,40.00,0
                """);
        Path outputDir = tempDir.resolve("nested/results");

        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();

        int exitCode = AdAggregatorCli.run(
                new String[]{"--input", inputCsv.toString(), "--output", outputDir.toString()},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8)
        );

        assertEquals(0, exitCode);
        assertEquals("", errBuf.toString(StandardCharsets.UTF_8));
        assertTrue(outBuf.toString(StandardCharsets.UTF_8).contains("Processed 3 rows"));

        List<String> ctrLines = Files.readAllLines(outputDir.resolve(CsvReportWriter.TOP_CTR_FILENAME));
        assertEquals(List.of(
                "campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA",
                "CMP_NO_CONV,1000,80,40.00,0,0.0800,null",
                "CMP042,125000,6250,12500.50,625,0.0500,20.00",
                "CMP007,450000,13500,13500.00,1350,0.0300,10.00"
        ), ctrLines);

        List<String> cpaLines = Files.readAllLines(outputDir.resolve(CsvReportWriter.TOP_CPA_FILENAME));
        assertEquals(List.of(
                "campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA",
                "CMP007,450000,13500,13500.00,1350,0.0300,10.00",
                "CMP042,125000,6250,12500.50,625,0.0500,20.00"
        ), cpaLines);
    }

    @Test
    void returnsNonZeroWhenInputFileDoesNotExist() {
        Path missingInput = tempDir.resolve("missing.csv");
        Path outputDir = tempDir.resolve("results");

        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();

        int exitCode = AdAggregatorCli.run(
                new String[]{"--input", missingInput.toString(), "--output", outputDir.toString()},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8)
        );

        assertEquals(1, exitCode);
        assertTrue(errBuf.toString(StandardCharsets.UTF_8).contains("Input file does not exist"));
    }

    @Test
    void returnsNonZeroWhenOutputIsExistingFile() throws IOException {
        Path inputCsv = Files.writeString(tempDir.resolve("sample.csv"),
                "campaign_id,date,impressions,clicks,spend,conversions\n");
        Path existingFile = Files.writeString(tempDir.resolve("not_a_dir"), "text");

        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();

        int exitCode = AdAggregatorCli.run(
                new String[]{"--input", inputCsv.toString(), "--output", existingFile.toString()},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8)
        );

        assertEquals(1, exitCode);
        assertTrue(errBuf.toString(StandardCharsets.UTF_8).contains("not a directory"));
    }
}
