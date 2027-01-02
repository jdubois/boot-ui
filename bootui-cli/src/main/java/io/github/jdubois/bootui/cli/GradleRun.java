package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class GradleRun {
    private GradleRun() {}

    static List<String> prepare(RunCommand.Launch launch) throws IOException, InterruptedException {
        Path script = launch.work.resolve("run.gradle");
        Files.writeString(script, INIT);
        List<String> options = List.of(
                "--no-daemon",
                "--no-configuration-cache",
                "--init-script",
                script.toString(),
                "-Dbootui.launch.dir=" + launch.work,
                "-Dbootui.launch.version=" + BootUiCli.version(),
                "-Dbootui.launch.agent=" + launch.agent);
        List<String> resolve = new ArrayList<>(options);
        resolve.add("bootUiResolve");
        launch.resolve(resolve);
        List<String> run = new ArrayList<>(options);
        Path quarkus = launch.work.resolve("quarkus.txt");
        if (Files.exists(quarkus)) {
            run.add("-Dbootui.launch.extension=" + Files.readString(quarkus));
            run.add("quarkusDev");
            return run;
        }
        RunClasspath app = RunClasspath.read(launch.work.resolve("app.txt"));
        RunClasspath dependencies = RunClasspath.read(launch.work.resolve("bootui.txt"));
        Path main = launch.work.resolve("plain-main.txt");
        boolean plain = Files.exists(main);
        Path agent;
        if (plain) {
            agent = PlainJavaRun.prepare(launch, app, dependencies, Files.readString(main));
            run.add("-Dbootui.launch.wrapper=" + PlainJavaRun.MAIN_CLASS);
        } else {
            var selected = app.select(dependencies, app.bootUiVersion(BootUiCli.version()), launch.agent);
            List<String> entries = new ArrayList<>();
            entries.add(launch.marker.toString());
            selected.jars().forEach(jar -> entries.add(jar.toString()));
            Files.write(launch.work.resolve("entries.txt"), entries);
            agent = selected.agent();
        }
        if (agent != null) {
            run.add("-Dbootui.launch.agentJar=" + agent);
        }
        run.add(plain ? "run" : "bootRun");
        return run;
    }

    // The init script belongs only to these invocations. Never add a dependency to a source set or a daemon.
    private static final String INIT = """
            def work = new File(System.getProperty('bootui.launch.dir'))
            def group = 'com.julien-dubois.bootui'
            def version = System.getProperty('bootui.launch.version')
            def checkAgents = { args, directory = null ->
                args.findAll { it.startsWith('-javaagent:') }.each { arg ->
                    def path = arg.substring('-javaagent:'.length()).split('=', 2)[0]
                    def file = directory ? directory.toPath().resolve(path).toFile() : new File(path)
                    if (!file.isFile()) throw new GradleException('Cannot identify a configured Java agent. Check the task working directory and JVM options.')
                    new java.util.jar.JarFile(file).withCloseable { jar ->
                        def attrs = jar.manifest?.mainAttributes
                        if (attrs?.getValue('BootUI-Agent-Protocol') != null ||
                                attrs?.getValue('Premain-Class')?.startsWith('io.github.jdubois.bootui.')) {
                            throw new GradleException('Remove the existing BootUI agent from the run task before launching.')
                        }
                        if (!attrs?.getValue('Premain-Class')) {
                            throw new GradleException('Cannot identify a configured Java agent. Check the run task JVM options.')
                        }
                    }
                }
            }
            def records = { artifacts ->
                artifacts.collect { a ->
                    def id = a.moduleVersion.id
                    def classifier = a.classifier ? a.classifier + ':' : ''
                    "${id.group}:${id.name}:${a.extension}:${classifier}${id.version}:runtime:${a.file.absolutePath}"
                }.sort().join('\\n')
            }
            def plainRecords = { files, artifacts ->
                if (files != (artifacts.collect { it.file } as Set) ||
                        artifacts.any { !(it.id.componentIdentifier instanceof org.gradle.api.artifacts.component.ModuleComponentIdentifier) }) {
                    throw new GradleException('Cannot identify all Gradle run classpath entries. Use main outputs and resolved runtime dependencies.')
                }
                records(artifacts)
            }
            def plainClasspath = { app, files ->
                if (files.empty) throw new GradleException('The Gradle run task has an empty classpath.')
                def runtime = app.configurations.getByName('runtimeClasspath').resolvedConfiguration.resolvedArtifacts
                if (runtime.any { it.moduleVersion.id.group == group }) {
                    throw new GradleException('Remove BootUI dependencies from the application runtime before using bootui run.')
                }
                // Only the main source set outputs can lack artifact coordinates, even before compilation.
                def outputs = app.sourceSets.main.output.files.findAll { !it.isFile() }
                plainRecords(files.minus(outputs), runtime.findAll { files.contains(it.file) })
            }
            def checkPlainOptions = { task ->
                // Gradle versions differ on whether allJvmArgs includes lazy applicationDefaultJvmArgs.
                def options = task.allJvmArgs + (task.jvmArgs ?: [])
                ['JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS'].each { key ->
                    def value = task.environment[key]?.toString() ?: System.getenv(key)
                    if (value) {
                        try {
                            options.addAll(org.apache.tools.ant.types.Commandline.translateCommandline(value.replaceAll(/\\s/, ' ')).toList())
                        } catch (Exception invalid) {
                            throw new GradleException("Cannot verify JVM options in ${key} for the Gradle run task.")
                        }
                    }
                }
                def overrides = ['-jar', '-m', '--module', '-p', '--module-path', '-cp', '-classpath', '--class-path']
                if (options.any { it.startsWith('@') || it.startsWith('-Djava.class.path=') ||
                        it.startsWith('-Djava.system.class.loader=') || it.split('=', 2)[0] in overrides }) {
                    throw new GradleException('Use a classpath main class without argument files or launch overrides in run JVM options.')
                }
                checkAgents(options.unique(), task.workingDir)
            }
            def wrapper = System.getProperty('bootui.launch.wrapper')
            def classpathFile = new File(work, 'plain-classpath.txt')
            if (wrapper && gradle.parent == null) {
                // Register before the build script so its doFirst customizations run before our final checks.
                gradle.rootProject { app ->
                    app.tasks.withType(JavaExec).configureEach { task ->
                        if (task.name != 'run') return
                        task.doFirst {
                            def files = task.classpath.files
                            if (task.mainClass.orNull != wrapper || task.mainModule.present ||
                                    files*.absolutePath != classpathFile.readLines('UTF-8') ||
                                    plainClasspath(app, files) != new File(work, 'app.txt').getText('UTF-8')) {
                                throw new GradleException('The Gradle run target or dependency graph changed during resolution. Retry bootui run.')
                            }
                            checkPlainOptions(task)
                            def marker = new File(work, 'launch').canonicalFile
                            task.environment('BOOTUI_RUN_DIRECTORY', marker.path)
                            task.setClasspath(app.files(marker, files))
                            def agentJar = System.getProperty('bootui.launch.agentJar')
                            if (agentJar && Boolean.getBoolean('bootui.launch.agent')) {
                                // Appending to jvmArgs can replace the applicationDefaultJvmArgs convention.
                                task.jvmArgumentProviders.add({ ['-javaagent:' + agentJar] } as org.gradle.process.CommandLineArgumentProvider)
                            }
                        }
                    }
                }
            }
            gradle.projectsEvaluated {
                if (gradle.parent != null) return
                def app = gradle.rootProject
                def spring = app.plugins.hasPlugin('org.springframework.boot')
                def quarkus = app.plugins.hasPlugin('io.quarkus')
                if (!app.subprojects.empty) {
                    throw new GradleException('bootui run supports only single-project Gradle builds. Use the ordinary launch task in the application subproject instead.')
                }
                if ((spring && quarkus) || (wrapper && (spring || quarkus))) {
                    throw new GradleException('Ambiguous Gradle application plugins. Select one of org.springframework.boot or io.quarkus.')
                }
                if (!spring && !quarkus) {
                    def task = app.plugins.hasPlugin('application') ? app.tasks.findByName('run') : null
                    if (!(task instanceof JavaExec)) {
                        throw new GradleException('bootui run needs org.springframework.boot (bootRun), io.quarkus (quarkusDev) or the application plugin (JavaExec run).')
                    }
                    def application = app.extensions.getByName('application')
                    def main = task.mainClass.orNull
                    if (task.mainModule.present || application.mainModule.present) {
                        throw new GradleException('bootui run does not support Gradle mainModule launches. Use a classpath application.')
                    }
                    if (!main?.trim() || (application.mainClass.present && main != application.mainClass.get())) {
                        throw new GradleException('Configure one unambiguous mainClass for the Gradle application and run task.')
                    }
                    def target = new File(work, 'plain-main.txt')
                    if (wrapper) {
                        if (main != target.getText('UTF-8')) {
                            throw new GradleException('The Gradle run mainClass changed during resolution. Retry bootui run.')
                        }
                        task.mainClass.set(wrapper)
                    } else {
                        app.tasks.register('bootUiResolve') {
                            doLast {
                                def files = task.classpath.files
                                def host = plainClasspath(app, files)
                                def deps = [app.dependencies.create("${group}:bootui-standalone:${version}")]
                                if (Boolean.getBoolean('bootui.launch.agent')) deps.add(app.dependencies.create("${group}:bootui-agent:${version}"))
                                def extra = app.configurations.detachedConfiguration(*deps)
                                def resolved = extra.resolvedConfiguration.resolvedArtifacts
                                classpathFile.setText(files*.absolutePath.join('\\n'), 'UTF-8')
                                new File(work, 'app.txt').setText(host, 'UTF-8')
                                new File(work, 'bootui.txt').setText(plainRecords(extra.files, resolved), 'UTF-8')
                                target.setText(main, 'UTF-8')
                            }
                        }
                    }
                    return
                }
                def runtime = app.configurations.getByName('runtimeClasspath')
                if (quarkus) {
                    def extension = System.getProperty('bootui.launch.extension')
                    if (!extension) {
                        app.tasks.register('bootUiResolve') {
                            doLast {
                                def host = runtime.resolvedConfiguration.resolvedArtifacts
                                def core = host.find { it.moduleVersion.id.group == 'io.quarkus' && it.name == 'quarkus-core' }
                                def major = core?.moduleVersion?.id?.version?.tokenize('.')?.first()
                                if (!(major in ['3', '4'])) throw new GradleException('Expected a Quarkus 3 or 4 application.')
                                def name = major == '4' ? 'bootui-quarkus-4' : 'bootui-quarkus'
                                if (host.any { it.moduleVersion.id.group == group && it.moduleVersion.id.version != version }) {
                                    throw new GradleException('Align existing BootUI dependencies with the CLI or use ordinary quarkusDev.')
                                }
                                def coord = "${group}:${name}:${version}"
                                def deps = [app.dependencies.create(coord)]
                                if (Boolean.getBoolean('bootui.launch.agent')) deps.add(app.dependencies.create("${group}:bootui-agent:${version}"))
                                deps.each { it.transitive = false }
                                def jars = app.configurations.detachedConfiguration(*deps).resolvedConfiguration.resolvedArtifacts
                                def jar = jars.find { it.name == name }.file
                                new java.util.jar.JarFile(jar).withCloseable { file ->
                                    def marker = file.getJarEntry('META-INF/bootui-run-supported')
                                    if (!marker || file.getInputStream(marker).getText('UTF-8').trim() != '1') {
                                        throw new GradleException('This Quarkus extension does not support bootui run. Use ordinary quarkusDev.')
                                    }
                                }
                                def agent = jars.find { it.name == 'bootui-agent' }
                                if (agent) new File(work, 'agent.txt').setText(agent.file.absolutePath, 'UTF-8')
                                new File(work, 'quarkus.txt').setText(coord, 'UTF-8')
                            }
                        }
                    } else {
                        app.dependencies.add('quarkusDev', extension)
                        def dev = app.tasks.getByName('quarkusDev')
                        checkAgents(dev.jvmArguments.getOrElse([]))
                        def dir = new File(work, 'launch').canonicalPath
                        dev.environmentVariables.put('BOOTUI_RUN_DIRECTORY', dir)
                        dev.jvmArguments.add('-Dbootui.launch.directory=' + dir)
                        def agent = new File(work, 'agent.txt')
                        if (agent.exists()) dev.jvmArguments.add('-javaagent:' + agent.getText('UTF-8'))
                    }
                    return
                }
                def bootRun = app.tasks.getByName('bootRun')
                def applicationJars = {
                    def files = bootRun.classpath.files.findAll { it.name.endsWith('.jar') } as Set
                    def host = runtime.resolvedConfiguration.resolvedArtifacts.findAll { files.contains(it.file) }
                    if (!files.minus(host.collect { it.file }).empty) {
                        throw new GradleException('Cannot identify all bootRun JARs by coordinate. Use the development starter.')
                    }
                    host
                }
                app.tasks.register('bootUiResolve') {
                    doLast {
                        def host = applicationJars()
                        def boot = host.find { it.moduleVersion.id.group == 'org.springframework.boot' && it.name == 'spring-boot' }
                        if (boot == null || !boot.moduleVersion.id.version.startsWith('4.')) {
                            throw new GradleException('Expected Spring Boot 4 on the runtime classpath.')
                        }
                        new File(work, 'app.txt').setText(records(host), 'UTF-8')
                        def starter = host.find { it.moduleVersion.id.group == group && it.name == 'bootui-spring-boot-starter' }
                        def release = starter?.moduleVersion?.id?.version ?: version
                        def libs = [app.dependencies.enforcedPlatform("org.springframework.boot:spring-boot-dependencies:${boot.moduleVersion.id.version}")]
                        if (!starter) libs.add(app.dependencies.create("${group}:bootui-spring-boot-starter:${release}"))
                        if (Boolean.getBoolean('bootui.launch.agent')) libs.add(app.dependencies.create("${group}:bootui-agent:${release}"))
                        def extra = runtime.copyRecursive()
                        extra.dependencies.addAll(libs)
                        def resolved = extra.resolvedConfiguration.resolvedArtifacts
                        def files = resolved.collect { it.file } as Set
                        def original = runtime.resolvedConfiguration.resolvedArtifacts.collect { it.file } as Set
                        if (!files.containsAll(original)) {
                            throw new GradleException('Adding BootUI would change a Gradle dependency version. Check the project constraints.')
                        }
                        // bootRun may deliberately filter runtimeClasspath. Never add those files back.
                        def excluded = original.minus(host.collect { it.file })
                        def additions = resolved.findAll { it.extension == 'jar' && !excluded.contains(it.file) }
                        if (resolved.any { excluded.contains(it.file) && it.moduleVersion.id.group == group }) {
                            throw new GradleException('bootRun excludes a BootUI dependency. Check the task classpath.')
                        }
                        new File(work, 'bootui.txt').setText(records(additions), 'UTF-8')
                    }
                }
                bootRun.doFirst {
                    if (records(applicationJars()) != new File(work, 'app.txt').getText('UTF-8')) {
                        throw new GradleException('The bootRun dependency graph changed during resolution. Retry bootui run.')
                    }
                    checkAgents(bootRun.allJvmArgs)
                    bootRun.environment('BOOTUI_RUN_DIRECTORY', new File(work, 'launch').canonicalPath)
                    bootRun.classpath(app.files(new File(work, 'entries.txt').readLines('UTF-8')))
                    def agentJar = System.getProperty('bootui.launch.agentJar')
                    if (agentJar) bootRun.jvmArgs("-javaagent:${agentJar}")
                }
            }
            """;
}
