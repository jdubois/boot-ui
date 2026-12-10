package io.github.jdubois.bootui.engine.oracle;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.engine.support.CredentialRedaction;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** Value parsing, unit conversion, and exposure-policy enforcement for Oracle telemetry. */
final class OracleValues {

    private static final SecretMasker MASKER = new SecretMasker();

    private OracleValues() {}

    static String counter(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            BigInteger number = new BigDecimal(trimmed).toBigIntegerExact();
            return number.signum() < 0 ? null : number.toString();
        } catch (NumberFormatException | ArithmeticException ex) {
            return null;
        }
    }

    static String limitOrCounter(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if ("UNLIMITED".equalsIgnoreCase(trimmed)) {
            return "UNLIMITED";
        }
        return counter(trimmed);
    }

    static Long nonNegativeLong(String value) {
        String normalized = counter(value);
        if (normalized == null) {
            return null;
        }
        try {
            return Long.parseLong(normalized);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Integer nonNegativeInt(String value) {
        String normalized = counter(value);
        if (normalized == null) {
            return null;
        }
        try {
            return Integer.parseInt(normalized);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Double number(String value) {
        if (value == null) {
            return null;
        }
        try {
            double number = new BigDecimal(value.strip()).doubleValue();
            return Double.isFinite(number) && number >= 0 ? number : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Double microsToMillis(String micros, boolean timed) {
        if (!timed || counter(micros) == null) {
            return null;
        }
        return number(new BigDecimal(micros.strip()).movePointLeft(3).toPlainString());
    }

    static Double ratio(String numeratorText, String denominatorText, int scale) {
        String num = counter(numeratorText);
        String den = counter(denominatorText);
        if (num == null || den == null) {
            return null;
        }
        BigDecimal denominator = new BigDecimal(den);
        if (denominator.signum() <= 0) {
            return null;
        }
        return new BigDecimal(num)
                .divide(denominator, scale, RoundingMode.HALF_UP)
                .doubleValue();
    }

    static String multiplyExact(String left, String right) {
        String a = counter(left);
        String b = counter(right);
        if (a == null || b == null) {
            return null;
        }
        return new BigInteger(a).multiply(new BigInteger(b)).toString();
    }

    static String text(String value) {
        if (value == null) {
            return null;
        }
        String safe = CredentialRedaction.redact(value);
        safe = safe.replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
        if (safe.isEmpty()) {
            return null;
        }
        return safe.length() <= 400 ? safe : safe.substring(0, 399) + "…";
    }

    static String exposed(String key, String value, Policy policy) {
        if (value == null) {
            return null;
        }
        if (policy.valueExposure() == ValueExposure.METADATA_ONLY) {
            return SecretMasker.MASKED_VALUE;
        }
        String safe = text(value);
        if (safe == null) {
            return null;
        }
        return policy.valueExposure() != ValueExposure.FULL && policy.maskSecrets()
                ? String.valueOf(MASKER.mask(key, safe))
                : safe;
    }

    static String optionalExposed(String key, String value, Policy policy) {
        if (value == null || policy.valueExposure() == ValueExposure.METADATA_ONLY) {
            return null;
        }
        return exposed(key, value, policy);
    }

    static String settingValue(String name, String value, Policy policy) {
        if (value == null) {
            return null;
        }
        if (policy.valueExposure() == ValueExposure.METADATA_ONLY) {
            return SecretMasker.MASKED_VALUE;
        }
        String safe = text(value);
        if (safe == null) {
            return null;
        }
        if (policy.valueExposure() != ValueExposure.FULL
                && (safe.contains("/") || safe.contains("\\") || safe.contains("@"))) {
            return SecretMasker.MASKED_VALUE;
        }
        return policy.valueExposure() != ValueExposure.FULL && policy.maskSecrets()
                ? String.valueOf(MASKER.mask("oracle.parameter." + name, safe))
                : safe;
    }

    record Policy(ValueExposure valueExposure, boolean maskSecrets) implements ExposurePolicy {
        static Policy of(ExposurePolicy policy) {
            ValueExposure mode = policy == null ? ValueExposure.MASKED : policy.valueExposure();
            return new Policy(mode == null ? ValueExposure.MASKED : mode, policy == null || policy.maskSecrets());
        }
    }
}
