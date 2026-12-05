package vn.flinters.aggregator.model;

import java.util.List;

/**
 * Summary of an aggregation run, including ranked top-N lists and row counts.
 */
public record AggregationResult(
        List<CampaignMetrics> topCtrCampaigns,
        List<CampaignMetrics> topLowestCpaCampaigns,
        int uniqueCampaigns,
        long processedRows,
        long skippedMalformedRows
) {
}
