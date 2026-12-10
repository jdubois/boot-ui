package io.github.jdubois.bootui.engine.oracle;

import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.function.LongSupplier;

/** Cooperative wall-clock read budget; datasource checkout remains governed by the application pool. */
final class OracleReadBudget {

    private final LongSupplier ticker;
    private final long started;
    private final long nanos;

    OracleReadBudget(Duration duration, LongSupplier ticker) {
        this.ticker = ticker;
        this.started = ticker.getAsLong();
        this.nanos = duration.toNanos();
    }

    int statementSeconds() throws SQLTimeoutException {
        long remaining = nanos - (ticker.getAsLong() - started);
        if (remaining <= 0) {
            throw new SQLTimeoutException("Oracle read budget exhausted.", "HYT00");
        }
        long ceilSeconds = (remaining + 999_999_999L) / 1_000_000_000L;
        return (int) Math.max(1L, Math.min(5L, ceilSeconds));
    }

    boolean exhausted() {
        return ticker.getAsLong() - started >= nanos;
    }
}
