# BootUI agent plugin

This plugin lets an agent consult running Spring Boot and Quarkus applications through BootUI. It installs:

- the `bootui` skill and its eight improvement playbooks, which teach the agent how to add, configure, investigate, and
  verify BootUI-backed application changes safely;
- the local MCP server connection at `http://127.0.0.1:8080/bootui/api/mcp`;
- in Claude Code and GitHub Copilot CLI, four agents without edit tools (shell access is limited by instruction), `bootui-operator`, `bootui-performance`,
  `bootui-database`, and `bootui-security`, which investigate a running application and return evidence with a ranked
  plan. They act only on your request; see
  [BootUI agents](https://www.julien-dubois.com/boot-ui/ai-agents#bootui-agents).

The plugin alone does not give the agents anything to read: the application must declare the BootUI dependency and
run locally with BootUI active. Enabling BootUI's MCP server or installing the `bootui` CLI is recommended; without
either, the agents use plain HTTP to the running application. See
[Requirements and recommended setup](https://www.julien-dubois.com/boot-ui/ai-agents#requirements-and-recommended-setup).

The payload follows the [Agent Plugins standard](https://agent-plugins.org), so it can load in Cursor and other
compatible clients. It also carries a Claude Code manifest for installation from this repository's marketplace.

The playbooks cover application checkup, database efficiency, slow endpoints, errors and hidden failures, change
verification, JVM performance/memory, start-up performance, and security & pentest review. They default to an evidence-backed
plan before edits; bounded automatic fixes require explicit permission. The JVM guide may need separately available local JDK tools and a heap analyzer.
The plugin installs neither those tools nor BootUI's optional Java agent.

## Before using the plugin

BootUI runs inside your application; this plugin does not start it. Check **MCP Server** at `/bootui/#/mcp-server`
and enable it if needed. **Unreleased change:** Unlike the latest release, ordinary local development launches
without remote access or proxy/gateway trust start MCP by default.

BootUI serves MCP over Streamable HTTP. Agent Plugins calls that transport `streamable-http`; Claude Code and VS Code
call the same transport `http`, while Cursor's personal MCP configuration omits the type. BootUI accepts JSON-RPC
requests over `POST /bootui/api/mcp`.

## Install in GitHub Copilot CLI

Install directly from the plugin directory in this repository:

```bash
copilot plugin install jdubois/boot-ui:plugins/bootui
copilot plugin list
```

The skill can also diagnose through the BootUI CLI or plain HTTP when MCP is unavailable. Installing the plugin does
not add BootUI to an application or enable its MCP server. The bundled connection uses the default loopback endpoint;
for another port or API path, configure the correct MCP endpoint in Copilot rather than changing the application to
match the plugin. Keep credentials in your local client configuration, never in the plugin.

## Install in Cursor

After BootUI is listed in the Cursor Marketplace:

1. Open **Customize** in Cursor.
2. Find **BootUI**, select **Install**, and choose user or project scope.
3. Confirm that the `bootui` skill and MCP server appear.

Until the marketplace listing is available, test the plugin from the repository root:

```bash
mkdir -p ~/.cursor/plugins/local/bootui
cp -R plugins/bootui/. ~/.cursor/plugins/local/bootui/
```

Then restart Cursor or run **Developer: Reload Window**. Cursor deliberately skips a symlink whose target is outside
`~/.cursor/plugins/local`.

The bundled MCP server uses the default loopback endpoint. If the application uses another port or a custom
`bootui.api-path`, disable the bundled BootUI server in **Customize** and add the correct endpoint to
`~/.cursor/mcp.json`:

```json
{
  "mcpServers": {
    "bootui": {
      "url": "http://127.0.0.1:8081/bootui/api/mcp"
    }
  }
}
```

For an untrusted non-loopback peer, add the bearer token yourself; the plugin never ships or stores credentials.
Loopback peers, configured `bootui.trusted-proxies` ranges, and a trusted container gateway bypass authentication.
`bootui.allow-non-localhost=true` alone does not bypass it. Host and cross-site-write checks apply in every case:

```json
{
  "mcpServers": {
    "bootui": {
      "url": "http://localhost:8080/bootui/api/mcp",
      "headers": {
        "Authorization": "Bearer <bootui.authentication.token>"
      }
    }
  }
}
```

## Install in Claude Code

Add this repository's marketplace and install the plugin:

```text
/plugin marketplace add jdubois/boot-ui
/plugin install bootui@bootui
```

Claude Code reads the client-specific manifest in `.claude-plugin/plugin.json`. Set `BOOTUI_MCP_URL` before starting
Claude Code when the application does not use the default endpoint. For access from an untrusted non-loopback peer,
register the server
manually so its `Authorization` header stays in your local configuration rather than in the plugin.

For complete setup, safety, and tool documentation, see the
[BootUI AI agents guide](https://www.julien-dubois.com/boot-ui/ai-agents).
