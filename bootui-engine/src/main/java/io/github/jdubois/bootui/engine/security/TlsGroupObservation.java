package io.github.jdubois.bootui.engine.security;

import java.lang.reflect.InvocationTargetException;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

/** Only derived facts leave the explicit scan, never provider text or property values. */
public enum TlsGroupObservation {
    HYBRID,
    ABSENT,
    ABSENT_WITH_PROPERTY,
    UNKNOWN,
    FAILED;

    // IANA TLS Supported Groups, including the three JEP 527 groups.
    private static final Set<String> HYBRIDS = Set.of(
            "x25519mlkem768",
            "secp256r1mlkem768",
            "secp384r1mlkem1024",
            "secp256r1mlkem512",
            "mlkem512x25519",
            "curvesm2mlkem768",
            "mlkem1024x448");
    private static final Set<String> STANDALONE = Set.of("mlkem512", "mlkem768", "mlkem1024");

    public boolean missingHybrid() {
        return this == ABSENT || this == ABSENT_WITH_PROPERTY;
    }

    public boolean assessed() {
        return this == HYBRID || missingHybrid();
    }

    public static TlsGroupObservation inspect() {
        try {
            if (System.getProperty("org.graalvm.nativeimage.imagecode") != null) {
                return UNKNOWN;
            }
            // Resolve the Java 20 API before first use of the process-wide context and its key/trust stores.
            var getter = SSLParameters.class.getMethod("getNamedGroups");
            SSLParameters parameters = SSLContext.getDefault().getDefaultSSLParameters();
            return classify(
                    (String[]) getter.invoke(parameters), () -> System.getProperty("jdk.tls.namedGroups") != null);
        } catch (NoSuchMethodException ex) {
            return UNKNOWN;
        } catch (InvocationTargetException ex) {
            if (ex.getCause() instanceof Error error && !(error instanceof LinkageError)) {
                throw error;
            }
            return FAILED;
        } catch (IllegalAccessException | NoSuchAlgorithmException | RuntimeException | LinkageError ex) {
            return FAILED;
        }
    }

    static TlsGroupObservation classify(String[] groups, BooleanSupplier propertySet) {
        if (groups == null) {
            return UNKNOWN;
        }
        boolean ambiguous = false;
        for (String group : groups) {
            if (group == null || group.isBlank() || !group.equals(group.strip())) {
                ambiguous = true;
                continue;
            }
            String name = group.toLowerCase(Locale.ROOT);
            if (HYBRIDS.contains(name)) {
                return HYBRID;
            }
            if (!STANDALONE.contains(name) && name.replace("-", "").contains("mlkem")) {
                ambiguous = true;
            }
        }
        if (ambiguous) {
            return UNKNOWN;
        }
        try {
            return propertySet.getAsBoolean() ? ABSENT_WITH_PROPERTY : ABSENT;
        } catch (SecurityException ex) {
            // Property presence is optional guidance, not evidence of group membership.
            return ABSENT;
        }
    }
}
