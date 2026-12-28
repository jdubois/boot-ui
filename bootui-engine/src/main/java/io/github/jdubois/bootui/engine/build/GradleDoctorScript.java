package io.github.jdubois.bootui.engine.build;

import static io.github.jdubois.bootui.engine.build.GradleDoctorRules.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Checks literal declarations only. Cross-file conclusions wait for settings and convention scripts. */
final class GradleDoctorScript extends GradleDoctorScriptTokens {
    private record Site(String file, int line, String key) {}

    private static final class Facts {
        final List<Site> floating = new ArrayList<>();
        final List<Site> snapshots = new ArrayList<>();
        Site locking;
        Site boot;
        String bootVersion;
        boolean quarkus;
        boolean opaque;
        Site bom;
        Site java;
        Site toolchain;
        Site baseline;
        int javaVersion = Integer.MAX_VALUE;
        Site tests;
        Site projectRepositories;
        final List<Site> local = new ArrayList<>();
        boolean unrestricted;
        boolean junit;
        boolean computedJunit;
        boolean crossProject;
        boolean crossProjectLocking;
        boolean allProjectsLocking;
        boolean resolver;
        boolean managed;
        boolean named;
        boolean archives;
        boolean computedName;
        boolean computedToolchain;
        final Set<String> plugins = new LinkedHashSet<>();
        final Map<GradleDoctorRules, List<Site>> absent = new EnumMap<>(GradleDoctorRules.class);

        void applyConvention(Facts plugin) {
            if (plugin == null) {
                opaque = true;
                return;
            }
            junit |= plugin.junit;
            computedJunit |= plugin.computedJunit;
            opaque |= plugin.opaque || !plugin.plugins.isEmpty();
            quarkus |= plugin.quarkus;
            computedToolchain |= plugin.computedToolchain;
            if (toolchain == null) toolchain = plugin.toolchain;
            if (locking == null) locking = plugin.locking;
            if (tests == null) tests = plugin.tests;
            if (java == null) java = plugin.java;
            if (boot == null) {
                boot = plugin.boot;
                bootVersion = plugin.bootVersion;
            }
            if (baseline == null) {
                baseline = plugin.baseline;
                javaVersion = plugin.javaVersion;
            }
        }
    }

    private final GradleDoctorModel model;
    private final Facts facts;
    private final String file;
    private final boolean settings;
    private final Map<Integer, Integer> repositories = new HashMap<>();
    private final Set<Integer> filtered = new HashSet<>();
    private final Set<Integer> locals = new HashSet<>();
    private final Map<Integer, String> suites = new HashMap<>();
    private final Set<Integer> customTests = new HashSet<>();
    private final Set<Integer> configured = new HashSet<>();
    private final Set<String> attached = new HashSet<>();
    private final Set<Integer> buildInfo = new HashSet<>();
    private final Set<Integer> excluded = new HashSet<>();
    private final Set<Integer> projectBlocks = new HashSet<>();
    private boolean computedGate;

    private GradleDoctorScript(GradleDoctorModel model, Facts facts, String file) throws IOException {
        super(model.files.get(file), file);
        this.model = model;
        this.facts = facts;
        this.file = file;
        settings = file.equals("settings.gradle") || file.equals("settings.gradle.kts");
    }

    record Layout(Map<String, Integer> projects, boolean buildLogic, boolean computed, boolean remapped) {}

    static Layout layout(String source, String file) throws IOException {
        var tokens = new GradleDoctorScriptTokens(source, file);
        Map<String, Integer> projects = new LinkedHashMap<>();
        boolean buildLogic = false;
        boolean computed = false;
        boolean remapped = false;
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.at(i, "includeFlat")) computed = true;
            if (tokens.at(i, "projectDir", "=")
                    || tokens.at(i, "setProjectDir", "(")
                    || tokens.at(i, "buildFileName", "=")
                    || tokens.at(i, "setBuildFileName", "(")) remapped = true;
            boolean composite = tokens.at(i, "includeBuild");
            if ((!tokens.at(i, "include") && !composite) || tokens.at(i - 1, ".")) continue;
            int parent = tokens.parent(i);
            if (tokens.conditional(i) || parent >= 0 && !(composite && tokens.inside(i, "pluginManagement"))) {
                computed = true;
                continue;
            }
            int arg = i + 1;
            boolean call = tokens.at(arg, "(");
            if (call) arg++;
            while (arg < tokens.size() && !tokens.at(arg, ")")) {
                String name = tokens.literal(arg);
                if (name == null
                        || !(tokens.at(arg + 1, ",") || (call ? tokens.at(arg + 1, ")") : tokens.end(arg + 1)))) {
                    computed = true;
                    if (!call) break;
                    while (arg < tokens.pair(i + 1) && !(tokens.at(arg, ",") && tokens.parent(arg) == i + 1)) arg++;
                    arg++;
                    if (arg >= tokens.pair(i + 1)) break;
                    continue;
                }
                if (composite) {
                    if (name.equals("build-logic")) buildLogic = true;
                    else computed = true;
                } else {
                    String path = name.startsWith(":") ? name.substring(1) : name;
                    if (path.isBlank()
                            || path.length() > 180
                            || path.contains("::")
                            || path.endsWith(":")
                            || path.startsWith(":")
                            || !path.matches("[a-zA-Z0-9_.:-]+")) {
                        computed = true;
                    } else {
                        // include(":services:app") also creates the intermediate :services project.
                        for (int end = path.indexOf(':'); ; end = path.indexOf(':', end + 1)) {
                            projects.putIfAbsent(end < 0 ? path : path.substring(0, end), tokens.line(arg));
                            if (projects.size() >= GradleWorkspace.MAX_PROJECTS)
                                throw new IOException("Too many Gradle projects.");
                            if (end < 0) break;
                        }
                    }
                }
                if (!tokens.at(arg + 1, ",")) break;
                arg += 2;
            }
        }
        return new Layout(projects, buildLogic, computed, remapped);
    }

    static boolean floating(String version) {
        if (version == null || version.isEmpty()) return false;
        return version.endsWith("+")
                || version.equals("latest.release")
                || version.equals("latest.integration")
                || "[()]".indexOf(version.charAt(0)) >= 0 && version.contains(",");
    }

    static void scan(GradleDoctorModel model) throws IOException {
        Facts settings = new Facts();
        Map<String, Facts> projects = new LinkedHashMap<>();
        Map<String, Facts> conventions = new HashMap<>();
        String settingsFile = "settings.gradle";
        String root = "build.gradle";
        boolean archives = false;
        boolean unrestricted = false;
        boolean local = false;
        for (String file : model.files.keySet()) {
            if (!script(file)) continue;
            if (file.equals("build.gradle.kts")) root = file;
            if (file.equals("settings.gradle.kts")) settingsFile = file;
            boolean project = model.projectScripts.contains(file);
            Facts facts = GradleWorkspace.SETTINGS.contains(file) ? settings : new Facts();
            new GradleDoctorScript(model, facts, file).inspect();
            if (project) {
                projects.put(file, facts);
            } else if (file.contains("/src/main/") && (file.endsWith(".gradle") || file.endsWith(".gradle.kts"))) {
                String id = file.substring(file.lastIndexOf('/') + 1, file.lastIndexOf(".gradle"));
                conventions.put(id, facts);
            } else {
                facts.floating.forEach(site -> check(model, MODEL_002, true, site));
            }
            archives |= facts.archives;
            unrestricted |= facts.unrestricted;
            local |= !facts.local.isEmpty();
            facts.local.forEach(site -> check(model, REPOSITORY_101, true, site));
            if (!project) finishLocal(model, facts);
        }
        settings.opaque |= !settings.plugins.isEmpty();
        if (local && !unrestricted) model.low(REPOSITORY_101);
        if (settings.computedName || !settings.named && (settings.opaque || model.opaque)) model.skip(STRUCTURE_004);
        else model.check(STRUCTURE_004, !settings.named, settingsFile, 1, "rootProject.name");
        if (model.unverifiedRoot || model.hasBuildSrc && !model.buildLogic && model.computedIncludes)
            model.skip(STRUCTURE_005);
        else model.check(STRUCTURE_005, model.hasBuildSrc && !model.buildLogic, settingsFile, 1, "includeBuild");
        boolean opaque = model.opaque || settings.opaque;
        boolean crossProject = projects.values().stream().anyMatch(facts -> facts.crossProject);
        model.crossProjectLocking = projects.values().stream().anyMatch(facts -> facts.crossProjectLocking);
        if (crossProject) model.limit("Cross-project configuration cannot be attributed to individual projects.");
        for (var entry : projects.entrySet()) {
            var facts = entry.getValue();
            for (String id : facts.plugins) facts.applyConvention(conventions.get(id));
            facts.opaque |= model.opaque
                    || settings.opaque
                    || crossProject && entry.getKey().contains("/");
            opaque |= facts.opaque;
            finishProject(model, entry.getKey(), facts, settings, conventions);
        }
        if (opaque) model.limit("External plugins and build logic are not evaluated.");
        if (!archives && model.major > 0 && model.major < 9) {
            if (opaque) model.skip(MODEL_005);
            else model.tip(MODEL_005, root, 1, "archive tasks");
        }
    }

    private static void finishLocal(GradleDoctorModel model, Facts facts) {
        facts.absent.forEach((rule, sites) -> {
            if (facts.opaque) model.skip(rule);
            else sites.forEach(site -> check(model, rule, true, site));
        });
    }

    private static void finishProject(
            GradleDoctorModel model, String file, Facts facts, Facts settings, Map<String, Facts> conventions)
            throws IOException {
        finishLocal(model, facts);
        if (facts.projectRepositories != null) {
            missing(model, facts, REPOSITORY_104, settings.managed, facts.projectRepositories);
        }
        if (facts.tests != null) {
            if (!facts.junit && facts.computedJunit) model.skip(TEST_101);
            else missing(model, facts, TEST_101, facts.junit || facts.quarkus, facts.tests);
        }
        String lock = file.substring(0, file.lastIndexOf('/') + 1) + "gradle.lockfile";
        boolean locked = facts.locking != null && model.files.containsKey(lock);
        if (facts.locking != null) {
            check(model, SUPPLY_006, !locked, facts.locking);
            model.locking = true;
        }
        if (locked) model.lockedProjects++;
        boolean uncertainLock =
                model.crossProjectLocking && !locked && (file.contains("/") || facts.allProjectsLocking);
        checkVersions(model, facts, locked, uncertainLock, facts.locking != null);
        for (String id : facts.plugins) {
            var plugin = conventions.get(id);
            if (plugin != null) checkVersions(model, plugin, locked, uncertainLock, facts.locking != null);
        }
        if (facts.computedToolchain) model.skip(TOOLCHAIN_001);
        else if (facts.java != null) missing(model, facts, TOOLCHAIN_001, facts.toolchain != null, facts.java);
        if (facts.toolchain != null) missing(model, facts, TOOLCHAIN_002, settings.resolver, facts.toolchain);
        if (facts.bom != null && !facts.quarkus && !model.quarkus) check(model, FRAMEWORK_005, true, facts.bom);
        if (facts.boot != null) {
            String version = facts.bootVersion == null ? settings.bootVersion : facts.bootVersion;
            GradleDoctorModel.Floor floor = version == null ? null : model.floor(version);
            if (floor != null) {
                if (model.major > 0)
                    check(model, FRAMEWORK_001, older(model.gradleVersion, floor.gradle()), facts.boot);
                if (facts.baseline != null)
                    check(model, FRAMEWORK_002, facts.javaVersion < floor.java(), facts.baseline);
            } else {
                model.skip(FRAMEWORK_001);
                model.skip(FRAMEWORK_002);
                model.limit("Spring Boot requirements need a recognized literal plugin version.");
            }
        }
    }

    private static void checkVersions(
            GradleDoctorModel model, Facts declarations, boolean locked, boolean uncertainLock, boolean locking) {
        if (uncertainLock && !declarations.floating.isEmpty()) model.skip(MODEL_002);
        else declarations.floating.forEach(site -> check(model, MODEL_002, !locked, site));
        if (uncertainLock && !declarations.snapshots.isEmpty()) model.skip(SUPPLY_007);
        else declarations.snapshots.forEach(site -> check(model, SUPPLY_007, locking, site));
    }

    private static boolean script(String file) {
        return file.endsWith(".gradle") || file.endsWith(".kts") || file.endsWith(".kt") || file.endsWith(".groovy");
    }

    private static boolean older(String actual, String minimum) {
        String[] a = actual.split("[.-]", 4);
        String[] b = minimum.split("\\.", 4);
        for (int i = 0; i < b.length; i++) {
            int n = i < a.length ? number(a[i]) : 0;
            int m = number(b[i]);
            if (n != m) return n < m;
        }
        return false;
    }

    private static int number(String text) {
        if (text == null || text.isEmpty() || text.length() > 9 || !text.chars().allMatch(Character::isDigit))
            return -1;
        return Integer.parseInt(text);
    }

    private static void missing(
            GradleDoctorModel model, Facts facts, GradleDoctorRules rule, boolean present, Site site) {
        if (!present && facts.opaque) model.skip(rule);
        else check(model, rule, !present, site);
    }

    private static void check(GradleDoctorModel model, GradleDoctorRules rule, boolean problem, Site site) {
        model.check(rule, problem, site.file(), site.line(), site.key());
    }

    private Site site(int i, String key) {
        return new Site(file, line(i), key);
    }

    private void check(GradleDoctorRules rule, boolean problem, int i, String key) {
        model.check(rule, problem, file, line(i), key);
    }

    // A plugin declared later in the same project can supply the missing configuration.
    private void require(GradleDoctorRules rule, boolean present, Site site) {
        if (present) check(model, rule, false, site);
        else {
            List<Site> sites = facts.absent.computeIfAbsent(rule, ignored -> new ArrayList<>());
            if (sites.size() < 1000) sites.add(site);
            else model.limit("Only the first 1000 locations per rule were collected.");
        }
    }

    private void bool(GradleDoctorRules rule, int i, boolean risk, String key) {
        String v = code(value(i));
        if (!conditional(i) && (v.equals("true") || v.equals("false")))
            check(rule, Boolean.parseBoolean(v) == risk, i, key);
        else model.skip(rule);
    }

    private void inspect() {
        for (int i = 0; i < size(); i++) {
            switch (code(i)) {
                case "plugins" -> {
                    if (at(i + 1, "{")) plugins(i + 1);
                }
                case "apply" -> apply(i);
                case "rootProject" -> {
                    if (settings && at(i + 1, ".", "name", "=")) {
                        if (literal(value(i + 2)) == null) {
                            facts.computedName = true;
                            model.skip(STRUCTURE_004);
                        } else facts.named = true;
                    }
                }
                case "allprojects", "subprojects" -> {
                    if (at(i + 1, "{")) {
                        facts.crossProject = true;
                        projectBlocks.add(i + 1);
                        check(STRUCTURE_001, true, i, "cross-project configuration");
                    }
                }
                case "configure", "project" -> {
                    if (at(i + 1, "(")
                            && at(pair(i + 1) + 1, "{")
                            && (at(i, "project") || at(i + 2, "subprojects") || at(i + 2, "allprojects"))) {
                        facts.crossProject = true;
                        projectBlocks.add(pair(i + 1) + 1);
                    }
                }
                case "afterEvaluate" -> {
                    if (call(i)) check(STRUCTURE_002, true, i, "afterEvaluate");
                }
                case "create", "all", "whenTaskAdded", "getByName" -> {
                    if (tasks(i) && call(i)) check(STRUCTURE_006, true, i, "eager task API");
                }
                case "task", "register", "registering" -> registration(i);
                case "dependsOn" -> gate(i);
                case "testClassesDirs", "classpath" -> {
                    for (int p = parent(i); p >= 0; p = parent(p)) {
                        if (customTests.contains(p)) configured.add(p);
                    }
                }
                case "useJUnitPlatform", "useJUnitJupiter", "useJUnit", "useTestNG" -> {
                    if (call(i)) {
                        if (conditional(i) || crossProject(i)) facts.computedJunit = true;
                        else facts.junit = true;
                    }
                }
                case "ignoreFailures",
                        "isIgnoreFailures",
                        "enabled",
                        "isEnabled",
                        "failOnNoDiscoveredTests",
                        "isFailOnNoDiscoveredTests",
                        "onlyIf",
                        "forkEvery" -> tests(i);
                case "isPreserveFileTimestamps",
                        "preserveFileTimestamps",
                        "isReproducibleFileOrder",
                        "reproducibleFileOrder",
                        "useFileSystemPermissions" -> archive(i);
                case "cacheDynamicVersionsFor", "cacheChangingModulesFor" -> refresh(i);
                case "dependencies" -> {
                    if (at(i + 1, "{")) dependencies(i + 1);
                }
                case "activateDependencyLocking", "lockAllConfigurations" -> {
                    if (crossProject(i)) {
                        facts.crossProjectLocking = true;
                        facts.allProjectsLocking |= inside(i, "allprojects") || inside(i, "configure");
                        model.skip(SUPPLY_006);
                        model.skip(SUPPLY_007);
                    } else if (at(i + 1, "(", ")") && !conditional(i)) facts.locking = site(i, "dependency locking");
                    else model.skip(SUPPLY_006);
                }
                case "LockMode" -> {
                    if (at(i + 1, ".", "LENIENT") && end(i + 3)) check(SUPPLY_007, true, i, "lockMode");
                }
                case "dependencyResolutionManagement" -> {
                    if (settings && at(i + 1, "{")) facts.managed = true;
                }
                case "maven",
                        "mavenLocal",
                        "mavenCentral",
                        "ivy",
                        "google",
                        "gradlePluginPortal",
                        "jcenter",
                        "flatDir" -> repository(i);
                case "content", "exclusiveContent", "includeGroup" -> content(i);
                case "allowInsecureProtocol", "isAllowInsecureProtocol" -> {
                    if (inside(i, "repositories")) bool(REPOSITORY_102, i, true, "allowInsecureProtocol");
                }
                case "url", "setUrl" -> {
                    if (inside(i, "repositories")) url(i);
                }
                case "password", "token", "key", "secret", "secretKey", "accessKey", "accessToken", "value" ->
                    secret(i);
                case "push", "isPush" -> {
                    if (remote(i)) bool(CACHE_003, i, true, "push");
                }
                case "allowUntrustedServer", "isAllowUntrustedServer" -> {
                    if (remote(i) || inside(i, "develocity")) bool(CACHE_101, i, true, "allowUntrustedServer");
                }
                case "toolchain", "sourceCompatibility", "targetCompatibility", "languageVersion", "release" -> java(i);
                case "buildInfo", "excludes", "exclude", "time" -> buildInfo(i);
                case "exec", "javaexec", "jvmTarget", "removeUnusedEntriesAfterDays", "<string>" -> upgrade(i);
                default -> {}
            }
        }
        if (!locals.isEmpty()) facts.unrestricted = true;
        for (var entry : repositories.entrySet()) {
            int p = entry.getKey();
            if (entry.getValue() > 1) {
                require(REPOSITORY_105, filtered.contains(p), site(p, "repositories"));
            }
        }
        for (int i : buildInfo) require(FRAMEWORK_004, excluded.contains(i), site(i, "buildInfo"));
        for (var entry : suites.entrySet()) {
            int p = entry.getKey();
            if (computedGate && !attached.contains(entry.getValue())) model.skip(TEST_009);
            else require(TEST_009, attached.contains(entry.getValue()), site(p, "test suite"));
            if (customTests.contains(p)) require(TEST_102, configured.contains(p), site(p, "Test"));
        }
    }

    private boolean call(int i) {
        return at(i + 1, "(") || at(i + 1, "{") || at(i + 1, "<");
    }

    private boolean crossProject(int i) {
        for (int p = parent(i); p >= 0; p = parent(p)) {
            if (projectBlocks.contains(p)) return true;
        }
        return false;
    }

    private boolean tasks(int i) {
        return at(i - 2, "tasks", ".") || inside(i, "tasks");
    }

    private void plugins(int brace) {
        for (int i = brace + 1; i < pair(brace); i++) {
            if (at(i, "libs", ".") && file.endsWith(".kts") && !at(i + 2, "plugins") && !at(i + 2, "versions")) {
                removed(9, i, "catalog accessor in plugins");
            }
            if (parent(i) != brace) continue;
            if (at(i, "alias")) {
                boolean call = at(i + 1, "(");
                int start = call ? i + 2 : i + 1;
                int last = start + 5;
                while (at(last, ".")) last += 2;
                String alias = at(start, "libs", ".", "plugins", ".")
                                && (call ? last == pair(i + 1) : end(last) || at(last, "apply"))
                        ? accessor(start + 4, last)
                        : "";
                plugin(i, model.aliases.get(alias), model.versions.get(alias), call ? pair(i + 1) + 1 : last);
            } else if (at(i, "id") || at(i, "kotlin")) {
                int arg = at(i + 1, "(") ? i + 2 : i + 1;
                int next = at(i + 1, "(") ? pair(i + 1) + 1 : i + 2;
                String id = literal(arg);
                if (at(i + 1, "(") && pair(i + 1) != arg + 1 || at(next, "+")) id = null;
                if (id != null && at(i, "kotlin")) id = "org.jetbrains.kotlin." + id;
                if (at(next, ".")) next++;
                String version = null;
                if (at(next, "version")) {
                    int v = at(next + 1, "(") ? next + 2 : next + 1;
                    if (end(v + 1) || at(v + 1, "apply")) version = literal(v);
                    if (version == null) {
                        version = "";
                        model.skip(MODEL_002);
                    } else version(v, version, false);
                    next = at(next + 1, "(") ? pair(next + 1) + 1 : next + 2;
                }
                plugin(i, id, version, next);
            }
        }
    }

    private String accessor(int i, int end) {
        StringBuilder key = new StringBuilder();
        for (; i < end; i++) {
            if (at(i, "<string>") || key.length() > 256) return "";
            key.append(code(i));
        }
        return key.toString();
    }

    private void plugin(int i, String id, String version, int next) {
        if (at(next, ".")) next++;
        if (inside(i, "pluginManagement")) {
            if (settings && "org.springframework.boot".equals(id) && !conditional(i)) facts.bootVersion = version;
            return;
        }
        if (at(next, "apply", "false") || at(next, "apply", "(", "false", ")")) return;
        if (id == null) {
            facts.opaque = true;
            model.skip(MODEL_002);
            return;
        }
        if (id.equals("org.springframework.boot")) {
            facts.boot = site(i, "Spring Boot plugin");
            facts.bootVersion = version;
        } else if (id.equals("io.quarkus")) facts.quarkus = true;
        else if (settings && id.contains("toolchain") && id.contains("resolver")) facts.resolver = true;
        else if (!id.equals("io.spring.dependency-management")
                && !id.startsWith("org.gradle.")
                && !id.equals("com.gradle.develocity")
                && !Set.of(
                                "java",
                                "java-library",
                                "application",
                                "org.jetbrains.kotlin.jvm",
                                "base",
                                "jacoco",
                                "checkstyle",
                                "pmd",
                                "maven-publish",
                                "signing",
                                "jvm-test-suite",
                                "java-test-fixtures",
                                "java-gradle-plugin",
                                "groovy",
                                "scala",
                                "war",
                                "idea",
                                "eclipse")
                        .contains(id)) {
            facts.plugins.add(id);
        }
    }

    private void apply(int i) {
        int p = at(i + 1, "(") ? i + 2 : i + 1;
        if (!at(p, "plugin") || !(at(p + 1, ":") || at(p + 1, "="))) {
            if (at(p, "from") || at(i + 1, "<") || at(i + 1, "{") || at(i - 2, "pluginManager", "."))
                facts.opaque = true;
            return;
        }
        String id = end(p + 3) ? literal(p + 2) : null;
        if (id == null) model.skip(STRUCTURE_003);
        else check(STRUCTURE_003, !id.equals("io.spring.dependency-management"), i, "apply plugin");
        plugin(i, id, null, p + 3);
    }

    private void version(int i, String version, boolean library) {
        if (crossProject(i)) {
            if (floating(version)) model.skip(MODEL_002);
            if (library && version.endsWith("-SNAPSHOT")) model.skip(SUPPLY_007);
            return;
        }
        if (floating(version)) facts.floating.add(site(i, library ? "dependency version" : "plugin version"));
        else check(MODEL_002, false, i, "version");
        if (library && version.endsWith("-SNAPSHOT")) facts.snapshots.add(site(i, "dependency version"));
    }

    private void dependencies(int brace) {
        for (int i = brace + 1; i < pair(brace); i++) {
            if (parent(i) != brace || code(i).isEmpty() || !Character.isJavaIdentifierStart(code(i).charAt(0)))
                continue;
            String configuration = code(i);
            if (configuration.equals("exclude") || at(i - 1, ".") || at(i + 1, "{")) continue;
            int start = at(i + 1, "(") ? i + 2 : i + 1;
            if (!(at(i + 1, "(")
                    || at(start, "<string>")
                    || at(start, "group")
                    || at(start, "libs")
                    || at(start, "platform")
                    || at(start, "enforcedPlatform"))) continue;
            if (configuration.equals("classpath") && inside(i, "buildscript")) {
                check(STRUCTURE_003, true, i, "buildscript classpath");
            }
            if (Set.of("compile", "runtime", "testCompile", "testRuntime").contains(configuration)) {
                removed(7, i, "legacy dependency configuration");
            }
            if (at(start, "group") && (at(start + 1, "=") || at(start + 1, ":"))) {
                namedDependency(start, configuration);
                continue;
            }
            if (at(start, "project") || at(start, "files") || at(start, "fileTree")) continue;
            boolean enforced = at(start, "enforcedPlatform");
            if (enforced || at(start, "platform")) start += at(start + 1, "(") ? 2 : 1;
            String coordinate = null;
            if (at(start, "libs", ".")) {
                int last = start + 3;
                while (at(last, ".")) last += 2;
                if (end(last)) coordinate = model.libraries.get(accessor(start + 2, last));
            } else if (end(start + 1)) coordinate = literal(start);
            if (coordinate == null) {
                model.skip(MODEL_002);
                if (enforced) model.skip(FRAMEWORK_005);
                continue;
            }
            while (true) {
                String[] parts = coordinate.split(":", 4);
                if (parts.length >= 2) {
                    if (parts.length > 2) version(start, parts[2], true);
                    dependency(i, configuration, parts[0], parts[1], enforced);
                }
                if (!at(start + 1, ",") || at(start + 2, ")")) break;
                start += 2;
                coordinate = literal(start);
                if (coordinate == null || !end(start + 1)) {
                    model.skip(MODEL_002);
                    break;
                }
            }
        }
    }

    private void namedDependency(int i, String configuration) {
        int name = i + 4;
        int version = name + 4;
        if (!at(i + 3, ",", "name") || !at(name + 3, ",", "version")) return;
        check(MODEL_102, true, i, "named dependency arguments");
        if (literal(version + 2) != null && end(version + 3)) version(version, literal(version + 2), true);
        else model.skip(MODEL_002);
        if (literal(i + 2) != null && literal(name + 2) != null) {
            dependency(i, configuration, literal(i + 2), literal(name + 2), false);
        }
    }

    private void dependency(int i, String configuration, String group, String name, boolean enforced) {
        if (configuration.startsWith("test")
                && (group.equals("org.junit.jupiter")
                        || group.equals("org.springframework.boot") && name.equals("spring-boot-starter-test")
                        || group.equals("io.quarkus") && name.startsWith("quarkus-junit"))) {
            facts.tests = site(i, "test dependency");
        }
        if (group.equals("org.springframework.boot")) {
            if (name.equals("spring-boot-devtools")) {
                check(
                        FRAMEWORK_003,
                        !configuration.equals("developmentOnly") && !configuration.equals("testAndDevelopmentOnly"),
                        i,
                        "DevTools dependency");
            }
            if (enforced && name.equals("spring-boot-dependencies")) facts.bom = site(i, "enforcedPlatform");
        }
    }

    private void java(int i) {
        switch (code(i)) {
            case "toolchain" -> {
                if (inside(i, "java") || at(i - 2, "java", ".")) {
                    facts.java = site(i, "Java toolchain");
                    if (at(i + 1, "{") || at(i + 1, ".", "languageVersion")) facts.toolchain = facts.java;
                    else facts.computedToolchain = true;
                }
                return;
            }
            case "sourceCompatibility", "targetCompatibility" -> {
                facts.java = site(i, "Java compatibility");
                return;
            }
            case "languageVersion" -> {
                if (!inside(i, "toolchain") && !at(i - 2, "toolchain", ".")) return;
            }
            case "release" -> {
                if (!inside(i, "options") && !at(i - 2, "options", ".")) return;
            }
            default -> {
                return;
            }
        }
        int arg = at(i + 1, ".", "set", "(") ? i + 4 : i + 2;
        if (at(arg, "JavaLanguageVersion", ".", "of", "(")) arg += 4;
        int value = number(literal(arg) == null ? code(arg) : literal(arg));
        if (value <= 0 || !end(arg + 1) || conditional(i)) model.skip(FRAMEWORK_002);
        else if (value < facts.javaVersion) {
            facts.javaVersion = value;
            facts.baseline = site(i, "Java baseline");
        }
    }

    private void buildInfo(int i) {
        if (!inside(i, "springBoot")) return;
        if (at(i, "buildInfo") && call(i)) {
            int b = at(i + 1, "(") ? pair(i + 1) + 1 : i + 1;
            buildInfo.add(at(b, "{") ? b : i);
            return;
        }
        int b = block(i, "buildInfo");
        if (b < 0) return;
        if (at(i, "time", "=", "null")) excluded.add(b);
        if (at(i, "exclude") || at(i, "excludes")) {
            for (int p = i + 1; p < Math.min(i + 24, pair(b)); p++) {
                if ("time".equals(literal(p))) {
                    excluded.add(b);
                    return;
                }
                if (at(p, ";") || at(p, "}")) break;
            }
            if (literal(value(i)) == null && !at(i + 1, "=", "[") && !at(i + 1, "=", "setOf")) {
                buildInfo.remove(b);
                model.skip(FRAMEWORK_004);
            }
        }
    }

    private void registration(int i) {
        boolean task = at(i, "task");
        boolean delegated = at(i, "registering") && at(i - 1, "by");
        boolean suite = inside(i, "suites");
        if (!task && !delegated && !tasks(i) && !suite) return;
        int args = at(i + 1, "<") ? i + 4 : task && !at(i + 1, "(") ? i + 2 : i + 1;
        if (!at(args, "(")) return;
        if (task && (at(args + 1, "type", ":") || at(args + 3, "type", ":"))) {
            check(STRUCTURE_006, true, i, "task(type:)");
        }
        int type = at(i + 1, "<") ? i + 2 : delegated ? args + 1 : args + 3;
        if (at(type, "type", ":")) type += 2;
        if (!(at(type, "Test") || at(type, "JvmTestSuite"))) return;
        String name = delegated ? code(i - 2) : task && args == i + 2 ? code(i + 1) : literal(args + 1);
        if (name == null || !task && !delegated && !end(args + 2)) {
            model.skip(TEST_009);
            model.skip(TEST_102);
            return;
        }
        if (name.equals("test")) return;
        int b = pair(args) + 1;
        int key = at(b, "{") ? b : i;
        suites.put(key, name);
        if (at(type, "Test") && !suite) customTests.add(key);
    }

    private void gate(int i) {
        if (!context(i, "check")) return;
        int start = at(i + 1, "(") ? i + 2 : i + 1;
        int stop = at(i + 1, "(") ? pair(i + 1) : Math.min(i + 16, size());
        for (int p = start; p < stop; p++) {
            if (at(p, ";") || at(p, "}") || p > start && !at(i + 1, "(") && line(p) != line(i)) break;
            if (literal(p) != null) attached.add(literal(p));
            else if (at(p, "<string>") || at(p, "+") || at(p, "map") || at(p, "filter")) computedGate = true;
            else attached.add(code(p));
        }
    }

    /** Task configuration can use a block, a chained receiver or a typed/named selector. */
    private boolean context(int i, String kind) {
        boolean enabled = at(i, "enabled") || at(i, "isEnabled");
        if (at(i - 1, ".")) {
            if (taskKind(code(i - 2), kind)) return true;
            if (enabled) return false;
        }
        for (int p = parent(i); p >= 0; p = parent(p)) {
            if (!at(p, "{")) continue;
            if (kind.equals("test") && customTests.contains(p)) return true;
            int head = owner(p);
            if (taskKind(code(head), kind)) return true;
            if (at(head, "configureEach") || at(head, "configure") || at(head, "all")) {
                if (!at(head - 1, ".")) continue;
                if (taskKind(code(head - 2), kind)) return true;
                head = owner(head - 1);
            }
            if (at(head, "withType")
                    || at(head, "named")
                    || at(head, "register")
                    || at(head, "getByName")
                    || at(head, "create")) {
                if (taskKind(code(head + 2), kind)
                        || taskKind(literal(head + 2), kind)
                        || at(head + 3, ",") && taskKind(code(head + 4), kind)) return true;
            }
            if (at(head + 1, "(", "type", ":") && taskKind(code(head + 4), kind)) return true;
            if (enabled && !at(head, "if") && !at(head, "else")) return false;
        }
        return false;
    }

    private static boolean taskKind(String name, String kind) {
        if (name == null) return false;
        return switch (kind) {
            case "test" -> name.equals("test") || name.equals("Test") || name.equals("AbstractTestTask");
            case "verification" ->
                name.equals("VerificationTask")
                        || name.startsWith("checkstyle")
                        || name.equals("Checkstyle")
                        || name.startsWith("pmd")
                        || name.equals("Pmd")
                        || name.startsWith("spotbugs")
                        || name.equals("JacocoCoverageVerification");
            case "archive" ->
                switch (name) {
                    case "jar",
                            "Jar",
                            "zip",
                            "Zip",
                            "tar",
                            "Tar",
                            "war",
                            "War",
                            "ear",
                            "Ear",
                            "bootJar",
                            "bootWar",
                            "sourcesJar",
                            "javadocJar",
                            "AbstractArchiveTask" -> true;
                    default -> false;
                };
            default -> name.equals(kind);
        };
    }

    private void tests(int i) {
        if (at(i, "ignoreFailures") || at(i, "isIgnoreFailures")) {
            if (context(i, "test") || context(i, "verification")) bool(TEST_001, i, true, "ignoreFailures");
            return;
        }
        if (!context(i, "test")) return;
        switch (code(i)) {
            case "onlyIf" -> {
                if (at(i + 1, "{", "false", "}")) check(TEST_002, true, i, "onlyIf");
                else if (at(i + 1, "{", "true", "}")) check(TEST_002, false, i, "onlyIf");
                else model.skip(TEST_002);
            }
            case "forkEvery" -> {
                String raw = code(value(i));
                int n = number(raw.endsWith("L") ? raw.substring(0, raw.length() - 1) : raw);
                if (n < 0) model.skip(TEST_005);
                else check(TEST_005, n > 0 && n <= 10, i, "forkEvery");
            }
            case "failOnNoDiscoveredTests", "isFailOnNoDiscoveredTests" ->
                bool(TEST_002, i, false, "failOnNoDiscoveredTests");
            default -> bool(TEST_002, i, false, "enabled");
        }
    }

    private void archive(int i) {
        if (!context(i, "archive")) return;
        facts.archives = true;
        switch (code(i)) {
            case "useFileSystemPermissions" -> {
                if (at(i + 1, "(", ")")) check(MODEL_005, true, i, "useFileSystemPermissions");
            }
            case "isPreserveFileTimestamps", "preserveFileTimestamps" ->
                bool(MODEL_005, i, true, "preserveFileTimestamps");
            default -> bool(MODEL_005, i, false, "reproducibleFileOrder");
        }
    }

    private void refresh(int i) {
        int arg = at(i + 1, "(") ? i + 2 : i + 1;
        int count = number(code(arg));
        int unit = arg + 2;
        String name = literal(unit);
        if (at(unit, "TimeUnit", ".")) {
            unit += 2;
            name = code(unit);
        }
        if (count < 0 || !at(arg + 1, ",") || name == null || !end(unit + 1)) {
            model.skip(SPEED_001);
            return;
        }
        int threshold =
                switch (name.toLowerCase(Locale.ROOT)) {
                    case "millisecond", "milliseconds" -> 60_000;
                    case "second", "seconds" -> 60;
                    case "minute", "minutes" -> 1;
                    case "hour", "hours", "day", "days" -> 0;
                    default -> -1;
                };
        if (threshold < 0) model.skip(SPEED_001);
        else check(SPEED_001, count <= threshold, i, "dependency cache duration");
    }

    private void repository(int i) {
        if (!call(i)) return;
        int p = block(i, "repositories");
        if (p >= 0 && !inside(i, "publishing")) {
            repositories.merge(p, 1, Integer::sum);
            if ((file.endsWith("build.gradle") || file.endsWith("build.gradle.kts"))
                    && !inside(i, "buildscript")
                    && !inside(i, "pluginManagement")) {
                facts.projectRepositories = site(p, "repositories");
            }
        }
        if (at(i, "mavenLocal")) {
            int b = at(i + 1, "(") ? pair(i + 1) + 1 : i + 1;
            facts.local.add(site(i, "mavenLocal"));
            if (at(b, "{")) locals.add(b);
            else facts.unrestricted = true;
        } else if (at(i, "jcenter")) removed(9, i, "jcenter");
        else if (at(i, "flatDir")) check(REPOSITORY_106, true, i, "flatDir");
        else if (at(i + 1, "(") && (at(i, "maven") || at(i, "ivy")) && !at(i + 2, "url")) url(i);
    }

    private void content(int i) {
        int p = block(i, "repositories");
        if (at(i, "includeGroup")) {
            if (inside(i, "content") && literal(value(i)) != null) locals.remove(block(i, "mavenLocal"));
        } else if (p >= 0 && at(i + 1, "{")) filtered.add(p);
    }

    private void url(int i) {
        int arg = at(i + 1, "=") || at(i + 1, "(") ? i + 2 : i + 1;
        boolean wrapped = at(arg, "uri", "(") || at(arg, "URI", "(");
        if (wrapped) arg += 2;
        if (literal(arg) == null || !end(arg + 1) || wrapped && !end(arg + 2)) model.skip(REPOSITORY_102);
        else check(REPOSITORY_102, literal(arg).regionMatches(true, 0, "http://", 0, 7), i, "repository URL");
    }

    private boolean remote(int i) {
        return inside(i, "remote") && inside(i, "buildCache");
    }

    private void secret(int i) {
        boolean cache = remote(i);
        if (!cache && !inside(i, "credentials")) return;
        GradleDoctorRules rule = cache ? CACHE_102 : REPOSITORY_103;
        String secret = literal(value(i));
        if (secret == null) model.skip(rule);
        else check(rule, !secret.isBlank(), i, "credentials");
    }

    private void upgrade(int i) {
        switch (code(i)) {
            case "exec", "javaexec" -> {
                if (call(i)
                        && !at(i - 1, "fun")
                        && !at(i - 1, "def")
                        && !at(i - 1, "void")
                        && (!at(i - 1, ".") || at(i - 2, "project"))) removed(9, i, "project execution");
            }
            case "jvmTarget" -> {
                if (inside(i, "kotlinDslPluginOptions") || at(i - 2, "kotlinDslPluginOptions", ".")) {
                    removed(9, i, "kotlinDslPluginOptions.jvmTarget");
                }
            }
            case "removeUnusedEntriesAfterDays" -> {
                if (inside(i, "buildCache") && inside(i, "local") || at(i - 4, "buildCache", ".", "local", ".")) {
                    removed(9, i, "buildCache.local.removeUnusedEntriesAfterDays");
                }
            }
            case "<string>" -> {
                if (file.endsWith(".kts") && literal(i) != null && at(i + 1, "(", ")") && inside(i, "tasks")) {
                    removed(9, i, "task reference");
                }
            }
            default -> {}
        }
    }

    private void removed(int major, int i, String key) {
        if (model.major >= major) check(MODEL_101, true, i, key);
        else if (model.major > 0) check(MODEL_103, true, i, key);
    }
}
