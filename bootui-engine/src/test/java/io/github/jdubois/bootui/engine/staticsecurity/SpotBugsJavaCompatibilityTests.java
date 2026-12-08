package io.github.jdubois.bootui.engine.staticsecurity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class SpotBugsJavaCompatibilityTests {

    @Test
    void plugin_4_9_3_0_cannot_read_java_25_while_4_9_3_2_and_4_8_6_7_read_java_25() {
        Optional<SpotBugsJavaCompatibility.Result> r = SpotBugsJavaCompatibility.evaluate("4.9.3.0", 25);
        assertThat(r).isPresent();
        assertThat(r.get().declaredPlugin()).isEqualTo("4.9.3.0");
        assertThat(r.get().recommendedMinimum()).isEqualTo("4.9.4.0");

        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.3.1", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.3.2", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.7", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.8", 25)).isEmpty();
    }

    @Test
    void plugin_4_9_4_0_and_4_10_5_0_read_java_25() {
        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.4.0", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.10.5.0", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.assess("4.10.5.0", 25).state())
                .isEqualTo(SpotBugsJavaCompatibility.AssessmentState.COMPATIBLE);
    }

    @Test
    void plugin_4_8_6_4_cannot_read_java_24_while_4_8_6_5_reads_java_24() {
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.0", 24)).isPresent();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.4", 24)).isPresent();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.4", 24).get().recommendedMinimum())
                .isEqualTo("4.9.0.0");
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.5", 24)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.6", 24)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.6", 25)).isPresent();
    }

    @Test
    void java_23_and_below_is_compatible_from_4_8_4_0_and_never_warns_below() {
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.0", 23)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.0.0.0", 17)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.assess("4.8.6.0", 23).state())
                .isEqualTo(SpotBugsJavaCompatibility.AssessmentState.COMPATIBLE);
        assertThat(SpotBugsJavaCompatibility.assess("4.8.3.0", 23).state())
                .isEqualTo(SpotBugsJavaCompatibility.AssessmentState.UNKNOWN);
    }

    @Test
    void java_26_and_above_flags_versions_below_asm_9_9_and_leaves_27_unknown_above_4_9_7_0() {
        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.4.0", 26)).isPresent();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.7.0", 26)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.8", 26)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.4.0", 27)).isPresent();
        assertThat(SpotBugsJavaCompatibility.assess("4.9.7.0", 27).state())
                .isEqualTo(SpotBugsJavaCompatibility.AssessmentState.UNKNOWN);
    }

    @Test
    void unparseable_or_property_version_or_unknown_java_release_is_skipped() {
        assertThat(SpotBugsJavaCompatibility.evaluate("${spotbugs.version}", 25))
                .isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("latest.release", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.4-SNAPSHOT", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.9.3.0-SNAPSHOT", 25)).isEmpty();
        assertThat(SpotBugsJavaCompatibility.evaluate("4.8.6.0", 0)).isEmpty();
    }
}
