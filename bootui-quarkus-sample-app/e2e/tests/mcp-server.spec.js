// @ts-check
import {expect, test} from './fixtures.js'

/**
 * The MCP server toggle overrides bootui.mcp.enabled (unset here, so it starts enabled in dev mode) via
 * the live McpServerState singleton — no restart required. This round-trips the toggle both ways so the
 * suite is left exactly as it found it (McpServerState is in-memory only, not persisted to disk, and
 * lives for the whole sequential test run).
 */
test.describe('MCP Server (Quarkus)', () => {
  test('starts enabled in local dev mode and restores that state after toggling', async ({openView, page}) => {
    await openView('mcp-server', 'MCP Server')

    const toggle = page.locator('#mcp-enabled-toggle')
    await expect(toggle).toBeChecked()
    const response = await page.request.post('/bootui/api/mcp', {
      data: {jsonrpc: '2.0', id: 1, method: 'tools/list'}
    })
    expect((await response.json()).result.tools).toContainEqual(expect.objectContaining({name: 'get_overview'}))

    await toggle.click()
    await expect(page.locator('.alert')).toContainText('MCP server disabled.')
    await expect(toggle).not.toBeChecked()
    await expect(page.getByText('Server disabled — tools are not reachable')).toBeVisible()

    await toggle.click()
    await expect(page.locator('.alert-success')).toContainText('MCP server enabled.')
    await expect(toggle).toBeChecked()
    await expect(page.getByText('Server disabled — tools are not reachable')).not.toBeVisible()
  })

  test('offers the same per-client configuration snippets and bearer-header switch', async ({openView, page}) => {
    await openView('mcp-server', 'MCP Server')
    const protocols = page.locator('[data-testid="mcp-protocols"]')
    await expect(protocols).toContainText('2026-07-28')
    await expect(protocols).toContainText('2025-06-18')
    await expect(page.locator('[data-testid="mcp-call-stats"]')).toHaveText(/^\d+ · \d+ timed out · \d+ cancelled$/)

    await expect(page.getByRole('tablist', {name: 'MCP client'})).toHaveCount(1)
    await expect(page.locator('#mcp-client-vscode-panel .config-block')).toContainText('"servers"')

    await page.getByRole('tab', {name: 'Claude Code'}).click()
    const claudeSnippet = page.locator('#mcp-client-claude-panel .config-block')
    await expect(claudeSnippet).toContainText('claude mcp add --transport http bootui')
    await expect(claudeSnippet).toContainText('/bootui/api/mcp')
    await expect(claudeSnippet).not.toContainText('--header')

    await page.locator('#mcp-remote-agent').check()
    await expect(claudeSnippet).toContainText('--header "Authorization:')
    await expect(page.getByText('bootui.authentication.token')).toBeVisible()
  })
})
