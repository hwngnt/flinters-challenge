package vn.flinters.aggregator.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Mutable in-memory accumulator for a single campaign's totals while streaming rows.
 * <p>
 * Accumulates common USD spend values (up to 4 decimal places) as an exact scaled {@code long}
 * ({@code 10^-4} units) to avoid per-row {@link BigDecimal} allocations, falling back to
 * {@link BigDecimal} only on extreme magnitudes or >4 fractional digits.
 */
public final class CampaignAccumulator {

    private static final int FAST_SCALE = 4;
    private static final long SAFE_SCALED_SPEND_LIMIT = Long.MAX_VALUE / 2;

    private long totalImpressions;
    private long totalClicks;
    private long spendTenThousandths;
    private int maxSpendScale;
    private BigDecimal extraSpend;
    private long totalConversions;

    public void addScaled(long impressions, long clicks, long spendScaled4, int spendScale, long conversions) {
        this.totalImpressions += impressions;
        this.totalClicks += clicks;
        this.totalConversions += conversions;

        if (spendScale > this.maxSpendScale) {
            this.maxSpendScale = spendScale;
        }

        if (this.spendTenThousandths <= SAFE_SCALED_SPEND_LIMIT - spendScaled4) {
            this.spendTenThousandths += spendScaled4;
        } else {
            BigDecimal spill = BigDecimal.valueOf(spendScaled4, FAST_SCALE)
                    .setScale(spendScale, RoundingMode.UNNECESSARY);
            this.extraSpend = (this.extraSpend == null) ? spill : this.extraSpend.add(spill);
        }
    }

    public void add(long impressions, long clicks, BigDecimal spend, long conversions) {
        this.totalImpressions += impressions;
        this.totalClicks += clicks;
        this.totalConversions += conversions;
        this.extraSpend = (this.extraSpend == null) ? spend : this.extraSpend.add(spend);
    }

    public void mergeFrom(CampaignAccumulator other) {
        this.totalImpressions += other.totalImpressions;
        this.totalClicks += other.totalClicks;
        this.totalConversions += other.totalConversions;

        if (other.maxSpendScale > this.maxSpendScale) {
            this.maxSpendScale = other.maxSpendScale;
        }

        if (this.spendTenThousandths <= SAFE_SCALED_SPEND_LIMIT - other.spendTenThousandths) {
            this.spendTenThousandths += other.spendTenThousandths;
        } else {
            BigDecimal spill = BigDecimal.valueOf(other.spendTenThousandths, FAST_SCALE)
                    .setScale(other.maxSpendScale, RoundingMode.UNNECESSARY);
            this.extraSpend = (this.extraSpend == null) ? spill : this.extraSpend.add(spill);
        }

        if (other.extraSpend != null) {
            this.extraSpend = (this.extraSpend == null)
                    ? other.extraSpend
                    : this.extraSpend.add(other.extraSpend);
        }
    }

    public CampaignMetrics toMetrics(String campaignId) {
        BigDecimal totalSpend = BigDecimal.valueOf(spendTenThousandths, FAST_SCALE)
                .setScale(maxSpendScale, RoundingMode.UNNECESSARY);
        if (extraSpend != null) {
            totalSpend = totalSpend.add(extraSpend);
        }

        double ctr = totalImpressions == 0L
                ? 0.0
                : (double) totalClicks / totalImpressions;

        Double cpa = totalConversions == 0L
                ? null
                : totalSpend.doubleValue() / totalConversions;

        return new CampaignMetrics(
                campaignId,
                totalImpressions,
                totalClicks,
                totalSpend,
                totalConversions,
                ctr,
                cpa
        );
    }
}
