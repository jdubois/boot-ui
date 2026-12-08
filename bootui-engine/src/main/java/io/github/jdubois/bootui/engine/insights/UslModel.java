package io.github.jdubois.bootui.engine.insights;

/**
 * Neil Gunther's Universal Scalability Law (USL) parameterized for JDBC connection-pool concurrency
 * (Mihalcea &amp; Meza, ICASC 2026; Schwartz 2015, Eq. 6):
 *
 * <pre>
 *     X(N) = lambda * N / (1 + sigma * (N - 1) + kappa * N * (N - 1))
 *     W(N) = N / X(N) = (1 + sigma * (N - 1) + kappa * N * (N - 1)) / lambda
 * </pre>
 *
 * where {@code lambda = 1 / W_0} is the uncontended single-connection throughput (checkouts per second),
 * {@code sigma in [0, 1]} is the contention (serialization) fraction, and {@code kappa >= 0} is the coherency
 * (pairwise coordination) coefficient.
 */
public record UslModel(double lambda, double sigma, double kappa) {

    public UslModel {
        if (!(lambda > 0.0 && Double.isFinite(lambda))) {
            throw new IllegalArgumentException("lambda must be finite and positive: " + lambda);
        }
        if (!(sigma >= 0.0 && sigma <= 1.0 && Double.isFinite(sigma))) {
            throw new IllegalArgumentException("sigma must be finite and in [0, 1]: " + sigma);
        }
        if (!(kappa >= 0.0 && Double.isFinite(kappa))) {
            throw new IllegalArgumentException("kappa must be finite and non-negative: " + kappa);
        }
    }

    /** Uncontended single-connection lease duration {@code W_0 = 1 / lambda}, in seconds. */
    public double baseLeaseSeconds() {
        return 1.0 / lambda;
    }

    /** Predicted throughput {@code X(n)} (leases per second) at concurrency {@code n >= 1}. */
    public double throughputAt(double n) {
        if (!(n > 0.0)) {
            throw new IllegalArgumentException("concurrency must be positive: " + n);
        }
        double denom = 1.0 + sigma * (n - 1.0) + kappa * n * (n - 1.0);
        return lambda * n / denom;
    }

    /** Predicted mean lease duration {@code W(n)} (seconds) at concurrency {@code n >= 1}. */
    public double leaseSecondsAt(double n) {
        if (!(n > 0.0)) {
            throw new IllegalArgumentException("concurrency must be positive: " + n);
        }
        return (1.0 + sigma * (n - 1.0) + kappa * n * (n - 1.0)) / lambda;
    }

    /**
     * Continuous USL maximizer over {@code [1, +infinity)}. Returns {@link Double#POSITIVE_INFINITY} when
     * {@code kappa == 0} and {@code sigma < 1} (pure Amdahl or linear growth), and {@code 1.0} when {@code sigma == 1}
     * or {@code sqrt((1 - sigma) / kappa) <= 1}.
     */
    public double optimalPoolSizeReal() {
        if (sigma >= 1.0) {
            return 1.0;
        }
        if (kappa == 0.0) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.max(1.0, Math.sqrt((1.0 - sigma) / kappa));
    }

    /**
     * Discrete integer pool size {@code N* >= 1} that maximizes {@link #throughputAt(double)} over positive integers,
     * comparing both {@code floor(r)} and {@code ceil(r)} because {@code X(N)} is asymmetric around {@code r}. Returns
     * {@link Integer#MAX_VALUE} when {@code kappa == 0} and {@code sigma < 1}.
     */
    public int optimalPoolSize() {
        double real = optimalPoolSizeReal();
        if (Double.isInfinite(real) || real >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        int lo = Math.max(1, (int) Math.floor(real));
        int hi = Math.max(1, (int) Math.ceil(real));
        if (lo == hi) {
            return lo;
        }
        return throughputAt(hi) > throughputAt(lo) ? hi : lo;
    }

    /** Throughput elasticity {@code d ln X / d ln N} at concurrency {@code n}. */
    public double elasticityAt(double n) {
        double denom = 1.0 + sigma * (n - 1.0) + kappa * n * (n - 1.0);
        return 1.0 - n * (sigma + kappa * (2.0 * n - 1.0)) / denom;
    }

    /**
     * Point of diminishing returns: smallest integer pool size in {@code [1, min(N*, maxPoolSize)]} whose throughput
     * elasticity {@code d ln X / d ln N} falls to at most {@code eta} (with {@code eta = 0.10}, 10% more connections
     * yield at most 1% more throughput).
     */
    public int poolSizeAtElasticity(double eta, int maxPoolSize) {
        if (!(eta > 0.0 && eta < 1.0)) {
            throw new IllegalArgumentException("eta must be in (0, 1): " + eta);
        }
        int cap = Math.max(1, Math.min(maxPoolSize, optimalPoolSize()));
        if (sigma >= 1.0) {
            return 1;
        }
        double a = kappa * (1.0 + eta);
        double b = eta * (sigma - kappa);
        double c = -(1.0 - eta) * (1.0 - sigma);
        double real;
        if (a == 0.0) {
            real = b == 0.0 ? Double.POSITIVE_INFINITY : Math.max(1.0, -c / b);
        } else {
            double disc = Math.max(0.0, b * b - 4.0 * a * c);
            real = Math.max(1.0, (-b + Math.sqrt(disc)) / (2.0 * a));
        }
        return clampCeil(real, cap);
    }

    /**
     * Plateau start {@code N_eps}: smallest integer pool size in {@code [1, min(N*, maxPoolSize)]} reaching at least
     * {@code fraction} of the best throughput achievable within {@code maxPoolSize}.
     */
    public int poolSizeAtFraction(double fraction, int maxPoolSize) {
        if (!(fraction > 0.0 && fraction < 1.0)) {
            throw new IllegalArgumentException("fraction must be in (0, 1): " + fraction);
        }
        int cap = Math.max(1, Math.min(maxPoolSize, optimalPoolSize()));
        if (sigma >= 1.0) {
            return 1;
        }
        double peakSize = Math.min(optimalPoolSizeReal(), cap);
        double reference;
        if (Double.isInfinite(peakSize)) {
            if (sigma == 0.0) {
                return cap;
            }
            reference = lambda / sigma;
        } else {
            reference = throughputAt(peakSize);
        }
        double target = fraction * reference;
        double a = target * kappa;
        double b = target * (sigma - kappa) - lambda;
        double c = target * (1.0 - sigma);
        double root;
        if (a == 0.0) {
            root = b >= 0.0 ? 1.0 : c / -b;
        } else {
            double disc = Math.max(0.0, b * b - 4.0 * a * c);
            root = (-b - Math.sqrt(disc)) / (2.0 * a);
        }
        return clampCeil(Math.max(1.0, root), cap);
    }

    private static int clampCeil(double real, int cap) {
        if (Double.isInfinite(real) || real >= cap) {
            return cap;
        }
        return Math.max(1, Math.min(cap, (int) Math.ceil(real - 1e-9)));
    }
}
