package io.github.jdubois.bootui.engine.build;

import java.util.LinkedHashMap;
import java.util.Map;

/** Fixed, reviewed text only. No repository value is interpolated into a command, snippet or URL. */
enum MavenDoctorRules implements BuildRule {
    WRAPPER_001(
            "Wrapper",
            "MEDIUM",
            "Wrapper has no distribution",
            "A wrapper script cannot reliably bootstrap Maven without its distribution URL.",
            "Regenerate the wrapper with a Maven version approved for the project. Review the generated files.",
            "mvn wrapper:wrapper -Dmaven=3.10.3",
            "tools/wrapper/"),
    WRAPPER_002(
            "Wrapper",
            "MEDIUM",
            "Unverified Maven distribution",
            "The wrapper has no valid SHA-256 pin for its Maven distribution.",
            "Compare the archive with the publisher's signature or digest first. Put the lowercase digest after distributionSha256Sum= in .mvn/wrapper/maven-wrapper.properties.",
            "shasum -a 256 apache-maven-*-bin.zip",
            "tools/wrapper/"),
    WRAPPER_003(
            "Wrapper",
            "LOW",
            "Unverified wrapper JAR",
            "The wrapper uses a bootstrap JAR without a valid wrapperSha256Sum. The only-script distribution needs no JAR.",
            "Verify the original wrapper JAR against a trusted source before pinning its digest. Do not trust an unverified local file.",
            "shasum -a 256 .mvn/wrapper/maven-wrapper.jar",
            "tools/wrapper/"),
    WRAPPER_004(
            "Wrapper",
            "HIGH",
            "Insecure wrapper transport",
            "An HTTP download or a URL containing credentials is configured for bootstrap.",
            "Use an authenticated HTTPS mirror and supply credentials outside version control. Update the checksum separately.",
            "mvn wrapper:wrapper -Dmaven=3.10.3 -Dtype=only-script",
            "tools/wrapper/"),
    CONFIG_001(
            "Maven options",
            "HIGH",
            "Multiple Maven options on one line",
            "Maven 3.9 and later read each line of .mvn/maven.config as one argument. Combined options can prevent startup.",
            "Split the options onto separate lines. Keep a property and its value together, including spaces in paths.",
            "-B\n-ntp",
            "configure.html"),
    CONFIG_002(
            "Maven options",
            "HIGH",
            "JVM configuration contains a Maven 4 comment",
            "Maven 3 launch scripts pass comment lines from .mvn/jvm.config to Java instead of ignoring them.",
            "Move comments out of jvm.config while using Maven 3. Confirm the wrapper starts before building.",
            "./mvnw --version",
            "configure.html"),
    TEST_001(
            "Verification",
            "HIGH",
            "Failures do not fail the build",
            "Fail-never or testFailureIgnore can make a broken build look successful to CI.",
            "Remove the persistent bypass. Use fail-at-end to finish independent modules and still return a failing status.",
            "./mvnw -fae -Dmaven.test.failure.ignore=false verify",
            "guides/mini/guide-multiple-modules.html"),
    TEST_002(
            "Verification",
            "MEDIUM",
            "Test execution disabled by default",
            "A persistent property or plugin setting can skip tests or their compilation.",
            "Remove the permanent skip. Check both test reports: since Failsafe 3.6.0, -DskipTests alone skips Surefire, not Failsafe. Explicit plugin configuration can still override command-line properties.",
            "./mvnw -Dmaven.test.skip=false -Dmaven.test.skip.exec=false -DskipTests=false -DskipITs=false verify",
            "surefire/maven-surefire-plugin/examples/skipping-tests.html"),
    TEST_003(
            "Verification",
            "HIGH",
            "Failsafe has no verification goal",
            "Failsafe defers reporting integration test failures until verify. A binding to integration-test alone is not a gate.",
            "In the Failsafe execution bind both goals to their default phases, then invoke verify.",
            "<goals>\n  <goal>integration-test</goal>\n  <goal>verify</goal>\n</goals>",
            "surefire/maven-failsafe-plugin/"),
    TEST_004(
            "Verification",
            "HIGH",
            "Test JVM settings conflict with in-process execution",
            "With forkCount=0, argLine cannot configure a test JVM. In a parallel reactor, in-process tests can also race on system properties.",
            "Use at least one fork or remove the fork-only arguments. Older plugins can ignore them; Surefire and Failsafe 3.7+ reject nonempty JVM arguments when running tests without a fork.",
            "<configuration>\n  <forkCount>1</forkCount>\n</configuration>",
            "surefire/maven-surefire-plugin/examples/fork-options-and-parallel-execution.html"),
    TEST_005(
            "Test performance",
            "INFO",
            "Benchmark test JVM reuse",
            "With reuseForks=false, each test class pays JVM startup and framework initialization costs.",
            "Compare timings with one reused fork. Keep separate JVMs for suites requiring process isolation.",
            "<configuration>\n  <forkCount>1</forkCount>\n  <reuseForks>true</reuseForks>\n</configuration>",
            "surefire/maven-surefire-plugin/examples/fork-options-and-parallel-execution.html"),
    TEST_006(
            "Test performance",
            "INFO",
            "Balance reactor threads and test forks",
            "Both Maven reactor threads and test forks scale with CPU count. Concurrent modules can multiply forked JVMs.",
            "Measure a representative build with a fixed fork count before adding more workers. Check heap and database limits too.",
            "<configuration>\n  <forkCount>1</forkCount>\n  <reuseForks>true</reuseForks>\n</configuration>",
            "surefire/maven-surefire-plugin/examples/fork-options-and-parallel-execution.html"),
    TEST_007(
            "Verification",
            "MEDIUM",
            "Source suffix in compiled test selector",
            "A Kotlin or Groovy source suffix in a test include does not select compiled classes.",
            "Use compiled class patterns matching your test names. Keep failIfNoTests for executions that require tests.",
            "<includes>\n  <include>**/*Test.class</include>\n</includes>",
            "surefire/maven-surefire-plugin/examples/inclusion-exclusion.html"),
    TEST_008(
            "Verification",
            "MEDIUM",
            "Default build stops before Failsafe verification",
            "The default goal ends at integration-test. Failsafe reports test failures during verify, so a plain Maven invocation can miss them.",
            "End the default build at verify. Keep any earlier goals that the build needs.",
            "<defaultGoal>verify</defaultGoal>",
            "guides/introduction/introduction-to-the-lifecycle.html"),
    TEST_009(
            "Verification",
            "MEDIUM",
            "Failsafe configuration has no lifecycle binding",
            "Configuring Failsafe does not run it during verify. Unlike Surefire, it has no default binding for a JAR.",
            "If verify should run integration tests, bind both goals. Check whether CI invokes Failsafe directly before changing the build.",
            "<executions>\n  <execution>\n    <goals>\n      <goal>integration-test</goal>\n      <goal>verify</goal>\n    </goals>\n  </execution>\n</executions>",
            "surefire/maven-failsafe-plugin/usage.html"),
    MODEL_001(
            "Reproducibility",
            "HIGH",
            "Duplicate dependency coordinate",
            "A dependency list declares the same group, artifact, type and classifier twice. Newer Maven versions reject this model.",
            "Consolidate duplicate declarations, preserving exclusions and intended scope. Verify the resulting dependency graph.",
            "./mvnw dependency:tree",
            "enforcer/enforcer-rules/banDuplicatePomDependencyVersions.html"),
    MODEL_002(
            "Reproducibility",
            "MEDIUM",
            "Floating dependency or plugin version",
            "LATEST, RELEASE and version ranges can resolve differently without a source change.",
            "Replace the selector with a tested fixed version. An exact bracketed version is not a range. Check the effective result.",
            "./mvnw help:effective-pom -Dverbose",
            "enforcer/enforcer-rules/banDynamicVersions.html"),
    MODEL_003(
            "Reproducibility",
            "MEDIUM",
            "Plugin version left to metadata",
            "A non-default build plugin lacks a declared or locally managed version.",
            "Check inheritance first. Pin a tested plugin version under build/pluginManagement in the parent or directly on the plugin.",
            "./mvnw help:effective-pom -Dverbose",
            "enforcer/enforcer-rules/requirePluginVersions.html"),
    MODEL_005(
            "Reproducibility",
            "LOW",
            "Wall-clock archive timestamp",
            "The build timestamp changes on every invocation and makes otherwise identical archives differ.",
            "Remove the dynamic override on Maven 3.10+ or Maven 4 beta 5 and later, or set a fixed ISO-8601 timestamp on older versions.",
            "<properties>\n  <project.build.outputTimestamp>2024-01-01T00:00:00Z</project.build.outputTimestamp>\n</properties>",
            "guides/mini/guide-reproducible-builds.html"),
    MODEL_006(
            "Reproducibility",
            "MEDIUM",
            "Machine-specific system dependency",
            "A system-scoped dependency bypasses Maven repository resolution and may be absent on another machine.",
            "Publish the dependency to your approved repository and reference it normally. Verify the resulting compile classpath.",
            "./mvnw dependency:tree -Dscope=compile",
            "guides/introduction/introduction-to-dependency-mechanism.html"),
    MODEL_007(
            "Compiler",
            "MEDIUM",
            "Incremental compilation can leave stale callers",
            "With compiler plugin 3.x, disabling incremental compilation can leave dependent classes compiled against removed methods.",
            "Remove the false override. Clean once to discard stale classes, then compare incremental and clean builds.",
            "./mvnw clean verify",
            "plugins/maven-compiler-plugin/compile-mojo.html"),
    MODEL_008(
            "Maven model",
            "HIGH",
            "Duplicate plugin declaration",
            "A plugin appears twice in the same plugins list. Maven 3.10 and Maven 4 reject duplicate declarations.",
            "Merge configuration and executions under one plugin. Keep pluginManagement separate from the active plugins list.",
            "./mvnw validate",
            "guides/introduction/introduction-to-the-lifecycle.html"),
    MODEL_009(
            "Maven model",
            "HIGH",
            "Duplicate plugin execution ID",
            "Each execution in a single plugin declaration needs a unique ID. An omitted ID defaults to default.",
            "Give separate executions distinct IDs, or combine goals that share the same configuration. Preserve IDs used to override inherited executions.",
            "./mvnw validate",
            "guides/mini/guide-configuring-plugins.html"),
    REACTOR_001(
            "Reactor",
            "INFO",
            "Build only the affected modules",
            "Verify one module and its dependencies instead of the whole reactor.",
            "Run from the root and replace :your-module with the changed artifact ID. Add -amd to include downstream consumers. Use install when a separate build needs the artifacts.",
            "./mvnw -pl :your-module -am verify",
            "guides/mini/guide-multiple-modules.html"),
    REACTOR_002(
            "Worktrees",
            "INFO",
            "Check local artifact isolation",
            "Installing the same module version in two worktrees can overwrite local artifacts. Resolver split mode alone still shares the default installed prefix.",
            "Check external settings first. From the checkout root, use a private absolute repository for install and all consumers, or a unique Resolver local prefix per worktree. Keep .m2/ and machine-specific .mvn/maven.config paths out of Git.",
            "./mvnw -Dmaven.repo.local=\"$PWD/.m2\" install",
            "resolver/local-repository.html"),
    REACTOR_003(
            "Worktrees",
            "MEDIUM",
            "Relative local Maven repository",
            "A relative repository path can point at different locations in submodules and forked builds.",
            "Set an absolute local repository from the root and pass the same value to every fork. Do not commit machine-specific paths.",
            "./mvnw -Dmaven.repo.local=\"$PWD/.m2\" verify",
            "resolver/local-repository.html"),
    REACTOR_004(
            "Worktrees",
            "MEDIUM",
            "Global Maven repository in a worktree",
            "The usual ~/.m2/repository can contain modules installed by other checkouts. Even a read-only fallback can supply a stale SNAPSHOT.",
            "Use a private writable repository. Remove the global repository from the chain. If you share downloads, use a separate fallback containing only third-party releases, never your own installed modules.",
            "./mvnw -Dmaven.repo.local=\"$PWD/.m2\" -Dmaven.repo.local.head= -Dmaven.repo.local.tail= install",
            "resolver/local-repository.html"),
    REACTOR_005(
            "Worktrees",
            "MEDIUM",
            "Writable and fallback repositories overlap",
            "A shared fallback inside the writable repository, or vice versa, defeats the separation between installed modules and shared downloads.",
            "Remove the overlapping entry. Use disjoint absolute paths and populate the fallback with third-party releases only.",
            "./mvnw -Dmaven.repo.local=\"$PWD/.m2\" -Dmaven.repo.local.head= -Dmaven.repo.local.tail= install",
            "resolver/local-repository.html"),
    REPOSITORY_001(
            "Repositories",
            "INFO",
            "Check how CI downloads Maven core extensions",
            "Maven loads extensions from .mvn/extensions.xml before it reads the project POM.",
            "If CI fails during startup, restore the dependency cache before starting Maven. Check that CI uses your approved repository settings. A mirror redirects requests; it does not provide automatic failover. To reproduce startup in a trusted checkout, substitute your CI settings file below.",
            "./mvnw --settings path/to/ci-settings.xml validate",
            "guides/mini/guide-mirror-settings.html"),
    SPEED_001(
            "Performance",
            "INFO",
            "Forced updates on every build",
            "The project forces Maven to recheck artifacts or metadata on every invocation.",
            "Remove the forced update from .mvn/maven.config. Request a refresh with -U only when needed.",
            "./mvnw verify",
            "ref/current/maven-embedder/cli.html"),
    SPEED_003(
            "Performance",
            "INFO",
            "Benchmark Maven Daemon (mvnd)",
            "Reuse a warm JVM between local builds.",
            "Check the Maven and JDK versions first. If they differ, the comparison cannot isolate daemon startup. Repeat both commands with warm dependencies, the same repository and one worker. Compare elapsed time, not just Maven's reported build time.",
            "./mvnw --version\nmvnd --version\ntime ./mvnw -T1 -b singlethreaded -Dmaven.build.cache.enabled=false verify\ntime mvnd -T1 -b singlethreaded -Dmaven.build.cache.enabled=false verify",
            "tools/mvnd.html"),
    SPEED_004(
            "Performance",
            "INFO",
            "Compare one and two reactor workers",
            "Independent modules can build concurrently. More workers also increase memory use and test concurrency.",
            "Try two workers locally, not a permanent -T setting. Check plugin thread safety, shared files and test ports. Alternate runs on the same JDK with warm dependencies. Compare elapsed time and test counts.",
            "bootui maven observe -- ./mvnw -Dmaven.build.cache.enabled=false -T1 clean verify\nbootui maven observe -- ./mvnw -Dmaven.build.cache.enabled=false -T2 clean verify",
            "surefire/maven-surefire-plugin/examples/fork-options-and-parallel-execution.html"),
    CACHE_001(
            "Build cache",
            "HIGH",
            "Cached tests can bypass verification",
            "A skipped test build may be restored for a later verification without running the required tests.",
            "Merge these plugins into executionControl/runAlways in .mvn/maven-build-cache-config.xml. Verify that test classes are restored and tests actually run. Alternatively reconcile skip and failure flags per goal.",
            "<runAlways>\n  <plugins>\n    <plugin artifactId=\"maven-surefire-plugin\"/>\n    <plugin artifactId=\"maven-failsafe-plugin\"/>\n  </plugins>\n</runAlways>",
            "extensions/maven-build-cache-extension/how-to.html"),
    CACHE_002(
            "Build cache",
            "MEDIUM",
            "A cache hit may omit installation",
            "Restoring module outputs does not populate a fresh local repository for a separate consumer.",
            "If other processes use the installed artifacts, merge this plugin under executionControl/runAlways/plugins. Recheck from an empty local repository.",
            "<plugin artifactId=\"maven-install-plugin\"/>",
            "extensions/maven-build-cache-extension/how-to.html"),
    CACHE_003(
            "Build cache",
            "HIGH",
            "Remote cache writes enabled by default",
            "Project-wide remote writes can allow unverified developer outputs to be reused elsewhere.",
            "Keep remote writes off by default. Grant server-side write access only to a trusted, verified CI publisher.",
            "-Dmaven.build.cache.remote.save.enabled=false",
            "extensions/maven-build-cache-extension/remote-cache.html"),
    CACHE_004(
            "Build cache",
            "MEDIUM",
            "Cache key ignores test JVM options",
            "Excluding argLine from the effective POM can reuse outputs across different test JVM or instrumentation settings.",
            "Review the exclusion. Compare with a clean cache-disabled run before reusing outputs across JDKs or agents.",
            "./mvnw -Dmaven.build.cache.enabled=false clean verify",
            "extensions/maven-build-cache-extension/how-to.html"),
    CACHE_005(
            "Build cache",
            "INFO",
            "Try the Apache Maven Build Cache Extension",
            "Reuse outputs of unchanged modules across builds.",
            "Use Maven 3.9+ or Maven 4 in a disposable checkout. Add the disabled configuration and the JVM option first, then merge the extension entry. Compare uncached, forced rebuild and warm runs in Maven Dashboard. Check test counts, generated files and installed artifacts. Change one input and verify affected modules rebuild. Keep CI cache-free until results match.",
            """
            <!-- .mvn/maven-build-cache-config.xml -->
            <cache xmlns="http://maven.apache.org/BUILD-CACHE-CONFIG/1.4.0">
              <configuration>
                <enabled>false</enabled>
                <remote enabled="false" saveToRemote="false"/>
                <attachedOutputs>
                  <dirNames>
                    <dirName>classes</dirName>
                    <dirName>test-classes</dirName>
                  </dirNames>
                </attachedOutputs>
              </configuration>
              <executionControl>
                <runAlways>
                  <plugins>
                    <plugin artifactId="maven-surefire-plugin"/>
                    <plugin artifactId="maven-failsafe-plugin"/>
                    <plugin artifactId="maven-install-plugin"/>
                  </plugins>
                  <goalsLists>
                    <goalsList groupId="org.springframework.boot" artifactId="spring-boot-maven-plugin">
                      <goals><goal>run</goal><goal>test-run</goal></goals>
                    </goalsList>
                    <goalsList artifactId="quarkus-maven-plugin">
                      <goals><goal>dev</goal></goals>
                    </goalsList>
                  </goalsLists>
                </runAlways>
                <reconcile>
                  <plugins>
                    <plugin artifactId="maven-compiler-plugin" goal="testCompile">
                      <reconciles>
                        <reconcile propertyName="skip" skipValue="true"/>
                      </reconciles>
                    </plugin>
                    <plugin artifactId="maven-resources-plugin" goal="testResources">
                      <reconciles>
                        <reconcile propertyName="skip" skipValue="true"/>
                      </reconciles>
                    </plugin>
                  </plugins>
                </reconcile>
              </executionControl>
            </cache>""",
            "extensions/maven-build-cache-extension/"),
    CACHE_006(
            "Build cache",
            "HIGH",
            "Forced test runs may have no compiled classes",
            "On a clean cache hit Maven can skip compilation. Forcing the test plugin alone can leave it with no tests to run.",
            "Merge the output directories under configuration/attachedOutputs. Compare test counts on a clean cache hit. Do not populate the cache with maven.test.skip=true unless test compilation is reconciled.",
            "<attachedOutputs>\n  <dirNames>\n    <dirName>classes</dirName>\n    <dirName>test-classes</dirName>\n  </dirNames>\n</attachedOutputs>",
            "extensions/maven-build-cache-extension/how-to.html"),
    CACHE_007(
            "Build cache",
            "INFO",
            "Measure what a local cache hit saves",
            "Compare a full rebuild with a repeat that can restore unchanged modules.",
            "The first run bypasses reads but can save outputs. The second can reuse them. Check for local hits in Maven Dashboard, compare test counts and confirm that changed inputs cause misses. Use -Dmaven.build.cache.skipSave=true when skipping test compilation.",
            "bootui maven observe -- ./mvnw -Dmaven.build.cache.remote.enabled=false -Dmaven.build.cache.skipCache=true clean verify\nbootui maven observe -- ./mvnw -Dmaven.build.cache.remote.enabled=false clean verify",
            "extensions/maven-build-cache-extension/parameters.html"),
    CACHE_008(
            "Build cache",
            "HIGH",
            "Skipped test compilation can populate the build cache",
            "A build with maven.test.skip=true can save outputs without test classes. A later cache hit can report no tests even if Surefire always runs.",
            "Remove the persistent skip. For intentional packaging without test compilation, prevent cache writes or reconcile the skip parameter for compiler:testCompile and resources:testResources. Rebuild with a fresh cache and check test counts.",
            "./mvnw -Dmaven.test.skip=true -Dmaven.build.cache.skipSave=true package",
            "extensions/maven-build-cache-extension/parameters.html"),
    CACHE_009(
            "Build cache",
            "HIGH",
            "A cache hit can skip application startup",
            "The Apache Maven Build Cache Extension can treat spring-boot:run or quarkus:dev as a completed build phase. Restoring artifacts does not start an application.",
            "Add this option to .mvn/maven.config to disable direct-goal caching, or force the launch goal under executionControl/runAlways/goalsLists. Leave lifecycle caching enabled. bootui run already passes this option.",
            "-Dmaven.build.cache.cacheSingleGoal=false",
            "extensions/maven-build-cache-extension/usage.html");

    final String category;
    final String severity;
    final String title;
    final String description;
    final String recommendation;
    final String snippet;
    final String url;

    MavenDoctorRules(
            String category,
            String severity,
            String title,
            String description,
            String recommendation,
            String snippet,
            String source) {
        this.category = category;
        this.severity = severity;
        this.title = title;
        this.description = description;
        this.recommendation = recommendation;
        this.snippet = snippet;
        this.url = "https://maven.apache.org/" + source;
    }

    public String title() {
        return title;
    }

    public String category() {
        return category;
    }

    public String severity() {
        return severity;
    }

    public String description() {
        return description;
    }

    public String recommendation() {
        return recommendation;
    }

    public String url() {
        return url;
    }

    public String snippet(boolean wrapper) {
        return command(snippet, wrapper);
    }

    public String id() {
        return "BUILD-" + name().replace('_', '-');
    }

    public boolean tip() {
        return switch (this) {
            case REACTOR_001, REPOSITORY_001, TEST_005, TEST_006, SPEED_003, SPEED_004, CACHE_005, CACHE_007 -> true;
            default -> false;
        };
    }

    public Map<String, String> followUpSnippets(boolean wrapper) {
        if (this != CACHE_005) return Map.of();
        var snippets = new LinkedHashMap<String, String>();
        snippets.put(".mvn/jvm.config", "-Dmaven.build.cache.cacheSingleGoal=false");
        snippets.put(".mvn/extensions.xml", """
                <extensions>
                  <extension>
                    <groupId>org.apache.maven.extensions</groupId>
                    <artifactId>maven-build-cache-extension</artifactId>
                    <version>1.3.0</version>
                  </extension>
                </extensions>""");
        snippets.put("Compare three local builds", command("""
                bootui maven observe -- ./mvnw -Dmaven.build.cache.enabled=false clean verify
                bootui maven observe -- ./mvnw -Dmaven.build.cache.enabled=true -Dmaven.build.cache.skipCache=true clean verify
                bootui maven observe -- ./mvnw -Dmaven.build.cache.enabled=true clean verify""", wrapper));
        return snippets;
    }

    static String command(String snippet, boolean wrapper) {
        return wrapper ? snippet : snippet.replace("./mvnw ", "mvn ");
    }
}
