---
description: Connect an MCP client to a local Java application, ask for evidence about one Spring Boot request and verify the answer against its SQL profile.
---

# How to give an AI coding agent access to a running Java application

An agent reading a JPA mapping can tell you that extra queries are possible. To tell you what happened
on **this request**, it needs a recorded execution. Give it one question it can answer from the running
process, then check its answer before asking for a patch.

## Connect a client to the right process

Use the [Spring MVC sample](README.md#run-the-examples) with synthetic data. If you started it with
`bootui run`, check the MCP status and URL in the terminal. With the Docker sample, open **MCP Server**
and enable it for this session. If you used `--no-mcp`, restart without that flag.

The Model Context Protocol (MCP) lets a client call tools in the app. This exercise doesn't require Java
instrumentation or a model inside the application.

![MCP Server with its runtime switch and client configuration](../images/bootui-mcp-server.webp)

Copy the settings for your client from the panel. For example, in a trusted VS Code workspace, merge this
entry into `.vscode/mcp.json` and start the server connection in VS Code:

```json
{
  "servers": {
    "bootui": {
      "type": "http",
      "url": "http://127.0.0.1:8080/bootui/api/mcp"
    }
  }
}
```

Use the actual port and mount path. For other clients or an application that requires authentication,
follow the [connection instructions](../AI-AGENTS.md#connect-an-agent-to-the-bootui-mcp-server).
Keep credentials out of workspace files.

The endpoint is local, but your coding assistant may send tool results to a remote model. Use a client
approved for your data, keep masking on and review tool calls individually. A prompt isn't access control.
For a review-only session on your own app, start it with `bootui.read-only=true` and enable MCP explicitly
at startup with `bootui.mcp.enabled=ON` rather than relying on a runtime toggle.

Read-only mode still permits other reads. To [limit MCP tools](../AI-AGENTS.md#limit-mcp-tools)
to the three below, set `bootui.mcp.allowlist=get_overview,get_live_activity,get_request_profile` and
restart. Check the advertised tools before connecting.

## Generate evidence yourself

```bash
curl -fsS http://localhost:8080/api/insights/eager-orders
```

Ask the agent:

> Use only BootUI's `get_overview`, `get_live_activity` and `get_request_profile`. Confirm the application
> and active profiles. Find my latest profileable GET of `/api/insights/eager-orders` in this run, not
> `/joined`. Open that entry by ID. Report the ID, SQL count, repeated query shape and any coverage limits.
> Separate observations from hypotheses. If the profile is missing, stop. Don't run scans, send application
> requests, execute shell commands or edit files.

## Check the answer

Open the same request in **Live Activity**. The sample normally prepares one order SELECT and 16 customer
SELECTs. If the ID or count differs, check the app, run and retained window before accepting an explanation.
A missing profile doesn't mean zero queries.

Now request `/api/insights/eager-orders/joined` and ask for that exact path instead. The response should match
but the repeated lookup should disappear. [Compare the two queries](hibernate-n-plus-one.md) before deciding
whether a similar fix fits your app. Disconnect the client and switch off MCP in the Docker sample.
For a read-only process, stop the app and remove any explicit MCP opt-in. If you launch with the CLI,
use `bootui run --no-mcp` next time and confirm `MCP: disabled`. Plain `bootui run` requests MCP again.
