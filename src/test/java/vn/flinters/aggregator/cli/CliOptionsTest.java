package vn.flinters.aggregator.cli;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliOptionsTest {

    @Test
    void parsesSpaceSeparatedOptions() {
        CliOptions options = CliOptions.parse(new String[]{"--input", "ad_data.csv", "--output", "results/"});

        assertFalse(options.helpRequested());
        assertEquals(Path.of("ad_data.csv"), options.inputFile());
        assertEquals(Path.of("results/"), options.outputDir());
    }

    @Test
    void parsesEqualsSeparatedOptionsInAnyOrder() {
        CliOptions options = CliOptions.parse(new String[]{"--output=out", "--input=data/input.csv"});

        assertFalse(options.helpRequested());
        assertEquals(Path.of("data/input.csv"), options.inputFile());
        assertEquals(Path.of("out"), options.outputDir());
    }

    @Test
    void parsesHelpFlag() {
        assertTrue(CliOptions.parse(new String[]{"--help"}).helpRequested());
        assertTrue(CliOptions.parse(new String[]{"-h"}).helpRequested());
    }

    @Test
    void rejectsMissingRequiredFlags() {
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[]{}));
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[]{"--input", "ad_data.csv"}));
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[]{"--output", "results"}));
    }

    @Test
    void rejectsMissingValuesAndUnknownArguments() {
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[]{"--input"}));
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[]{"--input", "--output", "results"}));
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[]{"--input=", "--output=results"}));
        assertThrows(IllegalArgumentException.class, () -> CliOptions.parse(new String[]{"--unknown", "value"}));
        assertThrows(IllegalArgumentException.class, () ->
                CliOptions.parse(new String[]{"--input", "a.csv", "--input", "b.csv", "--output", "out"}));
    }
}
