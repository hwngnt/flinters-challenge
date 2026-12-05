package vn.flinters.aggregator;

import vn.flinters.aggregator.cli.CliOptions;
import vn.flinters.aggregator.io.CsvReportWriter;
import vn.flinters.aggregator.model.AggregationResult;
import vn.flinters.aggregator.service.AdPerformanceAggregator;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * CLI entrypoint for the FV-SEC001 Ad Performance Aggregator.
 */
public final class AdAggregatorCli {

    private AdAggregatorCli() {
    }

    public static void main(String[] args) {
        int exitCode = run(args, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        final CliOptions options;
        try {
            options = CliOptions.parse(args);
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            err.println();
            err.println(CliOptions.USAGE);
            return 1;
        }

        if (options.helpRequested()) {
            out.println(CliOptions.USAGE);
            return 0;
        }

        Path inputFile = options.inputFile();
        Path outputDir = options.outputDir();

        if (!Files.exists(inputFile)) {
            err.println("Error: Input file does not exist: " + inputFile);
            return 1;
        }
        if (!Files.isRegularFile(inputFile) || !Files.isReadable(inputFile)) {
            err.println("Error: Input path is not a readable file: " + inputFile);
            return 1;
        }
        if (Files.exists(outputDir) && !Files.isDirectory(outputDir)) {
            err.println("Error: Output path exists and is not a directory: " + outputDir);
            return 1;
        }

        long startNanos = System.nanoTime();
        try {
            Files.createDirectories(outputDir);

            AdPerformanceAggregator aggregator = new AdPerformanceAggregator();
            AggregationResult result = aggregator.aggregate(inputFile, err);

            CsvReportWriter writer = new CsvReportWriter();
            writer.writeReports(outputDir, result.topCtrCampaigns(), result.topLowestCpaCampaigns());

            double elapsedSeconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
            out.printf(Locale.US,
                    "Processed %,d rows (%d unique campaigns, %,d skipped) in %.2f s%n",
                    result.processedRows(),
                    result.uniqueCampaigns(),
                    result.skippedMalformedRows(),
                    elapsedSeconds);
            out.printf("Wrote %s%n", outputDir.resolve(CsvReportWriter.TOP_CTR_FILENAME).toAbsolutePath().normalize());
            out.printf("Wrote %s%n", outputDir.resolve(CsvReportWriter.TOP_CPA_FILENAME).toAbsolutePath().normalize());
            return 0;
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        } catch (IOException e) {
            err.println("Error: I/O failure while processing CSV: " + e.getMessage());
            return 1;
        }
    }
}
