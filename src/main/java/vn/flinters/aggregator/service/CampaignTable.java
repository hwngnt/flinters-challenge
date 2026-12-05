package vn.flinters.aggregator.service;

import vn.flinters.aggregator.model.CampaignAccumulator;
import vn.flinters.aggregator.model.CampaignMetrics;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Open-addressing hash table mapping UTF-8 {@code campaign_id} byte slices directly
 * to {@link CampaignAccumulator} instances without allocating a {@link String} per row.
 */
final class CampaignTable {

    private static final int INITIAL_CAPACITY = 128;

    private byte[][] keyBytes;
    private String[] keyStrings;
    private CampaignAccumulator[] values;
    private int size;
    private int resizeThreshold;

    CampaignTable() {
        this.keyBytes = new byte[INITIAL_CAPACITY][];
        this.keyStrings = new String[INITIAL_CAPACITY];
        this.values = new CampaignAccumulator[INITIAL_CAPACITY];
        this.resizeThreshold = INITIAL_CAPACITY >> 1;
    }

    CampaignAccumulator getOrCreate(byte[] buf, int start, int end) {
        return getOrCreateWithHash(buf, start, end, hashBytes(buf, start, end));
    }

    CampaignAccumulator getOrCreateWithHash(byte[] buf, int start, int end, int precomputedHash) {
        int len = end - start;
        int mask = keyBytes.length - 1;
        int slot = precomputedHash & mask;

        while (true) {
            byte[] existing = keyBytes[slot];
            if (existing == null) {
                byte[] copiedKey = Arrays.copyOfRange(buf, start, end);
                String campaignId = new String(copiedKey, StandardCharsets.UTF_8);
                CampaignAccumulator accumulator = new CampaignAccumulator();

                keyBytes[slot] = copiedKey;
                keyStrings[slot] = campaignId;
                values[slot] = accumulator;

                if (++size >= resizeThreshold) {
                    rehash();
                }
                return accumulator;
            }

            if (existing.length == len && equalsBytes(existing, buf, start, len)) {
                return values[slot];
            }

            slot = (slot + 1) & mask;
        }
    }

    private static boolean equalsBytes(byte[] existing, byte[] buf, int start, int len) {
        for (int i = 0; i < len; i++) {
            if (existing[i] != buf[start + i]) {
                return false;
            }
        }
        return true;
    }

    int size() {
        return size;
    }

    void mergeFrom(CampaignTable other) {
        for (int i = 0; i < other.keyBytes.length; i++) {
            byte[] key = other.keyBytes[i];
            if (key != null) {
                getOrCreate(key, 0, key.length).mergeFrom(other.values[i]);
            }
        }
    }

    List<CampaignMetrics> toMetricsList() {
        List<CampaignMetrics> list = new ArrayList<>(size);
        for (int i = 0; i < keyBytes.length; i++) {
            if (keyBytes[i] != null) {
                list.add(values[i].toMetrics(keyStrings[i]));
            }
        }
        return list;
    }

    private void rehash() {
        int newCapacity = keyBytes.length << 1;
        int mask = newCapacity - 1;

        byte[][] newKeyBytes = new byte[newCapacity][];
        String[] newKeyStrings = new String[newCapacity];
        CampaignAccumulator[] newValues = new CampaignAccumulator[newCapacity];

        for (int i = 0; i < keyBytes.length; i++) {
            byte[] existing = keyBytes[i];
            if (existing != null) {
                int slot = hashBytes(existing, 0, existing.length) & mask;
                while (newKeyBytes[slot] != null) {
                    slot = (slot + 1) & mask;
                }
                newKeyBytes[slot] = existing;
                newKeyStrings[slot] = keyStrings[i];
                newValues[slot] = values[i];
            }
        }

        this.keyBytes = newKeyBytes;
        this.keyStrings = newKeyStrings;
        this.values = newValues;
        this.resizeThreshold = newCapacity >> 1;
    }

    private static int hashBytes(byte[] buf, int start, int end) {
        int h = 0x811c9dc5;
        for (int i = start; i < end; i++) {
            h ^= (buf[i] & 0xff);
            h *= 0x01000193;
        }
        return h ^ (h >>> 16);
    }
}
