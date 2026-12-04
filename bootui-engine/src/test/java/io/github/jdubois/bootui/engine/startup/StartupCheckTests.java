package io.github.jdubois.bootui.engine.startup;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.StartupCheckReport;
import io.github.jdubois.bootui.core.dto.StartupFindingDto;
import java.io.File;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class StartupCheckTests {

    private static final String LAUNCHED_LOADER = "org.springframework.boot.loader.launch.LaunchedClassLoader";
    private static final String APP_LOADER = "jdk.internal.loader.ClassLoaders$AppClassLoader";

    @Test
    void nativeImageIsNotApplicableAndHasNoSignalsOrFindings() {
        StartupCheckReport report = StartupCheck.evaluate(
                new JvmLaunchFacts(true, 25, null, null, null, null, null, null, null, null, null, 0, 0, 0, 0),
                StartupCheckContext.unknown());

        assertThat(report.applicable()).isFalse();
        assertThat(report.notApplicableReason()).contains("native image");
        assertThat(report.signals()).isNull();
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void nestedJarLaunchOnJdk25ReportsTheLoaderFirstAndOrdersTheAotCacheAfterIt() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(25, "/srv/app.jar --server.port=0", List.of("-Xmx512m"), "mixed mode, sharing", 4, LAUNCHED_LOADER),
                new StartupCheckContext(false, false, null, 4200L));

        assertThat(report.applicable()).isTrue();
        assertThat(report.signals().launchKind()).isEqualTo("JAR");
        assertThat(report.signals().nestedJarClassLoader()).isTrue();
        assertThat(report.signals().startupDurationMs()).isEqualTo(4200L);
        assertThat(ids(report)).containsExactly("STARTUP-NESTED-JAR", "STARTUP-AOT-AVAILABLE");
        assertThat(report.findings().get(0).severity()).isEqualTo("MEDIUM");
        assertThat(report.findings().get(1).suggestion()).contains("STARTUP-NESTED-JAR");
        assertThat(report.findings())
                .allSatisfy(finding -> assertThat(finding.verification()).isNotBlank());
    }

    @Test
    void requestedCacheWithoutSharingIsRejectedAndNeverEchoesTheArgumentValues() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(
                        25,
                        "com.example.App",
                        List.of("-XX:AOTCache=/secret/path/app.aot", "-javaagent:/opt/tools/bootui-agent-2.0.0.jar"),
                        "mixed mode",
                        4,
                        APP_LOADER),
                StartupCheckContext.unknown());

        assertThat(report.signals().launchKind()).isEqualTo("MAIN_CLASS");
        assertThat(report.signals().aotCacheRequested()).isTrue();
        assertThat(report.signals().sharedArchiveMapped()).isFalse();
        assertThat(report.signals().bootUiAgentAttached()).isTrue();
        assertThat(ids(report)).containsExactly("STARTUP-AOT-REJECTED", "STARTUP-MEASURE-WITH-AGENT");
        assertThat(report.toString()).doesNotContain("/secret/path", "/opt/tools", "com.example.App");
    }

    @Test
    void mappedCacheProducesNoArchiveFinding() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(25, "app.war", List.of("-XX:SharedArchiveFile=app.jsa"), "mixed mode, sharing", 4, APP_LOADER),
                StartupCheckContext.unknown());

        assertThat(report.signals().launchKind()).isEqualTo("JAR");
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void extractedLauncherLayoutIsNotANestedJarLaunch() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(
                        25,
                        "org.springframework.boot.loader.launch.JarLauncher",
                        ".",
                        List.of("-XX:AOTCache=/app/app.aot"),
                        "mixed mode, sharing",
                        4,
                        LAUNCHED_LOADER),
                StartupCheckContext.unknown());

        assertThat(report.signals().nestedJarClassLoader()).isFalse();
        assertThat(report.findings()).isEmpty();
    }

    @Test
    void fatJarOnTheClassPathStartedThroughJarLauncherIsANestedJarLaunch() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(
                        25,
                        "org.springframework.boot.loader.launch.JarLauncher",
                        "/opt/app/lib/service.jar" + File.pathSeparator + "/opt/app/jdbc/driver.jar",
                        List.of("-Xmx512m"),
                        "mixed mode, sharing",
                        4,
                        LAUNCHED_LOADER),
                StartupCheckContext.unknown());

        assertThat(report.signals().launchKind()).isEqualTo("MAIN_CLASS");
        assertThat(report.signals().nestedJarClassLoader()).isTrue();
        assertThat(ids(report)).contains("STARTUP-NESTED-JAR");
        assertThat(report.toString()).doesNotContain("/opt/app");
    }

    @Test
    void autoCreatedArchiveThatIsNotMappedYetIsNotReportedAsRejected() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(
                        21,
                        "app.jar",
                        List.of("-XX:+AutoCreateSharedArchive", "-XX:SharedArchiveFile=app.jsa"),
                        "mixed mode",
                        4,
                        APP_LOADER),
                StartupCheckContext.unknown());

        assertThat(report.signals().aotCacheRequested()).isTrue();
        assertThat(ids(report)).doesNotContain("STARTUP-AOT-REJECTED");
    }

    @Test
    void olderJdkSuggestsApplicationCdsInsteadOfAnAotCache() {
        StartupCheckReport report =
                StartupCheck.evaluate(jvm(21, null, List.of(), "mixed mode, sharing", 1, APP_LOADER), null);

        assertThat(report.signals().launchKind()).isEqualTo("UNKNOWN");
        assertThat(ids(report)).containsExactly("STARTUP-CDS-AVAILABLE", "STARTUP-SINGLE-CPU");
    }

    @Test
    void frameworkFactsDriveTheLazyAndTldRulesOnlyWhenKnown() {
        JvmLaunchFacts jvm = jvm(25, "app.jar", List.of("-XX:AOTCache=app.aot"), "sharing", 4, APP_LOADER);

        assertThat(ids(StartupCheck.evaluate(jvm, new StartupCheckContext(true, true, null, null))))
                .containsExactly("STARTUP-LAZY-GLOBAL", "STARTUP-TLD-SCAN");
        assertThat(ids(StartupCheck.evaluate(jvm, new StartupCheckContext(false, true, true, null))))
                .isEmpty();
        assertThat(ids(StartupCheck.evaluate(jvm, StartupCheckContext.unknown())))
                .isEmpty();
    }

    @Test
    void jarLaunchedFromAPathWithSpacesIsStillAJarLaunch() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(25, "/opt/my app/app.jar", "/opt/my app/app.jar", List.of(), "mixed mode, sharing", 4, APP_LOADER),
                StartupCheckContext.unknown());

        assertThat(report.signals().launchKind()).isEqualTo("JAR");
    }

    @Test
    void fatJarAfterAConfigDirectoryIsStillANestedJarLaunch() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(
                        25,
                        "org.springframework.boot.loader.launch.JarLauncher",
                        "/opt/app/config" + File.pathSeparator + "/opt/app/app.jar",
                        "file:/opt/app/app.jar",
                        List.of(),
                        "mixed mode, sharing",
                        "OpenJDK 64-Bit Server VM",
                        LAUNCHED_LOADER),
                StartupCheckContext.unknown());

        assertThat(report.signals().nestedJarClassLoader()).isTrue();
    }

    @Test
    void aTrainingRunIsNotToldToRecordTheArchiveItIsRecording() {
        for (List<String> training : List.of(
                List.of("-XX:AOTCacheOutput=app.aot"),
                List.of("-XX:AOTMode=record", "-XX:AOTConfiguration=app.aotconf"),
                List.of("-XX:ArchiveClassesAtExit=app.jsa"))) {
            assertThat(ids(StartupCheck.evaluate(
                            jvm(25, "app.jar", training, "mixed mode", 4, APP_LOADER), StartupCheckContext.unknown())))
                    .as("training with %s", training)
                    .doesNotContain("STARTUP-AOT-AVAILABLE", "STARTUP-CDS-AVAILABLE", "STARTUP-AOT-REJECTED");
        }
    }

    @Test
    void sharingTurnedOffIsNotReportedAsARejectedArchive() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(25, "app.jar", List.of("-XX:AOTCache=app.aot", "-Xshare:off"), "mixed mode", 4, APP_LOADER),
                StartupCheckContext.unknown());

        assertThat(ids(report)).doesNotContain("STARTUP-AOT-REJECTED");
    }

    @Test
    void openJ9GetsNoHotSpotArchiveAdvice() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(
                        25,
                        "app.jar",
                        "app.jar",
                        "app.jar",
                        List.of(),
                        "JRE 25 Linux amd64-64-Bit",
                        "Eclipse OpenJ9 VM",
                        APP_LOADER),
                StartupCheckContext.unknown());

        assertThat(ids(report))
                .doesNotContain("STARTUP-AOT-AVAILABLE", "STARTUP-CDS-AVAILABLE", "STARTUP-AOT-REJECTED");
    }

    @Test
    void cdsAdviceSaysTheDefaultArchiveHidesARejectedApplicationArchive() {
        StartupCheckReport report =
                StartupCheck.evaluate(jvm(21, "app.jar", List.of(), "mixed mode, sharing", 4, APP_LOADER), null);

        assertThat(report.findings())
                .filteredOn(finding -> finding.id().equals("STARTUP-CDS-AVAILABLE"))
                .singleElement()
                .satisfies(finding -> assertThat(finding.verification()).contains("-Xlog:cds"));
    }

    @Test
    void tldAdviceNamesTheCurrentAndThePreviousTomcatProperty() {
        StartupCheckReport report = StartupCheck.evaluate(
                jvm(25, "app.jar", List.of("-XX:AOTCache=app.aot"), "sharing", 4, APP_LOADER),
                new StartupCheckContext(false, true, false, null));

        assertThat(report.findings())
                .filteredOn(finding -> finding.id().equals("STARTUP-TLD-SCAN"))
                .singleElement()
                .satisfies(finding -> assertThat(finding.suggestion())
                        .contains("server.tomcat.servlet.additional-tld-skip-patterns")
                        .contains("server.tomcat.additional-tld-skip-patterns before Spring Boot 4.2"));
    }

    @Test
    void reportsTheRunningJvm() {
        StartupCheckReport report = StartupCheck.report(StartupCheckContext.unknown());

        assertThat(report.applicable()).isTrue();
        assertThat(report.signals().jdkFeatureVersion())
                .isEqualTo(Runtime.version().feature());
        assertThat(report.signals().availableProcessors()).isPositive();
        assertThat(report.signals().garbageCollectors()).isNotEmpty();
        assertThat(report.signals().uptimeMs()).isPositive();
    }

    private static JvmLaunchFacts jvm(
            int feature, String command, List<String> arguments, String vmInfo, int processors, String loader) {
        String classPath = command == null ? null : command.strip().split("\\s+", 2)[0];
        return jvm(feature, command, classPath, arguments, vmInfo, processors, loader);
    }

    private static JvmLaunchFacts jvm(
            int feature,
            String command,
            String classPath,
            List<String> arguments,
            String vmInfo,
            int processors,
            String loader) {
        String launcher = classPath == null ? null : classPath.split(Pattern.quote(File.pathSeparator), 2)[0];
        return jvm(
                feature,
                command,
                classPath,
                launcher,
                arguments,
                vmInfo,
                "OpenJDK 64-Bit Server VM",
                processors,
                loader);
    }

    private static JvmLaunchFacts jvm(
            int feature,
            String command,
            String classPath,
            String launcherLocation,
            List<String> arguments,
            String vmInfo,
            String vmName,
            String loader) {
        return jvm(feature, command, classPath, launcherLocation, arguments, vmInfo, vmName, 4, loader);
    }

    private static JvmLaunchFacts jvm(
            int feature,
            String command,
            String classPath,
            String launcherLocation,
            List<String> arguments,
            String vmInfo,
            String vmName,
            int processors,
            String loader) {
        return new JvmLaunchFacts(
                false,
                feature,
                "Test Vendor",
                vmName,
                command,
                classPath,
                launcherLocation,
                arguments,
                vmInfo,
                List.of(loader, "jdk.internal.loader.ClassLoaders$PlatformClassLoader"),
                List.of("G1 Young Generation"),
                processors,
                512L * 1024 * 1024,
                1_000L,
                2_000L);
    }

    private static List<String> ids(StartupCheckReport report) {
        return report.findings().stream().map(StartupFindingDto::id).toList();
    }
}
