package io.github.jdubois.bootui.sample.codepaths;

import jakarta.enterprise.context.ApplicationScoped;

/**
 * Code Paths' seed ({@code docs/PLAN-v2.md} §5.14): the deliberately slow bean method behind {@code GET
 * /api/quotes/{sku}}, about 50 ms of handler time with no recorded call, which the route's tree and
 * {@code route-time-breakdown}'s handler split name. Mirrors the Spring sample's.
 */
@ApplicationScoped
public class SlowPricingService {

    /** How long a quote takes. */
    static final long QUOTE_MILLIS = 50;

    private static volatile long sink;

    /** Prices {@code sku} slowly, as a remote pricing engine would. */
    public int quote(String sku) {
        long sleepMillis = QUOTE_MILLIS;
        if (sku != null && (sku.startsWith("slow-") || sku.startsWith("discount-slow-"))) {
            sleepMillis = 400;
        } else if (sku != null && (sku.startsWith("fast-") || sku.startsWith("discount-fast-"))) {
            sleepMillis = 12;
        }
        try {
            Thread.sleep(sleepMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return 100 + Math.floorMod((sku == null ? "" : sku).hashCode(), 900);
    }

    /** Optional audit step exercised by {@code audit-*} SKUs: burns ~20 ms of CPU. */
    public int audit(String sku) {
        long deadline = System.nanoTime() + 20_000_000L;
        long acc = sku.hashCode();
        while (System.nanoTime() < deadline) {
            for (int i = 0; i < 1_024; i++) {
                acc = (acc * 1_664_525L + 1_013_904_223L) ^ i;
            }
        }
        sink = acc;
        return (int) (acc & 3);
    }

    /** Optional discount step exercised by {@code discount-*} SKUs: burns ~35 ms of CPU and allocates ~512 KB. */
    public int applyDiscount(String sku) {
        long deadline = System.nanoTime() + 35_000_000L;
        long acc = sku.hashCode();
        for (int chunk = 0; chunk < 16; chunk++) {
            byte[] scratch = new byte[32 * 1024];
            scratch[0] = (byte) chunk;
            scratch[scratch.length - 1] = (byte) acc;
            acc ^= scratch[0] + scratch[scratch.length - 1];
        }
        while (System.nanoTime() < deadline) {
            for (int i = 0; i < 1_024; i++) {
                acc = Long.rotateLeft(acc * 6_364_136_223_846_793_005L + 1, 13) ^ i;
            }
        }
        sink = acc;
        return 5 + Math.floorMod((int) acc, 15);
    }
}
