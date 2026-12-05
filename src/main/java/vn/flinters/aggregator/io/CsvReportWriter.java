package vn.flinters.aggregator.io;

import vn.flinters.aggregator.model.CampaignMetrics;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Writes aggregated campaign metrics into the required CSV output format.
 */
public final class CsvReportWriter {

    public static final String TOP_CTR_FILENAME = "top10_ctr.csv";
    public static final String TOP_CPA_FILENAME = "top10_cpa.csv";
    public static final String CSV_HEADER =
            "campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA";

    public void writeReports(
            Path outputDir,
            List<CampaignMetrics> topCtrCampaigns,
            List<CampaignMetrics> topLowestCpaCampaigns
    ) throws IOException {
        Files.createDirectories(outputDir);
        writeCsv(outputDir.resolve(TOP_CTR_FILENAME), topCtrCampaigns);
        writeCsv(outputDir.resolve(TOP_CPA_FILENAME), topLowestCpaCampaigns);
    }

    public void writeCsv(Path outputFile, List<CampaignMetrics> rows) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(outputFile, StandardCharsets.UTF_8)) {
            writer.write(CSV_HEADER);
            writer.newLine();

            for (CampaignMetrics row : rows) {
                writer.write(formatRow(row));
                writer.newLine();
            }
        }
    }

    static String formatRow(CampaignMetrics row) {
        String spendFormatted = row.totalSpend()
                .setScale(2, RoundingMode.HALF_UP)
                .toPlainString();

        String ctrFormatted = row.totalImpressions() == 0L
                ? "0.0000"
                : BigDecimal.valueOf(row.totalClicks())
                        .divide(BigDecimal.valueOf(row.totalImpressions()), 4, RoundingMode.HALF_UP)
                        .toPlainString();

        String cpaFormatted = row.totalConversions() == 0L
                ? "null"
                : row.totalSpend()
                        .divide(BigDecimal.valueOf(row.totalConversions()), 2, RoundingMode.HALF_UP)
                        .toPlainString();

        return String.join(",",
                row.campaignId(),
                Long.toString(row.totalImpressions()),
                Long.toString(row.totalClicks()),
                spendFormatted,
                Long.toString(row.totalConversions()),
                ctrFormatted,
                cpaFormatted
        );
    }
}
