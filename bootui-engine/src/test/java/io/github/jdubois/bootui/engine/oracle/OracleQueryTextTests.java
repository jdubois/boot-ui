package io.github.jdubois.bootui.engine.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.ValueExposure;
import org.junit.jupiter.api.Test;

class OracleQueryTextTests {

    private static final OracleValues.Policy MASKED = new OracleValues.Policy(ValueExposure.MASKED, true);
    private static final OracleValues.Policy FULL = new OracleValues.Policy(ValueExposure.FULL, true);
    private static final OracleValues.Policy METADATA_ONLY = new OracleValues.Policy(ValueExposure.METADATA_ONLY, true);

    @Test
    void masksOracleAlternativeQuotedLiteralsAcrossAllBracketAndCustomDelimiters() {
        assertThat(OracleQueryText.sanitize(
                        "select * from users where note = q'[it's my password: hunter2]' and tag = nq'{O'Brien 123}'",
                        FULL))
                .isEqualTo("select * from users where note = ? and tag = ?")
                .doesNotContain("hunter2")
                .doesNotContain("Brien");

        assertThat(OracleQueryText.sanitize(
                        "select * from users where a = Q'<secret>' and b = q'(token)' and c = q'!val!'", MASKED))
                .isEqualTo("select * from users where a = ? and b = ? and c = ?");
    }

    @Test
    void doesNotTreatBackslashAsSingleQuoteEscapeInOracleSql() {
        // In Oracle SQL, 'C:\' ends at the second apostrophe; treating \' as escaped would expose hunter2!
        String sql = "select * from files where dir = 'C:\\' and api_key = 'hunter2'";
        assertThat(OracleQueryText.sanitize(sql, FULL))
                .isEqualTo("select * from files where dir = ? and api_key = ?")
                .doesNotContain("hunter2");
    }

    @Test
    void masksTruncatedSingleQuotedAlternativeQuotedDoubleQuotedAndCommentTails() {
        assertThat(OracleQueryText.sanitize("select * from t where secret = 'unterminated_secret_value", FULL))
                .isEqualTo("select * from t where secret = ?")
                .doesNotContain("unterminated");

        assertThat(OracleQueryText.sanitize("select * from t where secret = q'[unterminated_alt_secret", FULL))
                .isEqualTo("select * from t where secret = ?")
                .doesNotContain("unterminated");

        assertThat(OracleQueryText.sanitize("alter user app identified by \"Summer2026Secret", FULL))
                .isEqualTo("alter user app identified by ?")
                .doesNotContain("Summer2026");

        assertThat(OracleQueryText.sanitize("select /*+ opt_param('x','secret_hint_cut_at_1000", FULL))
                .isEqualTo("select")
                .doesNotContain("secret_hint");
    }

    @Test
    void masksIdentifiedByDoubleQuotedPasswordsWhileKeepingQuotedColumnNames() {
        assertThat(OracleQueryText.sanitize("alter user scott identified by \"TigerSecret99\"", FULL))
                .isEqualTo("alter user scott identified by ?");

        assertThat(OracleQueryText.sanitize("select \"firstName\", emp# from \"OrderItems\" where id = 42", MASKED))
                .isEqualTo("select \"firstName\", emp# from \"OrderItems\" where id = ?");
    }

    @Test
    void foldsInListsStripsCommentsAndWithholdsTextInMetadataOnlyMode() {
        String sql = "/* comment */ select id from orders -- trailing\nwhere id in (10, 20, 30) and active = true";
        assertThat(OracleQueryText.sanitize(sql, MASKED))
                .isEqualTo("select id from orders where id in (?) and active = ?");
        assertThat(OracleQueryText.sanitize(sql, METADATA_ONLY)).isNull();
    }
}
