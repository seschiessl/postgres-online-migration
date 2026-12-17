package de.seschiessl.administration.load;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/** Latencies in buckets of 0.1 ms up to 10 s (everything above is counted in the last bucket); the maximum is exact. */
final class Histogram {

    private static final int BUCKETS = 100_000;
    private static final long BUCKET_NANOS = 100_000;

    private final AtomicLongArray counts = new AtomicLongArray(BUCKETS);
    private final AtomicLong total = new AtomicLong();
    private final AtomicLong max = new AtomicLong();

    void record(long nanos) {
        counts.incrementAndGet((int) Math.min(BUCKETS - 1, Math.max(0, nanos / BUCKET_NANOS)));
        total.incrementAndGet();
        max.accumulateAndGet(nanos, Math::max);
    }

    long count() {
        return total.get();
    }

    /** The upper edge of the bucket that holds the quantile, in milliseconds. */
    double percentileMs(double quantile) {
        long all = total.get();
        if (all == 0) {
            return 0;
        }
        long rank = (long) Math.ceil(quantile * all);
        long seen = 0;
        for (int i = 0; i < BUCKETS; i++) {
            seen += counts.get(i);
            if (seen >= rank) {
                return (i + 1) * BUCKET_NANOS / 1_000_000.0;
            }
        }
        return max.get() / 1_000_000.0;
    }

    double maxMs() {
        return max.get() / 1_000_000.0;
    }
}
