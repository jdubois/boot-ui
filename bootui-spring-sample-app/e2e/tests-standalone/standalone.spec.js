// @ts-check
import {expect, test} from '@playwright/test'
import {spawn} from 'node:child_process'
import {once} from 'node:events'
import {readFileSync} from 'node:fs'
import {delimiter, join, resolve} from 'node:path'
import {createInterface} from 'node:readline'

const target = resolve('../../bootui-standalone/target')
const source = resolve('../../.github/scripts/fixtures/standalone/example/PlainJava.java')

test('plain Java serves only its supported diagnostics under independent mounts', async ({page}, testInfo) => {
  const runtime = readFileSync(join(target, 'runtime-classpath.txt'), 'utf8').trim()
  const app = spawn(
    process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin/java') : 'java',
    [
      '-Dbootui.enabled=true',
      '-Dbootui.show-banner=false',
      '-Dbootui.path=/console',
      '-Dbootui.api-path=/diagnostics',
      '-Dbootui.standalone.application-name=Orders',
      '-cp',
      [join(target, 'classes'), runtime].join(delimiter),
      source
    ],
    {cwd: testInfo.outputDir, env: {...process.env, BOOTUI_HOME: testInfo.outputPath('home')}, timeout: 60_000}
  )
  const exit = once(app, 'exit')
  app.stderr.pipe(process.stderr)
  try {
    const lines = createInterface({input: app.stdout})
    const url = await Promise.race([once(lines, 'line').then(([line]) => line), exit.then(() => null)])
    expect(url).toMatch(/^http:\/\/127\.0\.0\.1:\d+\/console\/$/)
    const api = new URL('/diagnostics', url).href
    const failures = []
    const writes = []
    page.on('pageerror', (error) => failures.push(error.message))
    page.on('response', (response) => {
      if (response.status() >= 400) failures.push(`${response.status()} ${response.url()}`)
    })
    await page.route('**/*', (route) => {
      const request = route.request()
      if (new URL(request.url()).origin !== new URL(url).origin) {
        failures.push(request.url())
        return route.abort()
      }
      if (request.method() !== 'GET') writes.push(request.url())
      return route.continue()
    })

    await page.goto(`${url}#/scorecard`)
    await expect(page.getByText(/Plain Java · Java/).first()).toBeVisible()
    await expect(page.getByText('Disabled / unavailable').first()).toBeVisible()
    await page.goto(`${url}#/beans`)
    await expect(page.locator('main')).toContainText('Plain Java has no managed bean container.')
    await page.goto(`${url}#/http-exchanges`)
    await expect(page.locator('main')).toContainText('HTTP Exchanges requires the BootUI Jakarta Servlet filter.')
    await page.goto(`${url}#/dependencies`)
    await expect(page.getByRole('row').filter({hasText: 'com.julien-dubois.bootui:bootui-engine'})).toContainText(
      'BootUI module'
    )
    await expect(page.getByRole('row').filter({hasText: 'org.slf4j:slf4j-api'})).toContainText('BootUI runtime library')
    await expect(page.locator('main')).toContainText('Vulnerability scanning is unavailable.')
    await expect(page.locator('main')).not.toContainText('Vulnerable')
    await expect(page.getByRole('columnheader')).toHaveText(['Package', 'Version', 'Source'])
    await page.goto(`${url}#/cli`)
    await expect(page.locator('main')).toContainText(`${api}/cli`)
    await expect(page.getByText('bootui threads', {exact: true})).toBeVisible()
    await expect(page.getByText('bootui http exchanges', {exact: true})).toHaveCount(0)
    await expect(page.getByText('bootui http routes', {exact: true})).toHaveCount(0)
    await expect(page.getByText('bootui vulnerabilities scan', {exact: true})).toHaveCount(0)
    await page.goto(`${url}#/mcp-server`)
    await expect(page.locator('main')).toContainText('Off by default for plain Java.')
    await expect(page.locator('#mcp-remote-agent')).toHaveCount(0)
    await expect(page.locator('#mcp-client-vscode-panel')).toContainText(`${api}/mcp`)
    const toggle = page.getByLabel('Enable MCP server')
    await expect(toggle).not.toBeChecked()
    expect(writes).toEqual([])
    await toggle.click()
    await expect(toggle).toBeChecked()
    expect(writes).toEqual([`${api}/mcp-server/toggle`])
    expect(failures).toEqual([])
  } finally {
    app.stdin.end()
    await exit
  }
  expect(app.exitCode).toBe(0)
})
