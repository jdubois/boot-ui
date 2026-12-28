package io.github.jdubois.bootui.engine.journal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.description;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.spi.ConfigEntry;
import io.github.jdubois.bootui.spi.ConfigProvider;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which sensitive values a log event's text is compared with, what is read of the text, and what is kept of a match. */
class LogSecretMatcherTests {

    /** An invented value, joined at run time. */
    private static final String PLANTED = String.join("-", "made", "up", "value", "0001");

    private final List<ConfigEntry> entries = new ArrayList<>();
    private final ConfigProvider config = mock(ConfigProvider.class);

    LogSecretMatcherTests() {
        when(config.entries()).thenReturn(entries);
    }

    @Test
    void namesThePropertyWhoseValueTheMessageContains() {
        set("payment.api-secret", PLANTED);

        assertThat(matcher().compare("Refused " + PLANTED + " twice", null))
                .isEqualTo(new LogSecrets(List.of("payment.api-secret"), true));
        assertThat(matcher().compare("Refused twice", null)).isEqualTo(LogSecrets.NONE);
    }

    @Test
    void keepsOnlyTheNameOfTheProperty() {
        set("payment.api-secret", PLANTED);

        assertThat(matcher().compare("Refused " + PLANTED, null))
                .hasToString("LogSecrets[properties=[payment.api-secret], complete=true]");
    }

    @Test
    void namesEveryPropertyWithTheSameOrAnotherMatchedValue() {
        String other = String.join("_", "another", "invented", "one");
        set("payment.api-secret", PLANTED);
        set("PAYMENT_API_SECRET", PLANTED);
        set("mail.password", other);

        assertThat(matcher().compare(PLANTED + " and " + other, null).properties())
                .containsExactly("PAYMENT_API_SECRET", "mail.password", "payment.api-secret");
    }

    @Test
    void comparesTheResolvedValueOfAPlaceholder() {
        set("payment.api-secret", "${PAYMENT}", PLANTED);

        assertThat(matcher().compare("Refused " + PLANTED, null).properties()).containsExactly("payment.api-secret");
    }

    @Test
    void comparesOnlyPropertiesThatHoldACredential() {
        set("payment.region", PLANTED);

        LogSecretMatcher matcher = matcher();

        assertThat(matcher.values()).isEqualTo(new LogSecretMatcher.Values(0, 0));
        set("payment.api-secret", "another-invented-value");
        assertThat(matcher().compare("Region " + PLANTED, null)).isEqualTo(LogSecrets.NONE);
    }

    @Test
    void anOrdinaryValueIsNoSecretThoughTheConfigurationPanelMasksItsName() {
        List<String> ordinary = List.of(
                "quarkus.http.auth.permission.x.policy=authenticated",
                "PWD=/home/dev/acme-shop",
                "OLDPWD=/home/dev/acme-shop",
                "server.ssl.key-store=/etc/app/keystore.p12",
                "server.ssl.trust-store=classpath:tls/truststore.p12",
                "server.ssl.certificate-private-key=/etc/app/tls/key.pem",
                "spring.ssl.bundle.pem.acme.keystore.private-key=classpath:tls/server.key",
                "acme.jwt.private-key=C:\\acme\\tls\\server.key",
                "acme.jwt.signing-key-algorithm=RSASSA-PKCS1-v1_5",
                "acme.access-token-validity=15 minutes and 30 seconds",
                "acme.oauth.token-uri=https://login.example.com/oauth/token",
                "spring.security.oauth2.client.provider.acme.issuer-uri=https://login.example.com/realms/acme",
                "quarkus.oidc.auth-server-url=http://localhost:8180/realms/acme",
                "spring.kafka.consumer.key-deserializer=org.apache.kafka.common.serialization.StringDeserializer",
                "spring.security.oauth2.client.registration.acme.authorization-grant-type=authorization_code",
                "spring.security.oauth2.client.registration.acme.client-authentication-method=client_secret_basic",
                "acme.oauth.token-exchange-grant=urn:ietf:params:oauth:grant-type:token-exchange",
                "quarkus.mongodb.credentials.auth-mechanism=SCRAM-SHA-256",
                "acme.auth.database-url=jdbc:postgresql://reporting_account@db.example.com/shop");
        set("payment.api-secret", PLANTED);
        for (String property : ordinary) {
            set(name(property), value(property));
        }
        LogSecretMatcher matcher = matcher();

        assertThat(ordinary)
                .filteredOn(property -> !matcher.compare("Cannot use " + value(property), null)
                        .properties()
                        .isEmpty())
                .isEmpty();
        assertThat(matcher.compare("No route for reporting_account", null)).isEqualTo(LogSecrets.NONE);
    }

    @Test
    void aGenuineSecretIsFoundUnderTheNamesOfCredentials() {
        List<String> names = List.of(
                "spring.datasource.password",
                "DB_PASSWORD",
                "PGPASSWORD",
                "server.ssl.key-store-password",
                "acme.ssh.passphrase",
                "app.jwt.secret",
                "quarkus.oidc.credentials.secret",
                "acme.clientSecret",
                "VAULT_TOKEN",
                "acme.mail.credential",
                "acme.mail.credentials",
                "my.apiKey",
                "my.api-key",
                "MY_API_KEY",
                "acme.s3.access_key",
                "acme.s3.secretKey",
                "acme.jwt.private-key",
                "acme.jwt.signing.key",
                "acme.encryption-key");

        assertThat(names)
                .filteredOn(name -> {
                    entries.clear();
                    set(name, PLANTED);
                    LogSecrets found = matcher().compare("Refused " + PLANTED, null);
                    return found == null || !found.properties().equals(List.of(name));
                })
                .isEmpty();
    }

    @Test
    void aTokenRecognisedByItsShapeIsFoundUnderAnyName() {
        String token = String.join(".", "eyJtYWRlLXVwIjoxfQ", "eyJpbnZlbnRlZCI6MX0", "bWFkZS11cA");
        set("payment.reference", token);
        set("payment.origin", "${ORIGIN}", token);

        assertThat(matcher().compare("Refused " + token, null).properties())
                .containsExactly("payment.origin", "payment.reference");
    }

    @Test
    void aUrlCountsOnlyForTheCredentialInIt() {
        set("payment.api-secret", "another-invented-value");
        for (String url : List.of(
                "https://app:" + PLANTED + "@login.example.com/realms",
                "redis://:" + PLANTED + "@login.example.com/realms",
                "https://" + PLANTED + "@login.example.com/realms",
                "jdbc:sqlserver://login.example.com/realms;user=app;password=" + PLANTED,
                "https://login.example.com/realms?page=1&access_token=" + PLANTED,
                "https://login.example.com/realms?secret_key=" + PLANTED)) {
            set("acme.url", url);
            LogSecretMatcher matcher = matcher();

            assertThat(matcher.compare("Refused " + PLANTED, null).properties())
                    .as(url)
                    .containsExactly("acme.url");
            assertThat(matcher.compare("No answer from " + url, null).properties())
                    .as(url)
                    .containsExactly("acme.url");
            assertThat(matcher.compare("No answer from https://login.example.com/realms", null))
                    .as(url)
                    .isEqualTo(LogSecrets.NONE);
        }
    }

    @Test
    void aShortCredentialIsFoundWithTheUrlPartAroundItOnly() {
        set("acme.db.url", "mongodb://shop:s3cret@db.example.com/shop?authSource=administrators");
        LogSecretMatcher matcher = matcher();

        assertThat(matcher.compare("Cannot open mongodb://shop:s3cret@db.example.com/shop", null)
                        .properties())
                .containsExactly("acme.db.url");
        assertThat(matcher.compare("Not so s3cret: db.example.com/shop?authSource=administrators", null))
                .isEqualTo(LogSecrets.NONE);
    }

    @Test
    void thePasswordOfAUrlIsFoundDecodedToo() {
        set("acme.url", "https://app:" + PLANTED + "%40x%2By@login.example.com/realms?token=" + PLANTED + "+z");
        LogSecretMatcher matcher = matcher();

        assertThat(matcher.compare("Refused " + PLANTED + "@x+y", null).properties())
                .containsExactly("acme.url");
        assertThat(matcher.compare("Refused " + PLANTED + "%40x%2By", null).properties())
                .containsExactly("acme.url");
        assertThat(matcher.compare("Refused " + PLANTED + " z", null).properties())
                .containsExactly("acme.url");
        assertThat(matcher.compare("Refused " + PLANTED, null)).isEqualTo(LogSecrets.NONE);
    }

    @Test
    void aUrlWithoutARecognisedCredentialUnderTheNameOfOneIsCountedAsLeftOut() {
        set("acme.storage-token", "https://acme.example.com/files?sig=" + PLANTED);
        set("acme.storage-url", "https://acme.example.com/files?sig=" + PLANTED);

        assertThat(matcher().values()).isEqualTo(new LogSecretMatcher.Values(0, 1));
    }

    @Test
    void theValuesItHoldsAreInNoText() throws Exception {
        set("payment.api-secret", PLANTED);
        Field state = LogSecretMatcher.class.getDeclaredField("state");
        state.setAccessible(true);

        assertThat(String.valueOf(state.get(matcher())))
                .contains("payment.api-secret")
                .doesNotContain(PLANTED);
    }

    @Test
    void leavesOutAndCountsShortUnresolvedAndMaskedValues() {
        set("a.password", "x".repeat(LogSecretMatcher.MIN_LENGTH - 1));
        set("b.password", "${MISSING}", null);
        set("c.password", "${MISSING}-suffix-kept");
        set("d.password", "******");
        set("e.password", "");
        set("f.password", "y".repeat(LogSecretMatcher.MIN_LENGTH));

        LogSecretMatcher matcher = matcher();

        assertThat(matcher.values()).isEqualTo(new LogSecretMatcher.Values(1, 4));
        assertThat(matcher.compare("x".repeat(20) + " ${MISSING}-suffix-kept ******", null))
                .isEqualTo(LogSecrets.NONE);
        assertThat(matcher.compare("y".repeat(20), null).properties()).containsExactly("f.password");
    }

    @Test
    void comparesNothingWhenNoValueIsLongEnough() {
        set("a.password", "short");

        assertThat(matcher().compare("short", null)).isNull();
    }

    @Test
    void readsTheMessagesOfTheExceptionItsCausesAndTheSuppressedOnes() {
        set("payment.api-secret", PLANTED);
        LogSecretMatcher matcher = matcher();
        RuntimeException suppressing = new IllegalStateException("outer");
        suppressing.addSuppressed(new IllegalArgumentException(PLANTED));

        assertThat(matcher.compare("Failed", new IllegalStateException(PLANTED)).properties())
                .as("the exception")
                .containsExactly("payment.api-secret");
        assertThat(matcher.compare("Failed", new IllegalStateException("outer", new RuntimeException(PLANTED)))
                        .properties())
                .as("its cause")
                .containsExactly("payment.api-secret");
        assertThat(matcher.compare("Failed", suppressing).properties())
                .as("a suppressed one")
                .containsExactly("payment.api-secret");
    }

    @Test
    void saysWhenABoundLeftExceptionsUnread() {
        set("payment.api-secret", PLANTED);
        LogSecretMatcher matcher = matcher();

        assertThat(matcher.compare("Failed", chain(LogSecretMatcher.MAX_THROWABLES, PLANTED)))
                .isEqualTo(new LogSecrets(List.of("payment.api-secret"), true));
        assertThat(matcher.compare("Failed", chain(LogSecretMatcher.MAX_THROWABLES + 1, PLANTED)))
                .isEqualTo(new LogSecrets(List.of(), false));
    }

    @Test
    void saysWhenABoundLeftTextUnread() {
        set("payment.api-secret", PLANTED);
        LogSecretMatcher matcher = matcher();
        String filler = ".".repeat(LogSecretMatcher.MAX_TEXT_LENGTH - PLANTED.length());

        assertThat(matcher.compare(filler + PLANTED, null))
                .isEqualTo(new LogSecrets(List.of("payment.api-secret"), true));
        assertThat(matcher.compare(filler + "." + PLANTED, null)).isEqualTo(new LogSecrets(List.of(), false));
        assertThat(matcher.compare("Failed", new RuntimeException(filler + "." + PLANTED)))
                .isEqualTo(new LogSecrets(List.of(), false));
    }

    @Test
    void aCycleOfCausesEndsAndIsCompletelyRead() {
        set("payment.api-secret", PLANTED);
        RuntimeException first = new RuntimeException("first");
        first.initCause(new RuntimeException("second", first));

        assertThat(matcher().compare("Failed", first)).isEqualTo(LogSecrets.NONE);
    }

    @Test
    void anExceptionWhoseMessageCannotBeReadIsNeverReportedClean() {
        set("payment.api-secret", PLANTED);
        for (boolean linkage : new boolean[] {false, true}) {
            RuntimeException broken = new RuntimeException() {
                @Override
                public String getMessage() {
                    if (linkage) {
                        throw new NoClassDefFoundError("broken");
                    }
                    throw new IllegalStateException("broken");
                }
            };

            assertThat(matcher().compare("Refused " + PLANTED, broken))
                    .isEqualTo(new LogSecrets(List.of("payment.api-secret"), false));
        }
    }

    @Test
    void readsTheConfigurationOnlyWhenCreatedAndRefreshed() {
        set("payment.api-secret", PLANTED);
        LogSecretMatcher matcher = matcher();
        String changed = String.join("-", "changed", "made", "up", "value");
        set("payment.api-secret", changed);

        matcher.compare(changed, null);
        verify(config, description("a log event reads no configuration")).entries();
        assertThat(matcher.compare(changed, null)).isEqualTo(LogSecrets.NONE);

        matcher.refresh();
        assertThat(matcher.compare(changed, null).properties()).containsExactly("payment.api-secret");
        assertThat(matcher.compare(PLANTED, null)).isEqualTo(LogSecrets.NONE);
    }

    @Test
    void aConfigurationThatCannotBeReadHasNoCountAndComparesNothing() {
        set("payment.api-secret", PLANTED);
        LogSecretMatcher matcher = matcher();
        when(config.entries()).thenThrow(new IllegalStateException(PLANTED));

        matcher.refresh();

        assertThat(matcher.values()).isNull();
        assertThat(matcher.compare("Refused " + PLANTED, null)).isNull();
    }

    private static String name(String property) {
        return property.substring(0, property.indexOf('='));
    }

    private static String value(String property) {
        return property.substring(property.indexOf('=') + 1);
    }

    private LogSecretMatcher matcher() {
        return new LogSecretMatcher(config);
    }

    /** A chain of {@code length} exceptions whose last one carries {@code message}. */
    private static Throwable chain(int length, String message) {
        Throwable thrown = new RuntimeException(message);
        for (int i = 1; i < length; i++) {
            thrown = new RuntimeException("level " + i, thrown);
        }
        return thrown;
    }

    private void set(String name, String value) {
        set(name, value, value);
    }

    private void set(String name, String raw, String resolved) {
        entries.removeIf(entry -> entry.name().equals(name));
        entries.add(new ConfigEntry(name, raw, "test"));
        when(config.resolvedValue(name)).thenReturn(resolved);
    }
}
