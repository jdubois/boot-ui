package io.github.jdubois.bootui.engine.build;

import static io.github.jdubois.bootui.engine.build.MavenDoctorRules.*;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Offline checks over declarations, not an effective-model builder. Also compiled into the standalone CLI. */
final class MavenDoctorScanner {
    private static final String OPTIONS = ".mvn/maven.config or .mvn/jvm.config";
    private static final String WRAPPER = ".mvn/wrapper/maven-wrapper.properties";
    private static final String CACHE = ".mvn/maven-build-cache-config.xml";
    private static final Set<String> DEFAULT_PLUGINS = Set.of(
            "clean",
            "resources",
            "compiler",
            "surefire",
            "jar",
            "install",
            "deploy",
            "site",
            "war",
            "ear",
            "ejb",
            "rar",
            "plugin");
    private static final Set<String> LEGACY_MANAGED_PLUGINS =
            Set.of("maven-antrun-plugin", "maven-assembly-plugin", "maven-dependency-plugin", "maven-release-plugin");
    private final Map<MavenDoctorRules, Set<String>> checks = new EnumMap<>(MavenDoctorRules.class);
    private final MavenDoctorModel model;
    private boolean inProcessTests;

    record Result(MavenDoctorRules rule, String status, List<String> details, boolean wrapper) {
        String snippet() {
            return rule.tip() && !"TIP".equals(status) ? "" : MavenDoctorRules.command(rule.snippet, wrapper);
        }

        Map<String, String> followUpSnippets() {
            return "TIP".equals(status) ? rule.followUpSnippets(wrapper) : Map.of();
        }
    }

    record Report(int projects, List<Result> rules, List<String> limitations) {
        List<Result> findings() {
            return rules.stream().filter(r -> r.status.equals("VIOLATION")).toList();
        }
    }

    static Report scan(Path root) throws IOException {
        if (root == null) throw new IOException("Select a Maven project with a local pom.xml.");
        return new MavenDoctorScanner(new MavenDoctorModel(root)).scan();
    }

    private MavenDoctorScanner(MavenDoctorModel model) {
        this.model = model;
    }

    private Report scan() {
        wrapper();
        options();
        for (var project : model.projects) {
            if (project.externalParent())
                model.limitations.add("External parents are not resolved. Inherited settings may change these checks.");
            if (project.pom().at("profiles", "profile").present())
                model.limitations.add("Profile-specific declarations are not evaluated.");
            project(project);
        }
        performanceTips();
        cache();
        var results = Arrays.stream(MavenDoctorRules.values())
                .map(rule -> {
                    var details = List.copyOf(checks.getOrDefault(rule, Set.of()));
                    String status = checks.containsKey(rule) ? "PASSED" : "SKIPPED";
                    if (!details.isEmpty()) status = rule.tip() ? "TIP" : "VIOLATION";
                    return new Result(rule, status, details, model.wrapperScript);
                })
                .sorted(Comparator.comparingInt(
                        r -> List.of("HIGH", "MEDIUM", "LOW", "INFO").indexOf(r.rule.severity)))
                .toList();
        return new Report(model.projects.size(), results, List.copyOf(model.limitations));
    }

    private void check(MavenDoctorRules rule, boolean problem, String evidence) {
        Set<String> details = checks.computeIfAbsent(rule, unused -> new LinkedHashSet<>());
        if (problem) details.add(evidence);
    }

    private void wrapper() {
        if (!model.wrapperScript && model.wrapper.isEmpty()) return;
        String distribution = model.wrapper.getProperty("distributionUrl", "");
        check(WRAPPER_001, distribution.isBlank(), WRAPPER + ": missing distributionUrl");
        if (distribution.matches("(?i)https?://.*"))
            check(WRAPPER_002, !digest("distributionSha256Sum"), WRAPPER + ": distributionSha256Sum");
        String type = model.wrapper.getProperty("distributionType", "");
        if (!"only-script".equals(type)
                && (model.wrapperJar
                        || Set.of("bin", "script", "source").contains(type)
                        || !model.wrapper.getProperty("wrapperUrl", "").isBlank()))
            check(WRAPPER_003, !digest("wrapperSha256Sum"), WRAPPER + ": wrapperSha256Sum");
        for (String key : List.of("distributionUrl", "wrapperUrl")) {
            String url = model.wrapper.getProperty(key, "");
            check(
                    WRAPPER_004,
                    url.regionMatches(true, 0, "http:", 0, 5) || url.matches("[\\w+.-]+://[^/]*@.*"),
                    WRAPPER + ": " + key);
        }
    }

    private boolean digest(String key) {
        return model.wrapper.getProperty(key, "").matches("[a-f0-9]{64}");
    }

    private void options() {
        if (model.modernOptions)
            check(
                    CONFIG_001,
                    model.combinedArgumentsLine > 0,
                    ".mvn/maven.config:" + model.combinedArgumentsLine + ": combined options");
        if (model.maven3) check(CONFIG_002, model.jvmComments, ".mvn/jvm.config: comment line");
        check(
                TEST_001,
                flag("-fn", "--fail-never") || enabled("maven.test.failure.ignore"),
                OPTIONS + ": failures ignored");
        check(
                TEST_002,
                enabled("skipTests", "skipITs", "maven.test.skip", "maven.test.skip.exec"),
                OPTIONS + ": test skip property");
        check(
                SPEED_001,
                !flag("-o", "--offline")
                        && flag("-U", "--update-snapshots", "-UA", "--update-artifacts", "-UM", "--update-metadata"),
                ".mvn/maven.config: forced updates");
        repositories();
    }

    private void performanceTips() {
        if (!flag("-o", "--offline")
                && model.extensions.all("extension").stream()
                        .anyMatch(e -> !e.get("groupId").isBlank()
                                && !e.get("artifactId").isBlank())) {
            check(REPOSITORY_001, true, ".mvn/extensions.xml: core extensions declared");
        }
        if (model.projects.size() < 2 || flag("-N", "--non-recursive")) return;
        check(SPEED_003, true, "pom.xml: multi-module reactor; compare locally before adopting");
        if (model.projects.stream()
                        .filter(p -> !"pom".equals(p.pom().get("packaging")))
                        .count()
                < 2) return;
        if (model.flags.stream().anyMatch(f -> f.startsWith("-pl") || f.startsWith("--projects"))) return;
        check(REACTOR_001, true, "pom.xml: " + model.projects.size() + " local projects");
        if (!inProcessTests && !model.options.containsKey("threads") && !flag("-b", "--builder"))
            check(SPEED_004, true, "pom.xml: multiple buildable modules without a declared worker count");
    }

    private void repositories() {
        // Maven prepends .head entries to the configured repository, then appends .tail entries.
        List<String> chain = new ArrayList<>();
        if (model.supportsRepositoryHead) appendRepositories(chain, "maven.repo.local.head");
        else if (model.options.containsKey("maven.repo.local.head"))
            model.limitations.add("This Maven wrapper predates maven.repo.local.head support (3.9.10).");
        int baseIndex = chain.size();
        chain.add(model.options.getOrDefault("maven.repo.local", ""));
        if (!model.legacyWrapper) appendRepositories(chain, "maven.repo.local.tail");
        boolean split = splitWithPrefix("aether.lrm.enhanced") || splitWithPrefix("aether.enhancedLocalRepository");
        Path writable = repositoryPath(chain.get(0), "writable", baseIndex != 0);
        Path global = Path.of(System.getProperty("user.home"), ".m2", "repository")
                .toAbsolutePath()
                .normalize();
        if (model.worktree != null) {
            boolean privateHead =
                    writable != null && writable.startsWith(model.worktree) && !writable.equals(model.worktree);
            if (privateHead) {
                check(REACTOR_002, false, "");
            } else if (split) {
                model.limitations.add(
                        "Confirm the Resolver local prefix is unique per worktree. A prefix shared in Git cannot isolate installs.");
            } else if (chain.get(0).isBlank()) {
                check(REACTOR_002, true, "No private writable repository or custom Resolver split prefix declared");
            } else if (writable != null && !writable.startsWith(global)) {
                check(
                        REACTOR_002,
                        true,
                        "Writable repository outside the checkout: confirm no other worktree installs there");
            }
            if (writable != null && !split)
                check(REACTOR_004, writable.startsWith(global), "Global writable repository");
        }
        for (int i = 1; i < chain.size(); i++) {
            String entry = chain.get(i);
            boolean implicit = entry.isBlank();
            if (implicit && model.worktree == null) continue;
            if (implicit)
                model.limitations.add(
                        "A prepended repository leaves Maven's usual local repository as a fallback unless user settings override it.");
            Path fallback = implicit ? global : repositoryPath(entry, "fallback", i != baseIndex);
            if (fallback == null) continue;
            if (model.worktree != null)
                check(
                        REACTOR_004,
                        fallback.startsWith(global),
                        implicit
                                ? "Default fallback may include global installs; check user settings"
                                : "Global repository used as a fallback");
            if (writable != null)
                check(
                        REACTOR_005,
                        writable.startsWith(fallback) || fallback.startsWith(writable),
                        "Writable and fallback repository paths are identical or nested");
        }
    }

    private void appendRepositories(List<String> paths, String key) {
        String[] entries = model.options.getOrDefault(key, "").split(",", 129);
        if (entries.length > 128)
            model.limitations.add("Only the first 128 entries in each Maven repository list were checked.");
        Arrays.stream(entries)
                .limit(128)
                .map(String::strip)
                .filter(path -> !path.isEmpty())
                .forEach(paths::add);
    }

    private boolean splitWithPrefix(String namespace) {
        String prefix = model.options.getOrDefault(namespace + ".localPrefix", "");
        return enabled(namespace + ".split")
                && !prefix.isBlank()
                && !prefix.equals("installed")
                && !prefix.equals(".")
                && !prefix.contains("..")
                && !prefix.contains("$")
                && !prefix.contains("%");
    }

    // Compare declarations lexically. Never follow paths supplied by a project or expose their values.
    private Path repositoryPath(String value, String role, boolean chained) {
        if (value.isBlank()) return null;
        String path = value.replace('\\', '/');
        if (chained && model.supportsRepositoryHead && path.startsWith("~/"))
            path = System.getProperty("user.home") + path.substring(1);
        if (path.matches("(?:\\$HOME|\\$\\{user\\.home}|%USERPROFILE%)/\\.m2/repository(?:/.*)?"))
            path = System.getProperty("user.home") + path.substring(path.indexOf('/'));
        if (path.contains("$") || path.contains("%")) {
            model.limitations.add("Dynamic Maven repository paths cannot be verified offline.");
            return null;
        }
        try {
            Path normalized = Path.of(path).normalize();
            boolean absolute = normalized.isAbsolute() || path.matches("[A-Za-z]:/.*") || path.startsWith("//");
            check(REACTOR_003, !absolute, OPTIONS + ": relative " + role + " repository");
            return absolute ? normalized : null;
        } catch (InvalidPathException invalid) {
            model.limitations.add("Invalid Maven repository path; isolation could not be checked.");
            return null;
        }
    }

    private boolean enabled(String... options) {
        return Arrays.stream(options).anyMatch(key -> Boolean.parseBoolean(model.options.get(key)));
    }

    private boolean flag(String... flags) {
        return Arrays.stream(flags).anyMatch(model.flags::contains);
    }

    private void project(MavenDoctorModel.Project p) {
        String file = p.file();
        var properties = p.pom().at("properties");
        check(TEST_001, yes(p, properties, "maven.test.failure.ignore"), file + ": maven.test.failure.ignore");
        check(
                TEST_002,
                yes(p, properties, "maven.test.skip", "maven.test.skip.exec", "skipTests", "skipITs"),
                file + ": test skip property");
        check(
                MODEL_005,
                p.resolve(properties.get("project.build.outputTimestamp")).contains("${maven.build.timestamp}"),
                file + ": project.build.outputTimestamp");
        for (var section : List.of(p.pom().at("dependencies"), p.pom().at("dependencyManagement", "dependencies"))) {
            Set<List<String>> seen = new HashSet<>();
            for (var dep : section.all("dependency")) {
                var key = List.of(
                        dep.get("groupId"),
                        dep.get("artifactId"),
                        dep.get("type").isEmpty() ? "jar" : dep.get("type"),
                        dep.get("classifier"));
                check(
                        MODEL_001,
                        !seen.add(key),
                        file + ":" + dep.line + ": duplicate dependency in "
                                + (section == p.pom().at("dependencies") ? "dependencies" : "dependencyManagement"));
                check(MODEL_006, "system".equals(dep.get("scope")), file + ":" + dep.line + ": system scope");
                version(p, dep);
            }
        }
        pluginList(p, p.plugins());
        pluginList(p, p.pom().at("build", "pluginManagement", "plugins").all("plugin"));
        for (var plugin : p.plugins()) {
            String artifact = plugin.get("artifactId");
            boolean standard = MavenDoctorModel.Project.standardPlugin(plugin);
            if (standard
                    && artifact.equals("maven-compiler-plugin")
                    && p.pluginVersion(plugin).startsWith("3.")) {
                check(
                        MODEL_007,
                        "false".equalsIgnoreCase(p.resolve(plugin.get("configuration", "useIncrementalCompilation"))),
                        file + ": useIncrementalCompilation=false");
            }
            boolean provided = standard
                    && (DEFAULT_PLUGINS.stream().anyMatch(id -> artifact.equals("maven-" + id + "-plugin"))
                            || (!model.modernSuperPom && LEGACY_MANAGED_PLUGINS.contains(artifact)));
            if (!p.externalParent() && !provided) {
                check(
                        MODEL_003,
                        p.pluginVersion(plugin).isBlank(),
                        file + ":" + plugin.line + ": build/plugins, version not found locally");
            }

            if (standard && (artifact.equals("maven-surefire-plugin") || artifact.equals("maven-failsafe-plugin"))) {
                tests(p, plugin);
            }
        }
        if (!p.plugin("maven-surefire-plugin").present()
                && hasDefaultTests(p)
                && (!p.property("forkCount").isEmpty() || model.options.containsKey("forkCount"))) {
            testOptions(p, MavenDoctorModel.Node.EMPTY, MavenDoctorModel.Node.EMPTY, "test", file + ": Surefire");
        }
    }

    private void pluginList(MavenDoctorModel.Project p, List<MavenDoctorModel.Node> plugins) {
        Set<List<String>> seen = new HashSet<>();
        for (var plugin : plugins) {
            version(p, plugin);
            if (!plugin.get("artifactId").isBlank())
                check(
                        MODEL_008,
                        !seen.add(MavenDoctorModel.Project.coordinate(plugin)),
                        p.file() + ":" + plugin.line + ": duplicate plugin");
            Set<String> ids = new HashSet<>();
            for (var execution : plugin.at("executions").all("execution")) {
                String id = execution.at("id").present() ? execution.get("id") : "default";
                check(MODEL_009, !ids.add(id), p.file() + ":" + execution.line + ": duplicate execution ID");
            }
        }
    }

    private void version(MavenDoctorModel.Project p, MavenDoctorModel.Node node) {
        String value = p.resolve(node.get("version"));
        if (!value.isEmpty() && !value.contains("${")) {
            check(
                    MODEL_002,
                    Set.of("LATEST", "RELEASE").contains(value)
                            || ((value.startsWith("[") || value.startsWith("(")) && value.contains(",")),
                    p.file() + ":" + node.line + ": floating " + node.name + " version");
        }
    }

    private static boolean yes(MavenDoctorModel.Project p, MavenDoctorModel.Node node, String... keys) {
        return Arrays.stream(keys).anyMatch(key -> Boolean.parseBoolean(p.resolve(node.get(key))));
    }

    private static boolean hasDefaultTests(MavenDoctorModel.Project p) {
        return Set.of("", "jar", "maven-plugin", "war", "ejb").contains(p.pom().get("packaging"));
    }

    private static boolean otherBindings(MavenDoctorModel.Project project, String artifact) {
        for (var p = project; p != null; p = p.parent()) {
            if (p != project && p.plugin(artifact).at("executions", "execution").present()) return true;
            if (p.pom().at("build", "pluginManagement", "plugins").all("plugin").stream()
                    .anyMatch(n -> MavenDoctorModel.Project.standardPlugin(n)
                            && artifact.equals(n.get("artifactId"))
                            && n.at("executions", "execution").present())) return true;
            for (var profile : p.pom().at("profiles").all("profile")) {
                for (var plugins :
                        List.of(profile.at("build", "plugins"), profile.at("build", "pluginManagement", "plugins"))) {
                    if (plugins.all("plugin").stream().anyMatch(n -> artifact.equals(n.get("artifactId")))) return true;
                }
            }
        }
        return false;
    }

    private void tests(MavenDoctorModel.Project p, MavenDoctorModel.Node plugin) {
        boolean failsafe = plugin.get("artifactId").equals("maven-failsafe-plugin");
        String where = p.file() + ":" + plugin.line + ": " + (failsafe ? "Failsafe" : "Surefire");
        var executions = activeExecutions(plugin);
        Set<String> goals = new HashSet<>();
        for (var e : executions) for (var goal : e.at("goals").all("goal")) goals.add(goal.text());
        if (failsafe && !p.externalParent() && !otherBindings(p, "maven-failsafe-plugin")) {
            check(
                    TEST_003,
                    goals.contains("integration-test") && !goals.contains("verify"),
                    where + " integration-test without verify");
            if (goals.contains("integration-test") && goals.contains("verify")) {
                String defaultGoal = p.resolve(p.pom().get("build", "defaultGoal"));
                check(
                        TEST_008,
                        defaultGoal.matches("(?:clean\\s+)?(?:post-|after:)?integration-test"),
                        p.file() + ": build/defaultGoal stops before verify");
            }
            if (hasDefaultTests(p)
                    && plugin.at("configuration").present()
                    && !plugin.at("executions").present())
                check(TEST_009, true, where + " configuration without executions");
        }
        var base = plugin.at("configuration");
        boolean defaultTest = !failsafe && hasDefaultTests(p);
        if (defaultTest
                && plugin.at("executions").all("execution").stream()
                        .noneMatch(e -> "default-test".equals(e.get("id")))) {
            testOptions(p, base, MavenDoctorModel.Node.EMPTY, "test", where);
        }
        for (var e : executions) {
            var config = e.at("configuration");
            if (defaultTest && "default-test".equals(e.get("id"))) testOptions(p, base, config, "test", where);
            for (var goal : e.at("goals").all("goal")) {
                if (failsafe ? Set.of("integration-test", "verify").contains(goal.text()) : "test".equals(goal.text()))
                    testOptions(p, base, config, goal.text(), where);
            }
        }
        if (defaultTest
                && !goals.contains("test")
                && !p.externalParent()
                && !otherBindings(p, "maven-surefire-plugin")
                && plugin.at("executions").all("execution").stream()
                        .anyMatch(e -> "default-test".equals(e.get("id")) && "none".equals(e.get("phase")))) {
            check(TEST_002, true, where + " default-test disabled without a replacement");
        }
    }

    private static List<MavenDoctorModel.Node> activeExecutions(MavenDoctorModel.Node plugin) {
        return plugin.at("executions").all("execution").stream()
                .filter(e -> !"none".equals(e.get("phase")))
                .toList();
    }

    private record TestOptions(
            MavenDoctorModel.Project project,
            MavenDoctorModel.Node plugin,
            MavenDoctorModel.Node execution,
            Map<String, String> options) {
        MavenDoctorModel.Node parameter(String name) {
            var local = execution.at(name);
            return local.present() || "override".equals(execution.attributes.get("combine.self"))
                    ? local
                    : plugin.at(name);
        }

        boolean on(String name) {
            return Boolean.parseBoolean(project.resolve(parameter(name).text()));
        }

        String option(String name) {
            var configured = parameter(name);
            if (configured.present()) return project.resolve(configured.text());
            return options.getOrDefault(name, project.resolve(project.property(name)));
        }
    }

    private void testOptions(
            MavenDoctorModel.Project p,
            MavenDoctorModel.Node base,
            MavenDoctorModel.Node execution,
            String goal,
            String where) {
        var settings = new TestOptions(p, base, execution, model.options);
        if (!goal.equals("integration-test"))
            check(TEST_001, settings.on("testFailureIgnore"), where + " testFailureIgnore");
        check(
                TEST_002,
                settings.on("skip")
                        || settings.on("skipTests")
                        || settings.on("skipExec")
                        || (!goal.equals("test") && settings.on("skipITs")),
                where + " skip option");
        if (goal.equals("verify")) return;
        String forks = settings.option("forkCount");
        String argLine = settings.option("argLine");
        if ("0".equals(forks)) inProcessTests = true;
        String threads = model.options.getOrDefault("threads", "");
        boolean parallel = model.projects.size() > 1
                && !flag("-N", "--non-recursive")
                && parallelThreads(threads, model.processors);
        check(
                TEST_004,
                "0".equals(forks) && (parallel || argLine.startsWith("-") || argLine.contains(" -")),
                where + " forkCount=0");
        check(
                TEST_005,
                !"0".equals(forks) && "false".equalsIgnoreCase(settings.option("reuseForks")),
                where + " reuseForks=false");
        check(
                TEST_006,
                parallel && threads.endsWith("C") && forks.endsWith("C") && parallelThreads(forks, model.processors),
                where + " CPU-scaled forks and reactor threads");
        var includes = settings.parameter("includes").all("include");
        if (!includes.isEmpty())
            check(
                    TEST_007,
                    includes.stream().allMatch(i -> i.text().matches("[^,]+\\.(kt|groovy)")),
                    where + " source-only includes");
    }

    static boolean parallelThreads(String threads, int processors) {
        if (threads.matches("\\d{1,9}")) return Integer.parseInt(threads) > 1;
        if (!threads.matches("\\d{1,9}(?:\\.\\d{1,9})?C")) return false;
        return Double.parseDouble(threads.substring(0, threads.length() - 1)) * processors >= 2;
    }

    private void cache() {
        var config = model.cache.at("configuration");
        if ("false".equalsIgnoreCase(model.options.getOrDefault("maven.build.cache.enabled", config.get("enabled"))))
            return;
        if (model.options.containsKey("maven.build.cache.configPath")) {
            model.limitations.add("Custom build-cache configuration paths are not followed.");
            return;
        }
        boolean declared = hasCacheExtension(model.extensions)
                || model.projects.stream()
                        .anyMatch(p -> hasCacheExtension(p.pom().at("build", "extensions")));
        if (!declared) {
            boolean profiled = model.projects.stream()
                    .flatMap(p -> p.pom().at("profiles").all("profile").stream())
                    .anyMatch(p -> hasCacheExtension(p.at("build", "extensions")));
            if (!profiled
                    && model.projects.stream()
                            .noneMatch(p ->
                                    !p.property("maven.build.cache.enabled").isBlank())
                    && !model.cache.present()
                    && model.projects.size() > 1
                    && model.projects.stream()
                            .anyMatch(p -> !"pom".equals(p.pom().get("packaging")))
                    && !model.legacyWrapper
                    && model.options.keySet().stream().noneMatch(key -> key.startsWith("maven.build.cache."))
                    && !model.options
                            .getOrDefault("maven.ext.class.path", "")
                            .contains("maven-build-cache-extension")) {
                check(CACHE_005, true, "Multi-module build with no local Apache Maven Build Cache declaration");
            }
            return;
        }
        var cacheProjects = model.projects.stream()
                .filter(p -> !"false".equalsIgnoreCase(p.resolve(p.property("maven.build.cache.enabled"))))
                .toList();
        if (cacheProjects.isEmpty()) return;
        var remote = config.at("remote");
        boolean remoteUrl = !model.options
                .getOrDefault("maven.build.cache.remote.url", remote.get("url"))
                .isBlank();
        check(
                CACHE_003,
                remoteUrl
                        && !enabled("maven.build.cache.skipSave")
                        && !"false"
                                .equalsIgnoreCase(model.options.getOrDefault(
                                        "maven.build.cache.remote.enabled", remote.attributes.get("enabled")))
                        && Boolean.parseBoolean(model.options.getOrDefault(
                                "maven.build.cache.remote.save.enabled", remote.attributes.get("saveToRemote"))),
                "Maven build cache: remote save enabled");
        var controls = model.cache.at("executionControl");
        var modules = cacheProjects.stream()
                .filter(p -> !"pom".equals(p.pom().get("packaging")))
                .toList();
        if (!enabled("maven.build.cache.skipSave")
                && !reconciled(controls, "maven-compiler-plugin", "testCompile", Set.of("skip"))) {
            for (var project : modules) {
                if (Boolean.parseBoolean(project.resolve(project.property("maven.build.cache.skipSave")))) continue;
                String skip = model.options.getOrDefault(
                        "maven.test.skip", project.resolve(project.property("maven.test.skip")));
                check(
                        CACHE_008,
                        Boolean.parseBoolean(skip),
                        project.file() + ": test compilation skipped with cache writes allowed");
            }
        }
        if (enabled("maven.build.cache.skipCache")) return;
        cacheProjects = cacheProjects.stream()
                .filter(p -> !Boolean.parseBoolean(p.resolve(p.property("maven.build.cache.skipCache"))))
                .toList();
        if (cacheProjects.isEmpty()) return;
        modules = cacheProjects.stream()
                .filter(p -> !"pom".equals(p.pom().get("packaging")))
                .toList();
        checkLaunchGoals(controls, cacheProjects);
        if (!modules.isEmpty()) {
            cachedTests(
                    controls,
                    "maven-surefire-plugin",
                    "test",
                    Set.of("skip", "skipExec", "skipTests", "testFailureIgnore"));
        }
        Set<String> failsafeGoals = new HashSet<>();
        for (var p : cacheProjects) {
            for (var e : activeExecutions(p.plugin("maven-failsafe-plugin"))) {
                for (var goal : e.at("goals").all("goal")) failsafeGoals.add(goal.text());
            }
        }
        if (failsafeGoals.contains("integration-test"))
            cachedTests(
                    controls,
                    "maven-failsafe-plugin",
                    "integration-test",
                    Set.of("skip", "skipExec", "skipITs", "skipTests"));
        if (failsafeGoals.contains("verify"))
            cachedTests(
                    controls,
                    "maven-failsafe-plugin",
                    "verify",
                    Set.of("skip", "skipExec", "skipITs", "skipTests", "testFailureIgnore"));
        if (!modules.isEmpty()
                && (always(controls, "maven-surefire-plugin", "test")
                        || (failsafeGoals.contains("integration-test")
                                && always(controls, "maven-failsafe-plugin", "integration-test")))) {
            checkTestOutputs(config, controls);
        }
        if (!enabled("maven.install.skip") && !executionOverride(controls, "maven-install-plugin")) {
            check(
                    CACHE_002,
                    !always(controls, "maven-install-plugin", "install"),
                    "Maven build cache: install may be skipped on a cache hit");
        }
        for (var plugin : model.cache.at("input", "plugins").all("plugin")) {
            if (Set.of("maven-surefire-plugin", "maven-failsafe-plugin")
                    .contains(plugin.attributes.getOrDefault("artifactId", ""))) {
                check(
                        CACHE_004,
                        plugin.at("effectivePom", "excludeProperties").all("excludeProperty").stream()
                                .anyMatch(e -> "argLine".equals(e.text())),
                        CACHE + ": argLine excluded");
            }
        }
        if (modules.stream().anyMatch(p -> !Boolean.parseBoolean(p.resolve(p.property("maven.build.cache.skipSave"))))
                && !enabled("maven.build.cache.skipSave")
                && List.of(CACHE_001, CACHE_002, CACHE_003, CACHE_004, CACHE_006, CACHE_008, CACHE_009, TEST_002)
                        .stream()
                        .allMatch(rule -> checks.getOrDefault(rule, Set.of()).isEmpty())) {
            check(CACHE_007, true, "Local build cache declared; actual hits require an observed build");
        }
    }

    private void checkLaunchGoals(MavenDoctorModel.Node controls, List<MavenDoctorModel.Project> projects) {
        if ("false".equalsIgnoreCase(model.options.get("maven.build.cache.cacheSingleGoal"))) return;
        boolean coreExtension = cachesSingleGoals(model.extensions, model.projects.get(0));
        for (var project : projects) {
            if (!coreExtension && !cachesSingleGoals(project.pom().at("build", "extensions"), project)) continue;
            for (var plugin : project.plugins()) {
                String group = project.resolve(plugin.get("groupId"));
                String id = plugin.get("artifactId");
                String goal;
                if ("org.springframework.boot".equals(group) && "spring-boot-maven-plugin".equals(id)) goal = "run";
                else if (Set.of("io.quarkus", "io.quarkus.platform").contains(group)
                        && "quarkus-maven-plugin".equals(id)) goal = "dev";
                else continue;
                boolean forced = always(controls, group, id, goal)
                        || controls.at("runAlways", "executions").all("execution").stream()
                                .anyMatch(e -> matches(e, group, id)
                                        && e.at("execIds").all("execId").stream()
                                                .anyMatch(item -> "default-cli".equals(item.text())));
                check(
                        CACHE_009,
                        !forced,
                        project.file() + ":" + plugin.line + ": " + id + ":" + goal + " can be cached");
            }
        }
    }

    private static boolean cachesSingleGoals(MavenDoctorModel.Node extensions, MavenDoctorModel.Project project) {
        return extensions.all("extension").stream()
                .anyMatch(e -> isCacheExtension(e)
                        && project.resolve(e.get("version")).matches("1\\.(?:[3-9]|[1-9][0-9]+)\\.[0-9]+"));
    }

    private void checkTestOutputs(MavenDoctorModel.Node config, MavenDoctorModel.Node controls) {
        var directories = config.at("attachedOutputs", "dirNames").all("dirName").stream()
                .map(MavenDoctorModel.Node::text)
                .toList();
        boolean disabled = "false".equalsIgnoreCase(model.options.get("maven.build.cache.cacheCompile"))
                || "false".equalsIgnoreCase(model.options.get("maven.build.cache.restoreGeneratedSources"));
        if (!always(controls, "maven-compiler-plugin", "testCompile")
                && !executionOverride(controls, "maven-compiler-plugin")) {
            check(
                    CACHE_006,
                    disabled || !directories.contains("test-classes"),
                    CACHE + ": forced tests without restored test-classes");
        }
    }

    private static boolean hasCacheExtension(MavenDoctorModel.Node extensions) {
        return extensions.all("extension").stream().anyMatch(MavenDoctorScanner::isCacheExtension);
    }

    private static boolean isCacheExtension(MavenDoctorModel.Node extension) {
        return "org.apache.maven.extensions".equals(extension.get("groupId"))
                && "maven-build-cache-extension".equals(extension.get("artifactId"));
    }

    private void cachedTests(MavenDoctorModel.Node controls, String id, String goal, Set<String> required) {
        if (executionOverride(controls, id)) return;
        check(
                CACHE_001,
                !always(controls, id, goal) && !reconciled(controls, id, goal, required),
                "Maven build cache: no complete skip reconciliation or forced execution for " + id + ":" + goal);
    }

    private static boolean reconciled(MavenDoctorModel.Node controls, String id, String goal, Set<String> required) {
        var plugin = controls.at("reconcile", "plugins").all("plugin").stream()
                .filter(n -> matches(n, id) && goal.equals(n.attributes.get("goal")))
                .findFirst()
                .orElse(MavenDoctorModel.Node.EMPTY);
        Set<String> tracked = new HashSet<>();
        for (var key : plugin.at("reconciles").all("reconcile")) {
            if ("true".equals(key.attributes.getOrDefault("skipValue", "true")))
                tracked.add(key.attributes.get("propertyName"));
        }
        return tracked.containsAll(required);
    }

    private static boolean matches(MavenDoctorModel.Node node, String id) {
        return matches(node, "org.apache.maven.plugins", id);
    }

    private static boolean matches(MavenDoctorModel.Node node, String group, String id) {
        return id.equals(node.attributes.get("artifactId"))
                && group.equals(node.attributes.getOrDefault("groupId", group));
    }

    private boolean executionOverride(MavenDoctorModel.Node controls, String id) {
        if (controls.at("runAlways", "executions").all("execution").stream().noneMatch(n -> matches(n, id)))
            return false;
        model.limitations.add("Execution-specific build-cache overrides need an effective Maven execution plan.");
        return true;
    }

    private boolean always(MavenDoctorModel.Node controls, String id, String goal) {
        return always(controls, "org.apache.maven.plugins", id, goal);
    }

    private boolean always(MavenDoctorModel.Node controls, String group, String id, String goal) {
        String overrides = model.options.getOrDefault("maven.build.cache.alwaysRunPlugins", "");
        if (Arrays.stream(overrides.split(","))
                .anyMatch(key -> key.equals(id) || key.equals(id + ":*") || key.equals(id + ":" + goal))) return true;
        var run = controls.at("runAlways");
        return run.at("plugins").all("plugin").stream().anyMatch(p -> matches(p, group, id))
                || run.at("goalsLists").all("goalsList").stream()
                        .anyMatch(p -> matches(p, group, id)
                                && p.at("goals").all("goal").stream().anyMatch(g -> goal.equals(g.text())));
    }
}
