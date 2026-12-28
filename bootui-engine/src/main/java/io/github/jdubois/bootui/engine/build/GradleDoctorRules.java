package io.github.jdubois.bootui.engine.build;

/** Fixed advice shared with the offline CLI. Only the launcher varies, never the command arguments. */
enum GradleDoctorRules implements BuildRule {
    WRAPPER_001(
            "Wrapper",
            "MEDIUM",
            "Wrapper cannot bootstrap Gradle",
            "The wrapper needs its JAR, gradle-wrapper.properties and a distributionUrl.",
            "Restore the complete wrapper from a trusted revision or regenerate it with an approved Gradle installation. Commit the JAR too. Verify the files before testing startup.",
            "./gradlew --version",
            "gradle_wrapper.html#sec:adding_wrapper"),
    WRAPPER_002(
            "Wrapper",
            "MEDIUM",
            "Unverified Gradle distribution",
            "The wrapper lacks a valid SHA-256 pin for the Gradle distribution.",
            "Verify the archive independently. Set distributionSha256Sum to its 64 lowercase hex digits. Gradle checks it only on first download. The wrapper task fails if the file has a sum but the task does not.",
            "./gradlew --version",
            "gradle_wrapper.html#configuring_checksum_verification"),
    WRAPPER_003(
            "Wrapper",
            "LOW",
            "Wrapper JAR validation not found in CI",
            "A GitHub Actions workflow runs the wrapper without visible validation of the JAR that downloads Gradle.",
            "Before running gradlew, use setup-gradle v4 or later, which validates the JAR automatically, or run wrapper-validation separately. Check reusable workflows first.",
            "./gradlew --version",
            "best_practices_security.html#validate_wrapper_checksum"),
    WRAPPER_004(
            "Wrapper",
            "HIGH",
            "Insecure wrapper transport or credentials",
            "An HTTP distributionUrl permits tampering. Credentials in a URL or project wrapper properties can leak.",
            "Use HTTPS even for authenticated downloads. Rotate exposed credentials and supply them outside version control. Verify the wrapper and distribution before running them.",
            "./gradlew --version",
            "gradle_wrapper.html#sec:authenticated_download"),
    WRAPPER_101(
            "Wrapper",
            "LOW",
            "Full Gradle distribution",
            "The -all distribution downloads sources and documentation as well as Gradle.",
            "Prefer the smaller -bin archive and update its checksum. Keep -all if you need the documentation or sources offline or in an air-gapped environment.",
            "./gradlew --version",
            "best_practices_performance.html#prefer_bin_distribution"),
    CONFIG_101(
            "Gradle options",
            "LOW",
            "Legacy configuration cache properties",
            "Gradle 8.1 renamed the org.gradle.unsafe.configuration-cache properties. Older names are transitional.",
            "Check the oldest supported Gradle version before moving to the corresponding org.gradle.configuration-cache names.",
            "./gradlew help --warning-mode all",
            "upgrading_version_8.html#configuration_caching_options_renamed"),
    CONFIG_102(
            "Gradle options",
            "MEDIUM",
            "Configuration cache problems reduced to warnings",
            "Persisting org.gradle.configuration-cache.problems=warn can hide incompatible build logic.",
            "Use warning mode only during migration or troubleshooting. Fix the reported problems and remove the override.",
            "./gradlew check --configuration-cache --configuration-cache-problems=fail",
            "configuration_cache_enabling.html#config_cache:usage:ignore_problems"),
    CONFIG_103(
            "Gradle options",
            "MEDIUM",
            "Gradle waits for a debugger",
            "With org.gradle.debug=true the build JVM suspends until a debugger attaches, including in CI.",
            "Remove the project setting. Request debugging only for the invocation that needs it.",
            "./gradlew -Dorg.gradle.debug=false help",
            "build_environment.html#gradle_properties_reference"),
    CONFIG_104(
            "Gradle options",
            "HIGH",
            "Possible secret in project properties",
            "A literal credential in the project's gradle.properties can reach everyone with checkout access.",
            "Remove and rotate exposed secrets. Supply them through a CI secret store, environment variables or private user properties. Avoid printing properties when testing.",
            "./gradlew check",
            "supported_repository_protocols.html#sec:supported-protocols"),
    CONFIG_105(
            "Gradle options",
            "LOW",
            "Subproject has its own gradle.properties",
            "Subproject properties can be hard to trace. Gradle ignores systemProp entries outside the root project.",
            "Move build-wide options to the root gradle.properties. Configure project-specific behavior in the relevant build script or convention plugin.",
            "./gradlew projects",
            "best_practices_general.html#do_not_use_gradle_properties_in_subprojects"),
    CONFIG_106(
            "Gradle options",
            "LOW",
            "Gradle JVM encoding not pinned",
            "The daemon JDK is unknown. UTF-8 is already the default on JDK 18 and later, but earlier defaults can vary.",
            "Append -Dfile.encoding=UTF-8 to the existing org.gradle.jvmargs. Preserve memory options: setting this property replaces the defaults -Xmx512m -XX:MaxMetaspaceSize=384m.",
            "./gradlew check",
            "best_practices_performance.html#use_utf8_encoding"),
    CONFIG_107(
            "Gradle options",
            "LOW",
            "Daemon heap below Gradle's default",
            "An org.gradle.jvmargs heap limit below -Xmx512m may increase garbage collection or exhaust memory.",
            "Check the memory budget for the daemon and its workers. Compare with Gradle's default before increasing an intentional limit.",
            "./gradlew build --profile",
            "build_environment.html#gradle_properties_reference"),
    SPEED_001(
            "Performance",
            "INFO",
            "Frequent dependency refreshes",
            "A dynamic or changing dependency cache lifetime of 0 to 60 seconds can cause frequent repository queries.",
            "Keep short lifetimes only where freshness matters. Otherwise restore normal caching and request a refresh when needed.",
            "./gradlew build --refresh-dependencies",
            "performance.html#minimize_dynamic_and_snapshot_versions"),
    SPEED_004(
            "Performance",
            "TIP",
            "Compare parallel project builds",
            "Independent subprojects can run concurrently, but shared mutable state may make parallel builds unstable.",
            "Compare warm runs without output caching. Check test counts, shared ports and outputs. Persist org.gradle.parallel=true only after a stable comparison.",
            "./gradlew clean build --no-build-cache --no-parallel\n./gradlew clean build --no-build-cache --parallel",
            "performance.html#sec:enable_parallel_execution"),
    SPEED_101(
            "Performance",
            "LOW",
            "Gradle Daemon disabled",
            "A project-wide org.gradle.daemon=false prevents reuse of a warm build JVM.",
            "Compare repeated builds with the daemon enabled. Short-lived CI agents may not benefit; use --no-daemon there rather than disabling reuse for everyone.",
            "./gradlew build --daemon\n./gradlew build --daemon",
            "gradle_daemon.html#sec:continuous_integration"),
    SPEED_102(
            "Performance",
            "TIP",
            "Try the configuration cache",
            "Gradle can reuse the task graph for repeated requests with unchanged configuration inputs.",
            "Run the same tasks twice and look for configuration cache reuse. Check plugin compatibility first: Quarkus disables the cache for tasks including quarkusDev and quarkusTest.",
            "./gradlew build --configuration-cache\n./gradlew build --configuration-cache",
            "best_practices_performance.html#use_configuration_cache"),
    TEST_001(
            "Verification",
            "HIGH",
            "Failures do not fail the build",
            "With ignoreFailures enabled a failing test or verification task can leave CI green.",
            "Remove the override. Use --continue to finish independent work while preserving a failing exit status.",
            "./gradlew check --continue",
            "java_testing.html#sec:test_execution"),
    TEST_002(
            "Verification",
            "MEDIUM",
            "Tests disabled or missing tests masked",
            "A disabled test task, an always-false condition or failOnNoDiscoveredTests=false can hide missing test execution.",
            "Restore the test task and check its report. Gradle 9 normally fails when test sources exist but no tests are discovered. Keep exceptions only for intentionally empty suites.",
            "./gradlew test --rerun-tasks",
            "upgrading_major_version_9.html#test_task_fails_when_no_tests_are_discovered"),
    TEST_005(
            "Test performance",
            "TIP",
            "Benchmark test JVM reuse",
            "A forkEvery value from 1 to 10 starts a fresh JVM after only a few test classes.",
            "Compare test times and results with the default forkEvery of 0. Keep process isolation when tests need it.",
            "./gradlew test --rerun-tasks --no-build-cache",
            "java_testing.html#sec:test_execution"),
    TEST_009(
            "Verification",
            "MEDIUM",
            "Extra test suite outside the default checks",
            "Custom Test tasks and additional JVM test suites do not automatically run as part of check.",
            "First check whether CI runs the task directly. If it belongs in every full build, make check depend on it and inspect the task graph.",
            "./gradlew check --dry-run",
            "jvm_test_suite_plugin.html#sec:declare_an_additional_test_suite"),
    TEST_101(
            "Verification",
            "MEDIUM",
            "No visible test framework on the built-in suite",
            "JUnit dependencies alone may not configure the built-in test suite to discover Jupiter tests.",
            "Check convention plugins first. For Jupiter, configure useJUnitJupiter() on the suite or useJUnitPlatform() on the test task. Confirm the expected tests ran.",
            "./gradlew test --rerun-tasks",
            "jvm_test_suite_plugin.html#sec:configuring_the_built_in_test_suite"),
    TEST_102(
            "Verification",
            "MEDIUM",
            "Custom Test task without test inputs",
            "Gradle 9 no longer supplies default test classes and classpath for custom Test tasks. A task can silently run no tests.",
            "Set testClassesDirs and classpath from the intended source set or use a JVM test suite. Inspect the custom task's test report.",
            "./gradlew tasks --all",
            "upgrading_major_version_9.html#test_tasks_may_no_longer_execute_expected_tests"),
    MODEL_002(
            "Reproducibility",
            "MEDIUM",
            "Floating dependency or plugin versions",
            "Dynamic selectors and open ranges in scripts or version catalogs can resolve differently between builds.",
            "Prefer fixed versions. Dynamic dependencies can be intentional with active locking and a committed lockfile. Check that the relevant configurations are covered.",
            "./gradlew dependencies",
            "dependency_locking.html#sec:dependency-locking"),
    MODEL_005(
            "Reproducibility",
            "LOW",
            "Review archive reproducibility",
            "File timestamps, variable file order and filesystem permissions can change archive bytes. Gradle 9 makes archives reproducible by default.",
            "Avoid opting out unless the archive needs those attributes. On older Gradle versions, try disabling preserveFileTimestamps and enabling reproducibleFileOrder. Compare two clean outputs.",
            "./gradlew clean assemble --no-build-cache",
            "upgrading_major_version_9.html#reproducible_archives_by_default"),
    MODEL_101(
            "Gradle compatibility",
            "HIGH",
            "Build uses behavior removed by the wrapper version",
            "The selected Gradle version no longer supports a declaration, option or project layout used by this build.",
            "Check the migration guide for the removal. Replace legacy compile and runtime configurations for Gradle 7. For Gradle 9, migrate removed APIs and options and ensure included project directories exist.",
            "./gradlew help --warning-mode all",
            "upgrading_major_version_9.html"),
    MODEL_102(
            "Gradle compatibility",
            "LOW",
            "Named-argument dependency notation",
            "Gradle 10 removes map notation for declaring dependencies.",
            "Use a single group:name:version string or a catalog alias. Named arguments in exclude rules are still valid.",
            "./gradlew dependencies --warning-mode all",
            "declaring_dependencies_basics.html#sec:module-dependencies"),
    MODEL_103(
            "Gradle compatibility",
            "LOW",
            "Prepare for Gradle 9 removals",
            "The wrapper is older than Gradle 9 and the build relies on behavior removed in Gradle 9.",
            "Before upgrading, review deprecations, replace removed APIs and command options, and check included project directories.",
            "./gradlew build --warning-mode all",
            "upgrading_major_version_9.html"),
    REPOSITORY_101(
            "Repositories",
            "MEDIUM",
            "Local Maven repository in dependency resolution",
            "Artifacts from mavenLocal() have uncertain origins and can vary by machine. A group filter limits this risk.",
            "Prefer a managed repository. For local Maven interoperability as a last resort, restrict mavenLocal() to local builds and allow only the required groups with content filters.",
            "./gradlew dependencies",
            "supported_repository_types.html#sec:maven-local"),
    REPOSITORY_102(
            "Repositories",
            "HIGH",
            "Insecure repository protocol",
            "HTTP or allowInsecureProtocol=true permits downloads without authenticated transport.",
            "Switch the repository to HTTPS and remove the insecure protocol override. Confirm the endpoint is trusted before resolving dependencies.",
            "./gradlew dependencies",
            "https://docs.gradle.org/9.9.0/javadoc/org/gradle/api/artifacts/repositories/UrlArtifactRepository.html"),
    REPOSITORY_103(
            "Repositories",
            "HIGH",
            "Literal repository credentials",
            "Credentials embedded in a repository declaration are visible to anyone who can read the build script.",
            "Rotate exposed credentials and use Gradle providers to read private user properties or CI secrets instead.",
            "./gradlew dependencies",
            "supported_repository_protocols.html#sec:supported-protocols"),
    REPOSITORY_104(
            "Repositories",
            "LOW",
            "Repositories declared outside settings",
            "Project-level repositories can make dependency sources differ across subprojects.",
            "Consider centralizing repositories under dependencyResolutionManagement in settings. Check compatibility with this incubating API and any plugin-added repositories.",
            "./gradlew dependencies",
            "best_practices_dependencies.html#set_up_repositories_in_settings"),
    REPOSITORY_105(
            "Repositories",
            "LOW",
            "Several repositories without content filters",
            "Gradle may search unrelated repositories for the same dependencies, including private coordinates.",
            "Use content filters to limit lookups or exclusiveContent to reserve groups for a specific repository.",
            "./gradlew dependencies",
            "best_practices_dependencies.html#use_content_filtering"),
    REPOSITORY_106(
            "Repositories",
            "LOW",
            "Flat directory repository",
            "A flatDir repository does not provide Maven or Ivy dependency metadata.",
            "Use a Maven or Ivy repository with metadata where possible. Compare the resolved dependency graph after switching.",
            "./gradlew dependencies",
            "supported_repository_types.html#sec:flat-dir-resolver"),
    SUPPLY_001(
            "Dependency verification",
            "TIP",
            "Try dependency verification",
            "No gradle/verification-metadata.xml was found. Dependency verification is optional and needs ongoing review.",
            "Preview SHA-256 metadata in a disposable checkout. Verify each generated entry against a trusted source before adopting it.",
            "./gradlew --write-verification-metadata sha256 --dry-run help",
            "securing_dependencies.html#sec:verification-dry-mode"),
    SUPPLY_002(
            "Dependency verification",
            "MEDIUM",
            "Dependency metadata verification disabled",
            "With verify-metadata set to false, changes to metadata can alter resolution even if the JARs are verified.",
            "Enable metadata verification and independently review checksums for POMs and module metadata before updating the verification file.",
            "./gradlew check --dependency-verification strict",
            "securing_dependencies.html#sec:disabling-metadata-verification"),
    SUPPLY_003(
            "Dependency verification",
            "MEDIUM",
            "Artifact verified only with weak checksums",
            "MD5 or SHA-1 alone is not sufficient to verify an artifact.",
            "Verify the artifact independently. Use SHA-256, SHA-512 or a trusted PGP signature instead.",
            "./gradlew check --dependency-verification strict",
            "securing_dependencies.html#generating_checksums_only"),
    SUPPLY_004(
            "Dependency verification",
            "HIGH",
            "Catch-all artifact trust",
            "Gradle skips all verification for trusted artifacts. A broad trust rule can exempt every dependency.",
            "Remove catch-all trust. If an exception is unavoidable, restrict it to the specific artifact and document why it is trusted.",
            "./gradlew check --dependency-verification strict",
            "securing_dependencies.html#sec:trusting-artifacts"),
    SUPPLY_005(
            "Dependency verification",
            "MEDIUM",
            "Dependency verification off or lenient",
            "Off skips verification and lenient mode lets builds continue after verification failures.",
            "Remove the project-wide override and investigate verification failures in strict mode before trusting new entries.",
            "./gradlew check --dependency-verification strict",
            "securing_dependencies.html#sec:disabling-verification"),
    SUPPLY_006(
            "Dependency locking",
            "MEDIUM",
            "Locking enabled without a visible lockfile",
            "Without lock state, versions can drift or strict locking can fail the build.",
            "Check custom lockfile locations first. In a clean checkout generate locks for the required configurations, review the resolved versions and commit the lockfiles.",
            "./gradlew dependencies --write-locks",
            "dependency_locking.html#sec:generate-locks"),
    SUPPLY_007(
            "Dependency locking",
            "LOW",
            "Changing dependencies or lenient locks",
            "Locks pin versions, not changing contents such as SNAPSHOTs. Lenient mode allows some resolution changes.",
            "Prefer immutable releases and review whether lenient locking is intentional. Check the resolved graph before tightening the policy.",
            "./gradlew dependencies",
            "dependency_locking.html#sec:dependency-locking"),
    SUPPLY_008(
            "Dependency verification",
            "TIP",
            "Review generated verification entries",
            "The origin marker Generated by Gradle identifies entries that may still need independent review.",
            "Check each marked entry against a trusted source and update its origin to record the review. A successful build alone is not verification of provenance.",
            "./gradlew check --dependency-verification strict",
            "securing_dependencies.html#sec:verification-update"),
    SUPPLY_009(
            "Dependency verification",
            "MEDIUM",
            "Signing key trusted without a group restriction",
            "A signing key trusted across unrelated groups can authorize artifacts outside its intended scope.",
            "Limit each trusted key to its expected groups or artifacts. Verify the full fingerprint independently.",
            "./gradlew check --dependency-verification strict",
            "securing_dependencies.html#security_considerations"),
    CACHE_003(
            "Build cache",
            "HIGH",
            "Remote cache writes enabled by default",
            "Unconditional remote push lets local builds supply outputs that other builds may reuse.",
            "Disable remote writes by default. Grant server-side write access only to trusted CI builds and verify the change with caching disabled.",
            "./gradlew clean build --no-build-cache",
            "build_cache.html#sec:task_output_caching"),
    CACHE_005(
            "Build cache",
            "TIP",
            "Try the local build cache",
            "Gradle can reuse task outputs across clean builds. The build cache is off by default.",
            "Disable remote caching for this trial. Look for FROM-CACHE on the last run. Compare outputs and test counts, then change one input and check that affected tasks rebuild. Keep the CI cache read-only or off until results match. Bypass caches for release jobs.",
            """
            ./gradlew clean build --no-build-cache
            ./gradlew clean build --build-cache
            ./gradlew clean build --build-cache""",
            "build_cache.html#sec:build_cache_enable"),
    CACHE_101(
            "Build cache",
            "HIGH",
            "Untrusted remote cache server",
            "Enabling allowUntrustedServer can let another server impersonate the intended cache or Develocity server.",
            "Restore certificate checks and configure a trusted certificate chain. Keep remote caching disabled until the server is verified.",
            "./gradlew clean build --no-build-cache",
            "build_cache.html#using_ssl"),
    CACHE_102(
            "Build cache",
            "HIGH",
            "Literal cache credentials",
            "A secret in the remote build cache configuration is exposed to readers of the build script.",
            "Rotate the credential and remove it from the project. Read it from a CI secret store or private user properties instead.",
            "./gradlew clean build --no-build-cache",
            "supported_repository_protocols.html#sec:supported-protocols"),
    CACHE_103(
            "Build cache",
            "TIP",
            "Review cache reuse when publishing",
            "Caches are not inherently unsafe, but a publish step may reuse outputs from outside the release build.",
            "Use a fresh workspace without restored caches for release jobs. Verify a clean build without the build cache before publishing.",
            "./gradlew clean build --no-build-cache",
            "best_practices_security.html#build-published-artifacts-securely"),
    REACTOR_001(
            "Project selection",
            "TIP",
            "Build only the affected module",
            "Selecting a subproject task also builds the upstream project outputs it needs.",
            "Replace :module with the project's Gradle path. Run the full build when you need to check downstream consumers too.",
            "./gradlew :module:build",
            "java_plugin.html#sec:java_tasks"),
    TOOLCHAIN_001(
            "Java toolchains",
            "LOW",
            "Java compatibility without a visible toolchain",
            "Source and target compatibility alone do not select the JDK. The compiler may vary with IDE or machine settings.",
            "Check convention plugins first. Prefer a Java toolchain for a consistent compiler and use release when targeting an older Java API.",
            "./gradlew javaToolchains",
            "java_plugin.html#sec:toolchain_and_compatibility"),
    TOOLCHAIN_002(
            "Java toolchains",
            "TIP",
            "Check how Gradle obtains the toolchain",
            "A toolchain can use an installed JDK, but automatic downloads need a resolver configured in settings.",
            "Check available JDKs. If machines provision them locally, no resolver is needed. Otherwise consider an approved toolchain resolver plugin.",
            "./gradlew javaToolchains",
            "toolchains.html#sub:download_repositories"),
    FRAMEWORK_001(
            "Spring Boot",
            "HIGH",
            "Gradle below the Spring Boot minimum",
            "The declared wrapper version is below the Gradle requirement for the Spring Boot plugin.",
            "Check the requirements for your Spring Boot release. Upgrade the wrapper to a supported Gradle line, verify its distribution and review plugin compatibility.",
            "./gradlew --version",
            "https://docs.spring.io/spring-boot/system-requirements.html"),
    FRAMEWORK_002(
            "Spring Boot",
            "HIGH",
            "Java baseline below the Spring Boot minimum",
            "The declared Java toolchain or compiler release is below the Java minimum for this Spring Boot version.",
            "Align the Java toolchain, compiler release and runtime with the requirements for your Spring Boot release. Check the JDKs available in CI too.",
            "./gradlew javaToolchains",
            "https://docs.spring.io/spring-boot/system-requirements.html"),
    FRAMEWORK_003(
            "Spring Boot",
            "MEDIUM",
            "DevTools may be packaged",
            "Spring Boot DevTools declared outside development-only configurations can reach the production runtime.",
            "Use developmentOnly or testAndDevelopmentOnly as appropriate for your plugin version. Inspect the packaged artifact for DevTools.",
            "./gradlew assemble",
            "https://docs.spring.io/spring-boot/gradle-plugin/reacting.html"),
    FRAMEWORK_004(
            "Spring Boot",
            "LOW",
            "Build information includes the build time",
            "The default buildInfo timestamp changes on every build, preventing up-to-date checks and repeatable output.",
            "Unless you need the timestamp, add time to the buildInfo excludes and compare two builds.",
            "./gradlew bootBuildInfo\n./gradlew bootBuildInfo",
            "https://docs.spring.io/spring-boot/gradle-plugin/integrating-with-actuator.html"),
    FRAMEWORK_005(
            "Spring Boot",
            "LOW",
            "Review the enforced Spring Boot BOM",
            "Using enforcedPlatform forces BOM versions even when another dependency requests a different version.",
            "Review whether Spring Boot's platform example or its dependency management plugin fits better. Keep enforcedPlatform for Quarkus, which requires it.",
            "./gradlew dependencies",
            "https://docs.spring.io/spring-boot/gradle-plugin/managing-dependencies.html"),
    STRUCTURE_001(
            "Build structure",
            "LOW",
            "Cross-project configuration",
            "Blocks such as allprojects and subprojects couple project configuration to the build layout.",
            "Move shared configuration to convention plugins applied by the projects that need it. Compare affected tasks before and after.",
            "./gradlew projects",
            "best_practices_general.html#dont_assume_plugin_order"),
    STRUCTURE_002(
            "Build structure",
            "LOW",
            "Late configuration with afterEvaluate",
            "An afterEvaluate callback can depend on project evaluation order.",
            "Prefer lazy providers and plugin callbacks. Keep afterEvaluate as a last resort when a plugin offers no earlier or lazy alternative.",
            "./gradlew help --warning-mode all",
            "best_practices_general.html#avoid_after_evaluate"),
    STRUCTURE_003(
            "Build structure",
            "LOW",
            "Legacy plugin application",
            "A buildscript classpath or apply plugin statement can make plugin versions and application harder to track.",
            "Prefer the plugins block where supported. Spring Boot also documents applying io.spring.dependency-management directly; that usage alone needs no migration.",
            "./gradlew buildEnvironment",
            "best_practices_general.html#use_the_plugins_block"),
    STRUCTURE_004(
            "Build structure",
            "LOW",
            "Root project not named",
            "Gradle can derive the root name from the checkout directory, which may differ between machines.",
            "Set rootProject.name explicitly in settings.gradle or settings.gradle.kts and check the project list.",
            "./gradlew projects",
            "best_practices_general.html#name_your_root_project"),
    STRUCTURE_005(
            "Build structure",
            "TIP",
            "Consider an included build for shared logic",
            "An included build such as build-logic can isolate conventions currently compiled in buildSrc.",
            "Try includeBuild(\"build-logic\"). Consider a separate small included build for settings plugins. With very many build-logic subprojects, keeping buildSrc may be simpler.",
            "./gradlew projects",
            "best_practices_structuring_builds.html#favor_composite_builds"),
    STRUCTURE_006(
            "Build structure",
            "LOW",
            "Eager task configuration",
            "Eager task creation, lookup and callbacks can configure tasks that the requested build never runs.",
            "Prefer register, named and configureEach where possible. Use help as a baseline to compare configuration work.",
            "./gradlew help --profile",
            "task_configuration_avoidance.html#sec:eager_apis_to_avoid");

    private final String category;
    private final String level;
    private final String title;
    private final String description;
    private final String recommendation;
    private final String snippet;
    private final String url;

    GradleDoctorRules(
            String category,
            String level,
            String title,
            String description,
            String recommendation,
            String snippet,
            String source) {
        this.category = category;
        this.level = level;
        this.title = title;
        this.description = description;
        this.recommendation = recommendation;
        this.snippet = snippet;
        this.url = source.startsWith("https://") ? source : "https://docs.gradle.org/9.9.0/userguide/" + source;
    }

    @Override
    public String id() {
        return "BUILD-" + name().replace('_', '-');
    }

    @Override
    public String title() {
        return title;
    }

    @Override
    public String category() {
        return category;
    }

    @Override
    public String description() {
        return description;
    }

    @Override
    public String recommendation() {
        return recommendation;
    }

    @Override
    public String severity() {
        return tip() ? "INFO" : level;
    }

    @Override
    public String url() {
        return url;
    }

    @Override
    public String snippet(boolean wrapper) {
        return wrapper ? snippet : snippet.replace("./gradlew ", "gradle ");
    }

    @Override
    public boolean tip() {
        return level.equals("TIP");
    }

    @Override
    public boolean heuristic() {
        return switch (this) {
            case WRAPPER_003,
                    TEST_009,
                    TEST_101,
                    TEST_102,
                    REPOSITORY_104,
                    REPOSITORY_105,
                    CACHE_103,
                    TOOLCHAIN_001,
                    TOOLCHAIN_002,
                    FRAMEWORK_003,
                    FRAMEWORK_004,
                    FRAMEWORK_005,
                    STRUCTURE_001,
                    STRUCTURE_002,
                    STRUCTURE_003,
                    STRUCTURE_006 -> true;
            default -> false;
        };
    }
}
