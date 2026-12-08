package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Random;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

class LeaseTimeFitterTests {

    @Test
    void recoversExactUslCoefficientsAndOptimumOnCleanCurveWithoutObservedSingleConcurrency() {
        // HikariCP read-mostly coefficients from Mihalcea & Meza (ICASC 2026, Table I): sigma=0.1212, kappa=0.000432,
        // N*=45.
        UslModel truth = new UslModel(1_200.0, 0.1212, 0.000432);
        double[] c = {2, 4, 8, 12, 16, 24, 32, 48, 64, 80};
        double[] w = new double[c.length];
        for (int i = 0; i < c.length; i++) {
            w[i] = truth.leaseSecondsAt(c[i]);
        }

        LeaseTimeFitter.Fit fit = LeaseTimeFitter.fit(c, w);
        assertThat(fit.model().lambda()).isCloseTo(1_200.0, Offset.offset(1e-6));
        assertThat(fit.model().sigma()).isCloseTo(0.1212, Offset.offset(1e-6));
        assertThat(fit.model().kappa()).isCloseTo(0.000432, Offset.offset(1e-8));
        assertThat(fit.model().optimalPoolSize()).isEqualTo(45);
        assertThat(fit.rSquared()).isCloseTo(1.0, Offset.offset(1e-12));
        assertThat(fit.kappaSignificantAt95()).isTrue();
    }

    @Test
    void recoversCoefficientsAndPeakUnderDeterministicGaussianNoise() {
        UslModel truth = new UslModel(800.0, 0.08, 0.0006);
        double[] c = {2, 4, 6, 8, 12, 16, 24, 32, 40, 52, 64, 80};
        double[] w = new double[c.length];
        Random rng = new Random(2026_12_08L);
        for (int i = 0; i < c.length; i++) {
            double clean = truth.leaseSecondsAt(c[i]);
            w[i] = clean * (1.0 + 0.015 * rng.nextGaussian());
        }

        LeaseTimeFitter.Fit fit = LeaseTimeFitter.fit(c, w);
        assertThat(fit.rSquared()).isGreaterThan(0.97);
        assertThat(fit.model().optimalPoolSize()).isBetween(35, 43);
        assertThat(fit.kappaSignificantAt95()).isTrue();
        assertThat(fit.model().poolSizeAtElasticity(0.10, 80))
                .isLessThan(fit.model().optimalPoolSize());
        assertThat(fit.model().poolSizeAtFraction(0.99, 80))
                .isLessThanOrEqualTo(fit.model().optimalPoolSize());
    }

    @Test
    void integerOptimumComparesBothFloorAndCeilAndClampsSteepContentionToValidRange() {
        // Continuous optimum sqrt((1 - 0.1) / 0.04) = sqrt(22.5) = 4.7434; X(5) = 2.2727 > X(4) = 2.2472.
        UslModel asymmetric = new UslModel(1.0, 0.1, 0.04);
        assertThat(asymmetric.throughputAt(5)).isGreaterThan(asymmetric.throughputAt(4));
        assertThat(asymmetric.optimalPoolSize()).isEqualTo(5);

        // Steep linear growth that would push unconstrained b > a (sigma > 1) must clamp cleanly to sigma <= 1, N* >=
        // 1.
        double[] c = {4, 8, 12, 16, 20, 24, 28, 32};
        double[] steepW = new double[c.length];
        for (int i = 0; i < c.length; i++) {
            // Extrapolates to negative intercept at c=1 if unconstrained -> active-set face b == a (sigma == 1).
            steepW[i] = 0.010 * c[i] + 0.0005 * c[i] * (c[i] - 1.0);
        }
        LeaseTimeFitter.Fit steepFit = LeaseTimeFitter.fit(c, steepW);
        assertThat(steepFit.model().sigma()).isBetween(0.0, 1.0);
        assertThat(steepFit.model().kappa()).isNotNegative();
        assertThat(steepFit.model().optimalPoolSize()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void handlesPureAmdahlLinearScalingAndRejectsDegenerateInputs() {
        // Pure Amdahl (kappa == 0)
        UslModel amdahl = new UslModel(500.0, 0.15, 0.0);
        double[] c = {1, 2, 4, 8, 16, 32, 64, 96};
        double[] wAmdahl = new double[c.length];
        double[] wLinear = new double[c.length];
        for (int i = 0; i < c.length; i++) {
            wAmdahl[i] = amdahl.leaseSecondsAt(c[i]);
            wLinear[i] = 0.002;
        }

        LeaseTimeFitter.Fit amdahlFit = LeaseTimeFitter.fit(c, wAmdahl);
        assertThat(amdahlFit.model().kappa()).isCloseTo(0.0, Offset.offset(1e-10));
        assertThat(amdahlFit.model().optimalPoolSize()).isEqualTo(Integer.MAX_VALUE);
        assertThat(amdahlFit.kappaSignificantAt95()).isFalse();

        LeaseTimeFitter.Fit linearFit = LeaseTimeFitter.fit(c, wLinear);
        assertThat(linearFit.model().sigma()).isCloseTo(0.0, Offset.offset(1e-10));
        assertThat(linearFit.model().kappa()).isCloseTo(0.0, Offset.offset(1e-10));
        assertThat(linearFit.relativeThroughputRmse()).isLessThan(1e-9);

        assertThatThrownBy(() -> LeaseTimeFitter.fit(new double[] {4, 4, 4, 4}, new double[] {0.01, 0.01, 0.01, 0.01}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LeaseTimeFitter.fit(new double[] {0.5, 2.0, 4.0}, new double[] {0.01, 0.01, 0.01}))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
