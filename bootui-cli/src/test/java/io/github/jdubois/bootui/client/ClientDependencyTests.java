package io.github.jdubois.bootui.client;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.jdubois.bootui.cli.BootUiCli;
import io.github.jdubois.bootui.cli.ci.CiAssessmentRunner;
import io.github.jdubois.bootui.cli.ci.CiBundleEvaluator;
import io.github.jdubois.bootui.cli.ci.CiCollection;
import org.junit.jupiter.api.Test;

/**
 * Both the programmatic client ({@code io.github.jdubois.bootui.client}) and the runnable command line
 * ({@code io.github.jdubois.bootui.cli}) stay completely dependency-free on the JDK: no external CLI parser,
 * no {@code io.github.jdubois.bootui.core} DTOs, and no Jackson.
 */
class ClientDependencyTests {

    private static final JavaClasses CLIENT = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("io.github.jdubois.bootui.client");
    private static final JavaClasses CI = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("io.github.jdubois.bootui.cli.ci");
    private static final JavaClasses CLI = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("io.github.jdubois.bootui.cli");

    @Test
    void clientDependsOnTheJdkAndItselfOnly() {
        classes()
                .should()
                .onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "javax..", "io.github.jdubois.bootui.client")
                .because("tooling depends on bootui-cli for the client and must get no dependency with it")
                .check(CLIENT);
    }

    @Test
    void theImportSeesTheClient() {
        // Guards the rule above against passing vacuously on an empty import.
        assertThat(CLIENT.contain(BootUiClient.class)).isTrue();
        assertThat(CLIENT.contain(JsonReader.class)).isTrue();
    }

    @Test
    void ciCollectorsDependOnTheJdkAndClientOnly() {
        classes()
                .should()
                .onlyDependOnClassesThat()
                .resideInAnyPackage(
                        "java..", "javax..", "io.github.jdubois.bootui.client", "io.github.jdubois.bootui.cli.ci..")
                .because("in-process CI collectors must work from the thin bootui-cli jar")
                .check(CI);
        assertThat(CI.contain(CiAssessmentRunner.class)).isTrue();
        assertThat(CI.contain(CiBundleEvaluator.class)).isTrue();
        assertThat(CI.contain(CiCollection.class)).isTrue();
    }

    @Test
    void cliDependsOnTheJdkAndItsOwnModuleOnly() {
        classes()
                .should()
                .onlyDependOnClassesThat()
                .resideInAnyPackage(
                        "java..", "javax..", "io.github.jdubois.bootui.client", "io.github.jdubois.bootui.cli..")
                .because("the runnable CLI jar must ship zero third-party dependencies")
                .check(CLI);
        assertThat(CLI.contain(BootUiCli.class)).isTrue();
    }
}
