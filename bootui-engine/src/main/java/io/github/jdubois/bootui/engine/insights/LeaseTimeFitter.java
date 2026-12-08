package io.github.jdubois.bootui.engine.insights;

import java.util.Arrays;

/**
 * Closed-form Universal Scalability Law fitter in response-time (lease-time) space (Schwartz 2015, Eq. 6; Mihalcea
 * &amp; Meza 2026):
 *
 * <pre>
 *     W(c) = W_0 * [1 + sigma * (c - 1) + kappa * c * (c - 1)]
 *          = a + b * (c - 1) + d * c * (c - 1)
 * </pre>
 *
 * with {@code lambda = 1 / a}, {@code sigma = b / a}, and {@code kappa = d / a}. Solves the exact convex constrained
 * weighted least-squares problem over {@code a > 0, 0 <= b <= a, d >= 0} by active-set enumeration of all six faces of
 * the feasible cone, requiring zero external math libraries, zero start values, and no observed {@code c = 1} point.
 */
public final class LeaseTimeFitter {

    /** Two-sided 95% Student-t critical values for degrees of freedom 1..30. */
    private static final double[] T_95 = {
        Double.NaN,
        12.7062,
        4.3027,
        3.1824,
        2.7764,
        2.5706,
        2.4469,
        2.3646,
        2.3060,
        2.2622,
        2.2281,
        2.2010,
        2.1788,
        2.1604,
        2.1448,
        2.1314,
        2.1199,
        2.1098,
        2.1009,
        2.0930,
        2.0860,
        2.0796,
        2.0739,
        2.0687,
        2.0639,
        2.0595,
        2.0555,
        2.0518,
        2.0484,
        2.0452,
        2.0423
    };

    private LeaseTimeFitter() {}

    /** Fitted USL model together with goodness-of-fit and delta-method standard errors. */
    public record Fit(
            UslModel model,
            double rSquared,
            double relativeThroughputRmse,
            double lambdaStdErr,
            double sigmaStdErr,
            double kappaStdErr,
            int degreesOfFreedom,
            int pointCount,
            double minConcurrency,
            double maxConcurrency,
            boolean interiorKappaSignificant) {

        /**
         * Whether {@code kappa > 0} is statistically distinguishable from zero at the two-sided 95% Student-t level
         * on the unconstrained 3-parameter quadratic term with at least 5 degrees of freedom.
         */
        public boolean kappaSignificantAt95() {
            return interiorKappaSignificant && degreesOfFreedom >= 5 && model.kappa() > 0.0;
        }
    }

    /** Unweighted fit over {@code (concurrency, leaseSeconds)} points with {@code concurrency >= 1}. */
    public static Fit fit(double[] concurrency, double[] leaseSeconds) {
        double[] weights = new double[concurrency.length];
        Arrays.fill(weights, 1.0);
        return fit(concurrency, leaseSeconds, weights);
    }

    /**
     * Weighted fit over {@code m >= 3} points with {@code concurrency >= 1.0}, {@code leaseSeconds > 0}, and
     * {@code weights > 0}, spanning at least two distinct concurrency values.
     */
    public static Fit fit(double[] concurrency, double[] leaseSeconds, double[] weights) {
        int m = concurrency.length;
        if (leaseSeconds.length != m || weights.length != m) {
            throw new IllegalArgumentException("concurrency, leaseSeconds, and weights must have equal length");
        }
        if (m < 3) {
            throw new IllegalArgumentException("at least 3 points are required, got " + m);
        }
        double minC = Double.POSITIVE_INFINITY;
        double maxC = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < m; i++) {
            double c = concurrency[i];
            double w = leaseSeconds[i];
            double wt = weights[i];
            if (!(c >= 1.0 - 1e-9 && Double.isFinite(c))
                    || !(w > 0.0 && Double.isFinite(w))
                    || !(wt > 0.0 && Double.isFinite(wt))) {
                throw new IllegalArgumentException(
                        "invalid point at " + i + ": c=" + c + ", W=" + w + ", weight=" + wt);
            }
            minC = Math.min(minC, c);
            maxC = Math.max(maxC, c);
        }
        long distinctBuckets = Arrays.stream(concurrency)
                .map(c -> Math.round(c * 100.0) / 100.0)
                .distinct()
                .count();
        if (distinctBuckets < 2 || maxC - minC < 0.25) {
            throw new IllegalArgumentException("insufficient concurrency spread: [" + minC + ", " + maxC + "]");
        }

        double scaleC = Math.max(1.0, maxC);
        Solution interiorRaw = m >= Face.INTERIOR.parameterCount
                ? solveFace(concurrency, leaseSeconds, weights, scaleC, Face.INTERIOR)
                : null;
        boolean interiorSignificant = false;
        if (interiorRaw != null && interiorRaw.dof >= 5 && interiorRaw.abd[2] > 0.0) {
            double dSe = Math.sqrt(Math.max(0.0, interiorRaw.covAbd[2][2]));
            if (Double.isFinite(dSe) && interiorRaw.abd[2] - t95(interiorRaw.dof) * dSe > 0.0) {
                interiorSignificant = true;
            }
        }

        Solution best = null;
        for (Face face : Face.values()) {
            if (m < face.parameterCount) {
                continue;
            }
            Solution candidate =
                    face == Face.INTERIOR ? interiorRaw : solveFace(concurrency, leaseSeconds, weights, scaleC, face);
            if (candidate != null && candidate.feasible() && (best == null || candidate.sse < best.sse)) {
                best = candidate;
            }
        }
        if (best == null) {
            throw new IllegalArgumentException("singular or infeasible lease-time USL design");
        }

        double a = best.abd[0];
        double b = Math.max(0.0, Math.min(a, best.abd[1]));
        double d = Math.max(0.0, best.abd[2]);
        double sigma = Math.min(1.0, Math.max(0.0, b / a));
        double kappa = Math.max(0.0, d / a);
        UslModel model = new UslModel(1.0 / a, sigma, kappa);

        double[][] cov = best.covAbd;
        double lambdaVar = cov[0][0] / Math.pow(a, 4);
        double sigmaVar = deltaRatioVariance(cov, 1, a, b);
        double kappaVar = deltaRatioVariance(cov, 2, a, d);

        return new Fit(
                model,
                throughputRSquared(concurrency, leaseSeconds, model),
                relativeThroughputRmse(concurrency, leaseSeconds, model),
                Math.sqrt(Math.max(0.0, lambdaVar)),
                Math.sqrt(Math.max(0.0, sigmaVar)),
                Math.sqrt(Math.max(0.0, kappaVar)),
                Math.max(0, best.dof),
                m,
                Math.max(1.0, minC),
                maxC,
                interiorSignificant);
    }

    static double t95(int dof) {
        if (dof <= 0) {
            return Double.POSITIVE_INFINITY;
        }
        if (dof < T_95.length) {
            return T_95[dof];
        }
        // Peizer-Pratt / Cornish-Fisher two-sided 95% approximation accurate to <1e-4 for dof > 30.
        double z = 1.959963984540054;
        return z + (z * z * z + z) / (4.0 * dof);
    }

    /**
     * Six faces of the convex cone {@code a > 0, 0 <= b <= a, d >= 0}. Scaled basis prevents ill-conditioning when
     * {@code c} is large: {@code u1 = (c - 1) / S}, {@code u2 = c(c - 1) / S^2}.
     */
    private enum Face {
        INTERIOR(3),
        B_ZERO(2),
        D_ZERO(2),
        B_EQUALS_A(2),
        B_ZERO_D_ZERO(1),
        B_EQUALS_A_D_ZERO(1);

        final int parameterCount;

        Face(int parameterCount) {
            this.parameterCount = parameterCount;
        }
    }

    private record Solution(double[] abd, double[][] covAbd, double sse, int dof) {
        boolean feasible() {
            double a = abd[0];
            double b = abd[1];
            double d = abd[2];
            double tol = 1e-12 * Math.max(1.0, a);
            return a > 0.0
                    && Double.isFinite(a)
                    && b >= -tol
                    && b <= a + tol
                    && d >= -tol
                    && Double.isFinite(b)
                    && Double.isFinite(d);
        }
    }

    private static Solution solveFace(double[] c, double[] w, double[] weight, double scaleC, Face face) {
        int p = face.parameterCount;
        int m = c.length;
        double[][] xtx = new double[p][p];
        double[] xty = new double[p];
        double[] row = new double[p];

        for (int i = 0; i < m; i++) {
            fillScaledRow(c[i], scaleC, face, row);
            double wt = weight[i];
            double y = w[i];
            for (int r = 0; r < p; r++) {
                xty[r] += wt * row[r] * y;
                for (int s = 0; s < p; s++) {
                    xtx[r][s] += wt * row[r] * row[s];
                }
            }
        }

        double[][] inv = invert(xtx);
        if (inv == null) {
            return null;
        }
        double[] theta = new double[p];
        for (int r = 0; r < p; r++) {
            for (int s = 0; s < p; s++) {
                theta[r] += inv[r][s] * xty[s];
            }
        }

        // Map scaled parameter vector theta -> unscaled (a, b, d) via linear transform J (abd = J * theta).
        double[][] jMat = unscaleTransform(scaleC, face);
        double[] abd = new double[3];
        for (int r = 0; r < 3; r++) {
            for (int s = 0; s < p; s++) {
                abd[r] += jMat[r][s] * theta[s];
            }
        }

        double sse = 0.0;
        for (int i = 0; i < m; i++) {
            double ci = Math.max(1.0, c[i]);
            double pred = abd[0] + abd[1] * (ci - 1.0) + abd[2] * ci * (ci - 1.0);
            double res = w[i] - pred;
            sse += weight[i] * res * res;
        }

        int dof = m - p;
        double s2 = dof > 0 ? sse / dof : 0.0;
        // Cov(abd) = s2 * J * inv * J^T
        double[][] jInv = new double[3][p];
        for (int r = 0; r < 3; r++) {
            for (int s = 0; s < p; s++) {
                for (int k = 0; k < p; k++) {
                    jInv[r][s] += jMat[r][k] * inv[k][s];
                }
            }
        }
        double[][] covAbd = new double[3][3];
        for (int r = 0; r < 3; r++) {
            for (int s = 0; s < 3; s++) {
                double sum = 0.0;
                for (int k = 0; k < p; k++) {
                    sum += jInv[r][k] * jMat[s][k];
                }
                covAbd[r][s] = s2 * sum;
            }
        }
        return new Solution(abd, covAbd, sse, dof);
    }

    private static void fillScaledRow(double rawC, double s, Face face, double[] out) {
        double c = Math.max(1.0, rawC);
        double u1 = (c - 1.0) / s;
        double u2 = c * (c - 1.0) / (s * s);
        double uC = c / s;
        switch (face) {
            case INTERIOR -> {
                out[0] = 1.0;
                out[1] = u1;
                out[2] = u2;
            }
            case B_ZERO -> {
                out[0] = 1.0;
                out[1] = u2;
            }
            case D_ZERO -> {
                out[0] = 1.0;
                out[1] = u1;
            }
            case B_EQUALS_A -> {
                // W(c) = a * c + d * c(c - 1) = (a * s) * (c / s) + (d * s^2) * u2
                out[0] = uC;
                out[1] = u2;
            }
            case B_ZERO_D_ZERO -> out[0] = 1.0;
            case B_EQUALS_A_D_ZERO -> out[0] = uC;
        }
    }

    private static double[][] unscaleTransform(double s, Face face) {
        double invS = 1.0 / s;
        double invS2 = 1.0 / (s * s);
        return switch (face) {
            case INTERIOR -> new double[][] {{1.0, 0.0, 0.0}, {0.0, invS, 0.0}, {0.0, 0.0, invS2}};
            case B_ZERO -> new double[][] {{1.0, 0.0}, {0.0, 0.0}, {0.0, invS2}};
            case D_ZERO -> new double[][] {{1.0, 0.0}, {0.0, invS}, {0.0, 0.0}};
            case B_EQUALS_A -> new double[][] {{invS, 0.0}, {invS, 0.0}, {0.0, invS2}};
            case B_ZERO_D_ZERO -> new double[][] {{1.0}, {0.0}, {0.0}};
            case B_EQUALS_A_D_ZERO -> new double[][] {{invS}, {invS}, {0.0}};
        };
    }

    private static double deltaRatioVariance(double[][] cov, int k, double a, double q) {
        double ga = -q / (a * a);
        double gq = 1.0 / a;
        return ga * ga * cov[0][0] + 2.0 * ga * gq * cov[0][k] + gq * gq * cov[k][k];
    }

    private static double[][] invert(double[][] matrix) {
        int n = matrix.length;
        double[][] aug = new double[n][2 * n];
        double norm = 0.0;
        for (int i = 0; i < n; i++) {
            System.arraycopy(matrix[i], 0, aug[i], 0, n);
            aug[i][n + i] = 1.0;
            for (int j = 0; j < n; j++) {
                norm = Math.max(norm, Math.abs(matrix[i][j]));
            }
        }
        for (int col = 0; col < n; col++) {
            int pivot = col;
            for (int r = col + 1; r < n; r++) {
                if (Math.abs(aug[r][col]) > Math.abs(aug[pivot][col])) {
                    pivot = r;
                }
            }
            if (Math.abs(aug[pivot][col]) <= 1e-12 * Math.max(norm, 1e-300)) {
                return null;
            }
            double[] tmp = aug[col];
            aug[col] = aug[pivot];
            aug[pivot] = tmp;
            double div = aug[col][col];
            for (int j = 0; j < 2 * n; j++) {
                aug[col][j] /= div;
            }
            for (int r = 0; r < n; r++) {
                if (r != col && aug[r][col] != 0.0) {
                    double factor = aug[r][col];
                    for (int j = 0; j < 2 * n; j++) {
                        aug[r][j] -= factor * aug[col][j];
                    }
                }
            }
        }
        double[][] inv = new double[n][n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(aug[i], n, inv[i], 0, n);
        }
        return inv;
    }

    private static double throughputRSquared(double[] c, double[] w, UslModel model) {
        int m = c.length;
        double mean = 0.0;
        for (int i = 0; i < m; i++) {
            mean += Math.max(1.0, c[i]) / w[i];
        }
        mean /= m;
        double ssTot = 0.0;
        double ssRes = 0.0;
        for (int i = 0; i < m; i++) {
            double ci = Math.max(1.0, c[i]);
            double obs = ci / w[i];
            double pred = model.throughputAt(ci);
            ssTot += (obs - mean) * (obs - mean);
            ssRes += (obs - pred) * (obs - pred);
        }
        if (ssTot == 0.0) {
            return ssRes == 0.0 ? 1.0 : 0.0;
        }
        return 1.0 - ssRes / ssTot;
    }

    private static double relativeThroughputRmse(double[] c, double[] w, UslModel model) {
        int m = c.length;
        double sumObs = 0.0;
        double ssRes = 0.0;
        for (int i = 0; i < m; i++) {
            double ci = Math.max(1.0, c[i]);
            double obs = ci / w[i];
            double err = obs - model.throughputAt(ci);
            sumObs += obs;
            ssRes += err * err;
        }
        double meanObs = sumObs / m;
        return meanObs > 0.0 ? Math.sqrt(ssRes / m) / meanObs : Double.POSITIVE_INFINITY;
    }
}
