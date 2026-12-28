// @ts-check
export function registerTailscaleAccessTests(test, expect, {uiPath = '/bootui', apiPath = '/bootui/api'} = {}) {
  const endpoint = `${apiPath}/tailscale-access`
  const path = `${uiPath}/#/tailscale-access`
  const guard = (page) => page.getByRole('switch', {name: 'Enable Tailscale identity guard'})

  test('Tailscale Access keeps forwarded requests view-only and honors both mounts', async ({page}) => {
    // Keep the suite's X-Forwarded-For marker. The real server, not the browser hostname, decides.
    await page.goto(path)
    await expect(page.getByRole('heading', {name: 'Tailscale Access', exact: true})).toBeVisible()
    await expect(guard(page)).toBeDisabled()
    await expect(guard(page)).toHaveAccessibleDescription(/Change this from the machine/)
    await expect(page.getByText('Through a proxy', {exact: true})).toBeVisible()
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

    test('changes the guard from the keyboard and restores the sample policy', async ({page, request}) => {
      const read = async () => (await request.get(endpoint)).json()
      const before = await read()
      expect(before).toMatchObject({enabled: false, canToggle: true, request: {origin: 'DIRECT'}})
      await page.goto(path)
      const control = guard(page)
      await expect(control).toBeEnabled()
      const live = page.locator('main [role="status"][aria-live="polite"]').filter({hasText: 'Identity guard'})
      await expect(live).toHaveCount(1)
      await expect(live).toContainText('Identity guard is OFF')
      try {
        const response = page.waitForResponse((r) => new URL(r.url()).pathname === `${endpoint}/toggle`)
        await control.press('Space')
        const write = await response
        expect(write.request().postDataJSON()).toEqual({enabled: true})
        expect(write.status()).toBe(200)
        await expect(control).toBeChecked()
        await expect(control).toBeFocused()
        await expect(live).toContainText('Identity guard is ON')
        await expect(control).toHaveAccessibleDescription(/Stop Serve/)
        expect((await read()).enabled).toBe(true)
        await control.press('Space')
        await expect(control).not.toBeChecked()
        await expect(live).toContainText('Identity guard is OFF')
        expect((await read()).enabled).toBe(false)
      } finally {
        // A failed assertion must not strand the rest of the (forwarded) suite behind an ON guard.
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
