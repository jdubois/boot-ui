package io.github.jdubois.bootui.engine.oracle;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Set;
import javax.sql.DataSource;

/**
 * Declaration-only detection of Oracle JDBC datasources without opening a connection.
 *
 * <p>Only the JDBC sub-protocol vendor token (or Quarkus {@code db-kind}) can declare Oracle. An H2 database
 * running {@code jdbc:h2:mem:oracle;MODE=Oracle} has vendor token {@code h2} and is never classified as Oracle,
 * whereas wrapping drivers ({@code jdbc:aws-wrapper:oracle:thin:@...}, {@code jdbc:p6spy:oracle:thin:@...},
 * {@code jdbc:otel:oracle:thin:@...}, Testcontainers {@code jdbc:tc:oracle:...}) remain recognized.</p>
 */
public final class OracleDataSourceDetection {

    private static final Set<String> WRAPPING_DRIVERS = Set.of("aws-wrapper", "p6spy", "otel", "tc", "log4jdbc");

    private OracleDataSourceDetection() {}

    public static boolean isOracleJdbcUrl(String value) {
        if (value == null) {
            return false;
        }
        String url = value.strip().toLowerCase(Locale.ROOT);
        if (!url.startsWith("jdbc:")) {
            return false;
        }
        int atIndex = url.indexOf('@');
        int slashIndex = url.indexOf("//");
        int end = url.length();
        if (atIndex >= 0) {
            end = Math.min(end, atIndex);
        }
        if (slashIndex >= 0) {
            end = Math.min(end, slashIndex);
        }
        String declaration = url.substring(0, end);
        String[] segments = declaration.split(":", -1);
        for (int index = 1; index < segments.length; index++) {
            String segment = segments[index];
            if (segment.isEmpty()) {
                return false;
            }
            if (!WRAPPING_DRIVERS.contains(segment)) {
                return segment.equals("oracle");
            }
        }
        return false;
    }

    public static boolean isOracleDbKind(String value) {
        return value != null && value.strip().equalsIgnoreCase("oracle");
    }

    public static String jdbcUrlOf(DataSource source) {
        if (source == null) {
            return null;
        }
        for (String name : new String[] {"getJdbcUrl", "getUrl"}) {
            try {
                Method method = source.getClass().getMethod(name);
                if (method.getReturnType() != String.class) {
                    continue;
                }
                method.trySetAccessible();
                Object value = method.invoke(source);
                if (value instanceof String url && !url.isBlank()) {
                    return url;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Unknown declaration is deliberately not treated as a negative answer.
            }
        }
        return null;
    }
}
