// @ts-check
export function registerTailscaleAccessTests(test, expect, {uiPath = '/bootui', apiPath = '/bootui/api'} = {}) {
  const endpoint = `${apiPath}/tailscale-access`
  const path = `${uiPath}/#/tailscale-access`
  const splitMounts = !apiPath.startsWith(`${uiPath}/`)
  const command = (port) => `tailscale serve --https=8443 --set-path=${uiPath} http://127.0.0.1:${port}${uiPath}`
  const access = (page) => page.getByRole('switch', {name: 'Enable Tailscale access'})

  test('Tailscale Access keeps forwarded requests view-only and honors both mounts', async ({page}) => {
    // Keep the suite's X-Forwarded-For marker. The real server, not the browser hostname, decides.
    await page.goto(path)
    await expect(page.getByRole('heading', {name: 'Tailscale Access', exact: true})).toBeVisible()
    await expect(access(page)).toBeDisabled()
    await expect(page.getByRole('button', {name: 'Check Tailscale configuration'})).toHaveCount(0)
    await expect(access(page)).toHaveAccessibleDescription(/Change this from the machine/)
    await expect(page.getByText('Through a proxy', {exact: true})).toBeVisible()
    await expect(page.getByRole('heading', {name: 'Access log'})).toBeVisible()
    await expect(page.getByRole('heading', {name: 'Readiness checks'})).toHaveCount(0)
    await expect(page.getByRole('button', {name: 'Refresh log'})).toBeEnabled()
    await expect(page.getByRole('tablist', {name: 'Tailscale setup'})).toHaveCount(0)
    await page.locator('#tailscale-setup summary').press('Enter')
    const setup = page.getByRole('tabpanel')
    await expect(setup).toHaveCount(1)
    await expect(setup).toContainText('Tailscale Serve uses your Tailscale identity, not a BootUI token.')
    await expect(setup).not.toContainText('https://')
    if (splitMounts) {
      await expect(setup).toContainText('Configure two HTTPS routes')
      await expect(setup).toContainText(apiPath)
      await expect(setup).not.toContainText('tailscale serve --https')
    } else {
      await expect(setup).toContainText(command(new URL(page.url()).port))
    }
    const serve = page.getByRole('tab', {name: 'Tailscale Serve (recommended)'})
    await serve.press('ArrowRight')
    await expect(page.getByRole('tab', {name: 'Direct access with a token', selected: true})).toBeFocused()
    await expect(setup).toContainText('BootUI bearer token for non-local API access:')
    await expect(setup).toContainText('BOOTUI_AUTHENTICATION_TOKEN')
    await expect(setup).not.toContainText('bootui.allow-non-localhost=true')
    await page.keyboard.press('End')
    await expect(setup).toContainText('Never use Funnel')
    await expect(page.getByRole('button', {name: /^Copy:/})).toHaveCount(0)
  })

  test.describe('Tailscale Access on direct loopback', () => {
    test.use({extraHTTPHeaders: {}})

    test('checks the local account explicitly without enabling access', async ({page}) => {
      let checks = 0
      await page.route(`**${endpoint}/check`, async (route) => {
        checks++
        expect(route.request().method()).toBe('POST')
        await route.fulfill({
          json: {
            checkedAt: Date.now(),
            source: 'CLI',
            connection: 'CONNECTED',
            login: '******',
            displayName: 'Alex Example',
            hostname: 'dev.example.ts.net',
            httpsPort: 9443,
            hostAllowed: true,
            temporaryHost: false,
            magicDns: true,
            serve: true,
            funnel: false,
            checkId: 'sample',
            message: null
          }
        })
      })
      await page.goto(path)
      const panel = page.getByRole('region', {name: 'Tailscale access is OFF'})
      const check = panel.getByRole('button', {name: 'Check Tailscale configuration'})
      await expect(check).toBeVisible()
      await expect(page.getByRole('button', {name: 'Copy URL', exact: true})).toHaveCount(0)
      await expect(page.getByText(/Serve can use a different port/)).toBeVisible()
      expect(checks).toBe(0)
      await check.press('Enter')
      const users = panel.getByRole('region', {name: 'Allowed users: 0'})
      await expect(users).toContainText('Local account: Alex Example')
      await expect(page.getByText(`https://dev.example.ts.net:9443${uiPath}/`, {exact: true})).toBeVisible()
      await expect(page.getByRole('button', {name: 'Copy URL', exact: true})).toHaveCount(1)
      await expect(panel.getByRole('region', {name: 'This host'})).toContainText('dev.example.ts.net')
      await page.keyboard.press('Tab')
      await expect(users.getByRole('button', {name: 'Allow this user until restart'})).toBeFocused()
      await page.locator('#tailscale-setup summary').press('Enter')
      await expect(page.getByRole('tabpanel')).toContainText(`https://dev.example.ts.net:9443${apiPath}/panels`)
      await expect(access(page)).not.toBeChecked()
      expect(checks).toBe(1)
    })

    test('changes access from the keyboard and restores the sample policy', async ({page, request}) => {
      let checks = 0
      await page.route(`**${endpoint}/check`, async (route) => {
        checks++
        await route.fulfill({
          json: {
            checkedAt: Date.now(),
            source: 'CLI',
            connection: 'CONNECTED',
            login: '******',
            displayName: 'Alex Example',
            hostname: 'dev.example.ts.net',
            httpsPort: null,
            hostAllowed: true,
            temporaryHost: false,
            magicDns: true,
            serve: false,
            funnel: false,
            checkId: 'sample',
            message: null
          }
        })
      })
      const read = async () => (await request.get(endpoint)).json()
      const before = await read()
      expect(before).toMatchObject({enabled: false, canToggle: true, request: {origin: 'DIRECT'}, uiPath, apiPath})
      await page.goto(path)
      const control = access(page)
      await expect(control).toBeEnabled()
      const live = page.locator('main [role="status"][aria-live="polite"]').filter({hasText: 'Tailscale access'})
      await expect(live).toHaveCount(1)
      await expect(live).toContainText('Tailscale access is OFF')
      const denied = await request.get(`${apiPath}/overview`, {headers: {'Tailscale-Funnel-Request': '?1'}})
      expect(denied.status()).toBe(403)
      const log = page.getByRole('region', {name: 'Access log'})
      await log.getByRole('button', {name: 'Refresh log'}).click()
      await expect(log.getByText(`${before.accessLog.denied + 1} denied`, {exact: true})).toBeVisible()
      await expect(log.getByRole('row').nth(1)).toContainText('Funnel blocked')
      await log.getByText('Denials by reason since startup').click()
      await expect(log.getByRole('listitem').filter({hasText: 'Funnel blocked:'})).toBeVisible()
      try {
        const response = page.waitForResponse((r) => new URL(r.url()).pathname === `${endpoint}/toggle`)
        await control.press('Space')
        const write = await response
        expect(write.request().postDataJSON()).toEqual({enabled: true})
        expect(write.status()).toBe(200)
        await expect(control).toBeChecked()
        const panel = page.getByRole('region', {name: 'Tailscale access is ON'})
        await expect(panel).toContainText('This switch controls access to BootUI only.')
        if (splitMounts) {
          await expect(panel.getByRole('button', {name: 'Copy command'})).toHaveCount(0)
          await expect(panel).toContainText('The console and API use separate paths')
        } else {
          await expect(panel.getByRole('button', {name: 'Copy command'})).toBeVisible()
          await expect(panel).toContainText(command(before.port))
        }
        expect(checks).toBe(1)
        await expect(control).toBeFocused()
        await expect(live).toContainText('Tailscale access is ON')
        await expect(control).toHaveAccessibleDescription(/Only listed users with a valid identity/)
        expect((await read()).enabled).toBe(true)
        await control.press('Space')
        await expect(control).not.toBeChecked()
        expect(checks).toBe(1)
        await expect(live).toContainText('Tailscale access is OFF')
        expect((await read()).enabled).toBe(false)
      } finally {
        // Restore the default for the rest of the forwarded suite even on assertion failure.
        if ((await read()).enabled) {
          const {cookies} = await request.storageState()
          const xsrf = cookies.find((cookie) => cookie.name === 'XSRF-TOKEN')
          const restored = await request.post(`${endpoint}/toggle`, {
            headers: xsrf ? {'X-XSRF-TOKEN': xsrf.value} : {},
            data: {enabled: false}
          })
          expect(restored.status()).toBe(200)
          expect((await read()).enabled).toBe(false)
        }
      }
    })
  })
}
