// @ts-check
export function registerTailscaleAccessTests(test, expect, {uiPath = '/bootui', apiPath = '/bootui/api'} = {}) {
  const endpoint = `${apiPath}/tailscale-access`
  const path = `${uiPath}/#/tailscale-access`
  const access = (page) => page.getByRole('switch', {name: 'Enable Tailscale access'})

  test('Tailscale Access keeps forwarded requests view-only and honors both mounts', async ({page}) => {
    // Keep the suite's X-Forwarded-For marker. The real server, not the browser hostname, decides.
    await page.goto(path)
    await expect(page.getByRole('heading', {name: 'Tailscale Access', exact: true})).toBeVisible()
    await expect(access(page)).toBeDisabled()
    await expect(access(page)).toHaveAccessibleDescription(/Change this from the machine/)
    await expect(page.getByText('Through a proxy', {exact: true})).toBeVisible()
    await expect(page.getByRole('heading', {name: 'Access log'})).toBeVisible()
    await expect(page.getByRole('button', {name: 'Refresh log'})).toBeEnabled()
    await expect(page.getByRole('tablist', {name: 'Tailscale setup'})).toHaveCount(0)
    await page.locator('#tailscale-setup summary').press('Enter')
    const setup = page.getByRole('tabpanel')
    await expect(setup).toHaveCount(1)
    await expect(setup).toContainText(`:8443${uiPath}/`)
    await expect(setup).toContainText(`:8443${apiPath}/panels`)
    await expect(setup).toContainText(`http://127.0.0.1:${new URL(page.url()).port}`)
    const serve = page.getByRole('tab', {name: 'Serve (recommended)'})
    await serve.press('ArrowRight')
    await expect(page.getByRole('tab', {name: 'Direct bind + token', selected: true})).toBeFocused()
    await expect(setup).toContainText('BOOTUI_AUTHENTICATION_TOKEN')
    await expect(setup).toContainText(`${apiPath}/panels`)
    await page.keyboard.press('End')
    await expect(setup).toContainText('Never use Funnel')
    await expect(page.getByRole('button', {name: /^Copy:/})).toHaveCount(0)
  })

  test.describe('Tailscale Access on direct loopback', () => {
    test.use({extraHTTPHeaders: {}})

    test('changes access from the keyboard and restores the sample policy', async ({page, request}) => {
      const read = async () => (await request.get(endpoint)).json()
      const before = await read()
      expect(before).toMatchObject({enabled: false, canToggle: true, request: {origin: 'DIRECT'}})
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
        await expect(control).toBeFocused()
        await expect(live).toContainText('Tailscale access is ON')
        await expect(control).toHaveAccessibleDescription(/Only listed users with a valid identity/)
        expect((await read()).enabled).toBe(true)
        await control.press('Space')
        await expect(control).not.toBeChecked()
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
