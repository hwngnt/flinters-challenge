package vn.flinters.aggregator.model;

import java.math.BigDecimal;

/**
 * Aggregated metrics for a single campaign.
 *
 * @param campaignId        Campaign identifier
 * @param totalImpressions  Sum of impressions
 * @param totalClicks       Sum of clicks
 * @param totalSpend        Exact sum of spend (USD)
 * @param totalConversions  Sum of conversions
 * @param ctr               Click-through rate (totalClicks / totalImpressions), or 0.0 if impressions == 0
 * @param cpa               Cost per acquisition (totalSpend / totalConversions), or null if conversions == 0
 */
public record CampaignMetrics(
        String campaignId,
        long totalImpressions,
        long totalClicks,
        BigDecimal totalSpend,
        long totalConversions,
        double ctr,
        Double cpa
) {
}
