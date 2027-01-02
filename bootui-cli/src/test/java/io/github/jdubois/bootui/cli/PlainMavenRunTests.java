package io.github.jdubois.bootui.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlainMavenRunTests {
    private static final String MAIN = "<configuration><mainClass>demo.Orders</mainClass></configuration>";

    @TempDir
    Path directory;

    @Test
    void launchesOnlyTheWrapperAndLiteralApplicationArgumentsWithTheNativeRuntimeClasspath() throws IOException {
        var plain = model(exec("""
                <configuration><mainClass>demo.Orders</mainClass><arguments>
                  <argument>two words</argument><argument>--port=0</argument><argument>a&amp;b</argument>
                </arguments></configuration>
                """), "").plain();
        Path marker = directory.resolve("launch");
        Path agent = directory.resolve("java agent.jar");
        Path first = Files.createFile(directory.resolve("app dependency.jar"));
        Path second = Files.createFile(directory.resolve("second.jar"));
        Path output = Files.createDirectory(directory.resolve("custom classes"));
        String runtime = first + File.pathSeparator + second;
        assertThat(plain.mainClass()).isEqualTo("demo.Orders");
        assertThat(plain.arguments(marker, runtime, agent))
                .containsExactly(
                        "-javaagent:" + agent,
                        "-cp",
                        String.join(File.pathSeparator, marker.toString(), output.toString(), runtime),
                        PlainJavaRun.MAIN_CLASS,
                        "two words",
                        "--port=0",
                        "a&b");
        assertThatThrownBy(() -> plain.arguments(marker, runtime + File.pathSeparator, null))
                .hasMessageContaining("runtime classpath");
    }

    @Test
    void acceptsDefaultCliWithoutInjectingAnEmptyClasspathEntryOrAnAgent() throws IOException {
        Path output = Files.createDirectory(directory.resolve("custom classes"));
        Path marker = directory.resolve("launch");
        String execution = defaultCli(MAIN);
        var plain = model(exec(execution), "").plain();
        assertThat(plain.mainClass()).isEqualTo("demo.Orders");
        assertThat(plain.arguments(marker, "", null))
                .containsExactly("-cp", marker + File.pathSeparator + output, PlainJavaRun.MAIN_CLASS);
        assertThat(model(exec(execution + MAIN), "").plain()).isEqualTo(plain);
    }

    @Test
    void resolvesOnlyCliVersionCompanionsWithEffectiveRepositoriesAndProfileStubs() throws IOException {
        var app = model(exec(MAIN), """
                <repositories><repository><id>private</id><url>https://repo.example/a?x=1&amp;y=2</url>
                </repository></repositories>
                <pluginRepositories><pluginRepository><id>plugins</id><url>https://repo.example/plugins</url>
                </pluginRepository></pluginRepositories>
                <profiles><profile><id>local</id><properties><disabled>true</disabled></properties></profile></profiles>
                <dependencyManagement><dependencies>
                  <dependency><groupId>com.julien-dubois.bootui</groupId><artifactId>bootui-standalone</artifactId>
                  <version>0.1.0</version></dependency>
                  <dependency><groupId>other</groupId><artifactId>managed</artifactId><version>1</version></dependency>
                </dependencies></dependencyManagement>
                """);
        assertThat(MavenRun.plainResolverPom(app, "2.9.0", true))
                .contains(
                        "https://repo.example/a?x=1&amp;y=2",
                        "https://repo.example/plugins",
                        "<profile><id>local</id></profile>",
                        "<artifactId>bootui-standalone</artifactId><version>2.9.0</version>",
                        "<artifactId>bootui-agent</artifactId><version>2.9.0</version>")
                .doesNotContain("dependencyManagement", "0.1.0", "managed", "<build>", "disabled", "spring-boot");
        assertThat(MavenRun.plainResolverPom(app, "2.9.0", false))
                .contains("bootui-standalone")
                .doesNotContain("bootui-agent");
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring-boot-maven-plugin", "quarkus-maven-plugin"})
    void frameworksTakePrecedenceButAnInactiveProfileDoesNotAuthorizePlainFallback(String artifact) throws IOException {
        String framework = "<plugin><artifactId>" + artifact + "</artifactId></plugin>";
        String other = exec("<configuration><executable>other</executable></configuration>");
        assertThat(model(other + framework, "").plain()).isNull();
        assertThat(model(framework + other, "").quarkus()).isEqualTo(artifact.startsWith("quarkus"));
        String profile = "<profiles><profile><id>dev</id><build><plugins>" + framework
                + "</plugins></build></profile></profiles>";
        assertThatThrownBy(() -> model(exec(MAIN), profile)).hasMessageContaining("activate its Maven profile");
    }

    @Test
    void managedFrameworkPluginsDoNotDisqualifyAnEffectivePlainEntryPoint() throws IOException {
        var app = model(
                exec(MAIN),
                "<properties><exec.mainClass>demo.Orders</exec.mainClass></properties>",
                "<pluginManagement><plugins><plugin><artifactId>spring-boot-maven-plugin</artifactId></plugin></plugins></pluginManagement>");
        assertThat(app.plain().mainClass()).isEqualTo("demo.Orders");
        assertThatThrownBy(
                        () -> model(exec(MAIN), "<properties><exec.mainClass>other.Main</exec.mainClass></properties>"))
                .hasMessageContaining("ambiguous");
    }

    @Test
    void rejectsFrameworkParentsLookalikesAndConflictingLaunchTargets() {
        assertThatThrownBy(() -> model(exec(MAIN), """
                <parent><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-parent</artifactId>
                <version>3.5.0</version></parent>
                """)).hasMessageContaining("activate its Maven profile");
        assertThatThrownBy(() -> model(exec(MAIN).replace("org.codehaus.mojo", "other"), ""))
                .hasMessageContaining("No active");
        assertThatThrownBy(() -> model(exec(MAIN) + exec(MAIN), "")).hasMessageContaining("ambiguous");
        assertThatThrownBy(() -> model(exec(defaultCli(MAIN) + MAIN.replace("Orders", "Other")), ""))
                .hasMessageContaining("ambiguous");
        assertThatThrownBy(() -> model(exec(MAIN), "<properties><exec.args>private</exec.args></properties>"))
                .hasMessageContaining("exec:java")
                .hasMessageNotContaining("private");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "<configuration><mainClass>${missing}</mainClass></configuration>",
                "<configuration><mainClass>module/demo.Main</mainClass></configuration>",
                "<configuration><mainClass>A</mainClass><mainClass>B</mainClass></configuration>",
                "<configuration><mainClass>A</mainClass><classpathScope>test</classpathScope></configuration>",
                "<configuration><mainClass>A</mainClass><systemProperties/></configuration>",
                "<configuration><mainClass>A</mainClass><arguments><classpath/></arguments></configuration>",
                "<configuration><mainClass>A</mainClass><commandlineArgs>one two</commandlineArgs></configuration>",
                "<configuration><mainClass>A</mainClass><skip>true</skip></configuration>"
            })
    void rejectsMissingTargetsAndExecSettingsThatCannotBeReproduced(String configuration) {
        assertThatThrownBy(() -> model(exec(configuration), "")).hasMessageContaining("exec:java");
        assertThatThrownBy(() -> model(exec(defaultCli(configuration)), "")).hasMessageContaining("exec:java");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-Dexec.mainClass=demo.Other", "-Dbootui.enabled=OFF", "-Dbootui.read-only=true"})
    void detectsExecOverridesWithoutChangingTheProjectsMavenConfiguration(String option) throws IOException {
        Path config = Files.createDirectory(directory.resolve(".mvn")).resolve("maven.config");
        Files.writeString(config, option + "\n");
        Path work = Files.createDirectory(directory.resolve("work"));
        assertThat(MavenRun.stageConfig(directory, directory, work)).isTrue();
        assertThat(Files.readString(config)).isEqualTo(option + "\n");
    }

    @Test
    void neverTreatsNamedExecutionsOtherGoalsOrLifecycleBindingsAsExecJava() {
        String cli = defaultCli(MAIN);
        assertThatThrownBy(() -> model(exec(cli.replace("default-cli", "other")), ""))
                .hasMessageContaining("exec:java");
        assertThatThrownBy(() -> model(exec(cli.replace(">java<", ">exec<") + MAIN), ""))
                .hasMessageContaining("exec:java");
        assertThatThrownBy(() -> model(exec(cli.replace("<goals>", "<phase>compile</phase><goals>")), ""))
                .hasMessageContaining("exec:java");
    }

    private MavenRun.Model model(String plugins, String settings) throws IOException {
        return model(plugins, settings, "");
    }

    private MavenRun.Model model(String plugins, String settings, String management) throws IOException {
        String xml = """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  %s
                  <build><outputDirectory>%s</outputDirectory>%s<plugins>%s</plugins></build>
                </project>
                """.formatted(settings, directory.resolve("custom classes"), management, plugins);
        return MavenRun.readModel(Files.writeString(directory.resolve("effective.xml"), xml));
    }

    private static String exec(String body) {
        return "<plugin><groupId>org.codehaus.mojo</groupId><artifactId>exec-maven-plugin</artifactId>" + body
                + "</plugin>";
    }

    private static String defaultCli(String config) {
        return "<executions><execution><id>default-cli</id><goals><goal>java</goal></goals>" + config
                + "</execution></executions>";
    }
}
