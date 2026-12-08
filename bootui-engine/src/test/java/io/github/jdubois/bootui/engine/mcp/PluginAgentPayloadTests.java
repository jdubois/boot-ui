package io.github.jdubois.bootui.engine.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The plugin ships its BootUI agents twice, once per client format: Claude Code discovers {@code
 * agents/*.md}, and GitHub Copilot CLI discovers {@code com.github.copilot/agents/*.agent.md} in an
 * Agent Plugins payload. Both are thin wrappers over {@code references/agent-core.md} in the shipped
 * skill. These tests keep the two formats identical in substance and keep every agent read-only.
 */
class PluginAgentPayloadTests {

    private static final Path CLAUDE_AGENTS = RepositoryFiles.file("plugins/bootui/agents");

    private static final Path COPILOT_AGENTS = RepositoryFiles.file("plugins/bootui/com.github.copilot/agents");

    private static final Path SKILL = RepositoryFiles.file("skills/bootui");

    private static final Pattern REFERENCE = Pattern.compile("`(references/[A-Za-z0-9/_.-]+\\.md)`");

    private static final Pattern TOOL_NAME = Pattern.compile("`([a-z]+(?:_[a-z0-9]+)+)`");

    @Test
    void claudeCodeAndCopilotShipTheSameAgents() throws IOException {
        assertThat(agentNames(COPILOT_AGENTS, ".agent.md"))
                .as("every Claude Code agent needs its Copilot CLI counterpart, and no other")
                .isNotEmpty()
                .containsExactlyElementsOf(agentNames(CLAUDE_AGENTS, ".md"));
    }

    @Test
    void claudeCodeAgentsCannotEditButKeepTheBootUiMcpTools() throws IOException {
        for (String name : agentNames(CLAUDE_AGENTS, ".md")) {
            String frontmatter = frontmatter(Files.readString(CLAUDE_AGENTS.resolve(name + ".md")));
            assertThat(value(frontmatter, "name")).isEqualTo(name);
            List<String> denied = Arrays.stream(
                            value(frontmatter, "disallowedTools").split(","))
                    .map(String::trim)
                    .toList();
            assertThat(denied)
                    .as("%s must deny the edit tools: BootUI agents recommend and never apply changes", name)
                    .contains("Write", "Edit", "NotebookEdit");
            assertThat(denied)
                    .as("%s reads untrusted runtime evidence, so it must not have the built-in web tools", name)
                    .contains("WebFetch", "WebSearch");
            assertThat(frontmatter)
                    .as("%s must not declare a tools allowlist, which would drop the plugin's MCP tools", name)
                    .doesNotContainPattern("(?m)^tools:");
            assertThat(Integer.parseInt(value(frontmatter, "maxTurns")))
                    .as(
                            "%s must stop at a turn limit: the client enforces it, unlike the budget in the instructions",
                            name)
                    .isBetween(20, 60);
        }
    }

    @Test
    void copilotAgentsMirrorClaudeCodeAndAllowNoEditTools() throws IOException {
        for (String name : agentNames(CLAUDE_AGENTS, ".md")) {
            String claude = Files.readString(CLAUDE_AGENTS.resolve(name + ".md"));
            String copilot = Files.readString(COPILOT_AGENTS.resolve(name + ".agent.md"));
            String copilotFrontmatter = frontmatter(copilot);

            assertThat(value(copilotFrontmatter, "name")).isEqualTo(name);
            assertThat(value(copilotFrontmatter, "description"))
                    .as("%s must describe itself identically in both clients", name)
                    .isEqualTo(value(frontmatter(claude), "description"));
            assertThat(body(copilot))
                    .as("%s must give both clients the same instructions", name)
                    .isEqualTo(body(claude));

            assertThat(value(copilotFrontmatter, "tools"))
                    .as("%s must allow exactly reading, searching, the shell, skills, and BootUI's tools", name)
                    .isEqualTo("[\"read\", \"search\", \"execute\", \"skill\", \"bootui/*\"]");
        }
    }

    @Test
    void agentsRunScansOnlyWithinTheScopeTheUserDelegated() throws IOException {
        // Markdown wraps lines anywhere, so compare the text as one line.
        String core =
                Files.readString(SKILL.resolve("references/agent-core.md")).replaceAll("\\s+", " ");
        assertThat(core)
                .as("review first by default; scans when the user delegated them; state changes never")
                .contains("runs no tool the catalog marks as an action")
                .contains("runs the scans and captures its playbook names")
                .contains("only when the delegation also permits outbound lookups")
                .contains("list them under Approval even then")
                .doesNotContain("never runs a tool the catalog marks as an action");
        assertThat(core)
                .as("ownership lets the agent reproduce a slow route with local reads, never with writes")
                .contains("read-only GET requests to the application's own endpoints on localhost")
                .contains("requests that change data wait for approval");
        assertThat(core)
                .as("active pentesting requires explicit delegation, ARMED + READ_ONLY, and no GET writes")
                .contains("confirm with `get_overview` first that MCP answers for the selected application and URL")
                .contains("explicitly permits active pentest probes")
                .contains(
                        "`get_pentest_status` read immediately before the run reports `ARMED` with safety tier `READ_ONLY`")
                .contains("--query safe-method-dml")
                .contains("(`ROLLBACK_SANDBOX`, `DISPOSABLE_ENV`)");
        assertThat(core)
                .as("the default budget matches what a complete investigation needs in practice")
                .contains("by default 30 diagnostic calls");
        assertThat(core)
                .as("the shell is still available to the agents, so the no-files rule names its file-writing forms")
                .contains("no redirection to a file")
                .contains("the report names its path");
        String skill = Files.readString(SKILL.resolve("SKILL.md")).replaceAll("\\s+", " ");
        assertThat(skill)
                .as("the delegating conversation must pass on the scope the user gave, or the agent cannot use it")
                .contains("the scope the user delegated");
    }

    @Test
    void aDisabledMcpServerFallsBackToTheCliInsteadOfStopping() throws IOException {
        String skill = Files.readString(SKILL.resolve("SKILL.md")).replace("\r\n", "\n");
        assertThat(skill)
                .as("an agent whose MCP tools answer 'disabled' must continue with the CLI, not stop or enable MCP")
                .contains("continue with the `bootui` CLI")
                .contains("`bootui.cmd`")
                .doesNotContain("set `bootui.mcp.enabled=ON`, rather than abandoning the request");
    }

    @Test
    void theSkillRoutesInvestigationsToEveryAgent() throws IOException {
        String skill = Files.readString(SKILL.resolve("SKILL.md"));
        for (String name : agentNames(CLAUDE_AGENTS, ".md")) {
            assertThat(skill)
                    .as("SKILL.md must name %s so a client that loads the skill delegates to it", name)
                    .contains("`" + name + "`");
        }
    }

    @Test
    void agentInstructionsNameOnlyRealCatalogTools() throws IOException {
        List<Path> files = new ArrayList<>(List.of(SKILL.resolve("references/agent-core.md")));
        for (String name : agentNames(CLAUDE_AGENTS, ".md")) {
            files.add(CLAUDE_AGENTS.resolve(name + ".md"));
        }
        try (var playbooks = Files.list(SKILL.resolve("references/playbooks"))) {
            playbooks.filter(path -> path.toString().endsWith(".md")).forEach(files::add);
        }
        Set<String> known = new HashSet<>(McpToolCatalog.names());
        McpGuidance.prompts("spring").forEach(prompt -> known.add(prompt.name()));
        for (Path file : files) {
            Matcher tools = TOOL_NAME.matcher(Files.readString(file));
            while (tools.find()) {
                assertThat(known)
                        .as("%s names %s", file.getFileName(), tools.group(1))
                        .contains(tools.group(1));
            }
        }
    }

    @Test
    void everyAgentFollowsTheSharedCoreAndReferencesExistingSkillFiles() throws IOException {
        for (String name : agentNames(CLAUDE_AGENTS, ".md")) {
            String body = body(Files.readString(CLAUDE_AGENTS.resolve(name + ".md")));
            List<String> references = REFERENCE
                    .matcher(body)
                    .results()
                    .map(match -> match.group(1))
                    .toList();
            assertThat(references)
                    .as("%s must follow the shared core instead of restating its rules", name)
                    .contains("references/agent-core.md")
                    .anySatisfy(reference -> assertThat(reference).startsWith("references/playbooks/"));
            for (String reference : references) {
                assertThat(SKILL.resolve(reference))
                        .as("%s points at %s, which the skill must ship", name, reference)
                        .isRegularFile();
            }
        }
        String securityBody = body(Files.readString(CLAUDE_AGENTS.resolve("bootui-security.md")));
        assertThat(securityBody)
                .as("bootui-security routes between posture review and active Glass-Box pentest verification")
                .contains("references/playbooks/security-review.md", "references/playbooks/security-pentest.md");
    }

    private static List<String> agentNames(Path directory, String suffix) throws IOException {
        try (var files = Files.list(directory)) {
            return files.map(path -> path.getFileName().toString())
                    .filter(file -> file.endsWith(suffix))
                    .map(file -> file.substring(0, file.length() - suffix.length()))
                    .sorted()
                    .toList();
        }
    }

    private static String frontmatter(String contents) {
        String normalized = contents.replace("\r\n", "\n");
        assertThat(normalized).startsWith("---\n");
        int end = normalized.indexOf("\n---\n", 4);
        assertThat(end).as("the agent file must close its frontmatter").isPositive();
        return normalized.substring(4, end);
    }

    private static String body(String contents) {
        String normalized = contents.replace("\r\n", "\n");
        return normalized.substring(normalized.indexOf("\n---\n", 4) + 5).strip();
    }

    private static String value(String frontmatter, String key) {
        Matcher matcher = Pattern.compile("^" + Pattern.quote(key) + ": (?<value>.*)$", Pattern.MULTILINE)
                .matcher(frontmatter);
        assertThat(matcher.find()).as("the frontmatter declares %s", key).isTrue();
        return matcher.group("value").trim();
    }
}
