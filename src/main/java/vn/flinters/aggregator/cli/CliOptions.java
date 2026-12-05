package vn.flinters.aggregator.cli;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Parsed command-line arguments for the Ad Performance Aggregator CLI.
 */
public record CliOptions(Path inputFile, Path outputDir, boolean helpRequested) {

    public static final String USAGE = """
            Usage: java -jar ad-performance-aggregator-1.0.0.jar --input <csv-file> --output <output-dir>

            Options:
              --input <path>    Path to input CSV file (e.g., ad_data.csv)
              --output <path>   Directory where top10_ctr.csv and top10_cpa.csv will be written
              -h, --help        Show this help message""";

    public static CliOptions parse(String[] args) {
        Objects.requireNonNull(args, "args must not be null");

        String inputRaw = null;
        String outputRaw = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("-h".equals(arg) || "--help".equals(arg)) {
                return new CliOptions(null, null, true);
            } else if ("--input".equals(arg)) {
                if (inputRaw != null) {
                    throw new IllegalArgumentException("Duplicate option: --input");
                }
                inputRaw = nextValue(args, ++i, "--input");
            } else if (arg.startsWith("--input=")) {
                if (inputRaw != null) {
                    throw new IllegalArgumentException("Duplicate option: --input");
                }
                inputRaw = extractInlineValue(arg, "--input=");
            } else if ("--output".equals(arg)) {
                if (outputRaw != null) {
                    throw new IllegalArgumentException("Duplicate option: --output");
                }
                outputRaw = nextValue(args, ++i, "--output");
            } else if (arg.startsWith("--output=")) {
                if (outputRaw != null) {
                    throw new IllegalArgumentException("Duplicate option: --output");
                }
                outputRaw = extractInlineValue(arg, "--output=");
            } else {
                throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }

        if (inputRaw == null) {
            throw new IllegalArgumentException("Missing required option: --input <path>");
        }
        if (outputRaw == null) {
            throw new IllegalArgumentException("Missing required option: --output <path>");
        }

        return new CliOptions(toPath(inputRaw, "--input"), toPath(outputRaw, "--output"), false);
    }

    private static String nextValue(String[] args, int index, String flag) {
        if (index >= args.length || args[index].isBlank() || args[index].startsWith("--")) {
            throw new IllegalArgumentException("Missing value for option: " + flag);
        }
        return args[index];
    }

    private static String extractInlineValue(String arg, String prefix) {
        String value = arg.substring(prefix.length());
        if (value.isBlank()) {
            throw new IllegalArgumentException("Missing value for option: " + prefix.substring(0, prefix.length() - 1));
        }
        return value;
    }

    private static Path toPath(String rawPath, String flag) {
        try {
            return Path.of(rawPath);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Invalid path for " + flag + ": " + rawPath, e);
        }
    }
}
