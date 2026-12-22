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
        Path quarkus = launch.work.resolve("quarkus.txt");
        if (Files.exists(quarkus)) {
            List<String> run = new ArrayList<>(options);
            run.add("-Dbootui.launch.extension=" + Files.readString(quarkus));
            run.add("quarkusDev");
            return run;
        }
        RunClasspath app = RunClasspath.read(launch.work.resolve("app.txt"));
        RunClasspath dependencies = RunClasspath.read(launch.work.resolve("bootui.txt"));
        var selected = app.select(dependencies, app.bootUiVersion(BootUiCli.version()), launch.agent);
        List<String> entries = new ArrayList<>();
        entries.add(launch.marker.toString());
        selected.jars().forEach(jar -> entries.add(jar.toString()));
        Files.write(launch.work.resolve("entries.txt"), entries);
        List<String> run = new ArrayList<>(options);
        if (selected.agent() != null) {
            run.add("-Dbootui.launch.agentJar=" + selected.agent());
        }
        run.add("bootRun");
        return run;
    }

    // The init script belongs only to these invocations. Never add a dependency to a source set or a daemon.
    private static final String INIT = """
            def work = new File(System.getProperty('bootui.launch.dir'))
            def group = 'com.julien-dubois.bootui'
            def version = System.getProperty('bootui.launch.version')
            def checkAgents = { args ->
                args.findAll { it.startsWith('-javaagent:') }.each { arg ->
                    def path = arg.substring('-javaagent:'.length()).split('=', 2)[0]
                    new java.util.jar.JarFile(path).withCloseable { jar ->
                        if (jar.manifest?.mainAttributes?.getValue('BootUI-Agent-Protocol')) {
                            throw new GradleException('Remove the existing BootUI agent from the run task before launching.')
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
                    throw new GradleException('bootui run supports only single-project Gradle builds. Use the BootUI starter or extension in the application subproject and run its bootRun or quarkusDev task.')
                }
                if (spring == quarkus) {
                    throw new GradleException('bootui run needs exactly one application plugin. Select a project applying either org.springframework.boot (bootRun) or io.quarkus (quarkusDev).')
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
                def records = { artifacts ->
                    artifacts.collect { a ->
                        def id = a.moduleVersion.id
                        def classifier = a.classifier ? a.classifier + ':' : ''
                        "${id.group}:${id.name}:${a.extension}:${classifier}${id.version}:runtime:${a.file.absolutePath}"
                    }.sort().join('\\n')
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
