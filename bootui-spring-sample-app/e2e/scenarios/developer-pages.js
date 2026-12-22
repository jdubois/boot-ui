// @ts-check

export function registerDeveloperPagesTests(test, expect) {
  test('developer pages leave the sample home page and JSON errors alone', async ({page}) => {
    const home = await page.goto('/')
    expect(home.status()).toBe(200)
    await expect(page.locator('body')).not.toContainText('Your application is running')
    const response = await page.request.get('/api/sample/boo', {headers: {Accept: 'application/json'}})
    expect(response.status()).toBe(404)
    expect((await response.json()).status).toBe(404)
  })

  test('developer pages suggest a declared GET route without replaying it', async ({page}) => {
    const requests = []
    page.on('request', (request) => requests.push(request.url()))
    const response = await page.goto('/api/sample/boo?token=private')
    expect(response.status()).toBe(404)
    await expect(page.getByRole('heading', {name: '404 Page not found'})).toBeVisible()
    await expect(page.getByRole('main')).toContainText('GET /api/sample/boom')
    await expect(page.locator('body')).not.toContainText('private')
    await expect(page.getByRole('link', {name: 'View mappings'})).toHaveAttribute('href', '/bootui/#/mappings')
    await page.keyboard.press('Tab')
    await expect(page.getByRole('link', {name: 'Open BootUI'})).toBeFocused()
    await page.keyboard.press('Tab')
    await expect(page.getByRole('link', {name: 'Open HTTP Probe'})).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(page).toHaveURL(/#\/http-probe\?method=GET&path=%2Fapi%2Fsample%2Fboom/i)
    expect(requests.filter((url) => new URL(url).pathname === '/api/sample/boom')).toHaveLength(0)
  })

  test('developer pages open the failed request without disclosing its message', async ({page}) => {
    await page.setViewportSize({width: 320, height: 640})
    await page.emulateMedia({colorScheme: 'dark'})
    const response = await page.goto('/api/sample/boom')
    expect(response.status()).toBe(500)
    expect(response.headers()['cache-control']).toContain('no-store')
    await expect(page.getByRole('heading', {name: '500 Internal server error'})).toBeVisible()
    await expect(page.getByRole('main')).toContainText('IllegalStateException')
    await expect(page.getByRole('main')).toContainText(/Controller\..*boom.*:\d+/)
    await expect(page.locator('body')).not.toContainText('Sample failure')
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
    const inspect = page.getByRole('link', {name: 'Inspect request'})
    await expect(inspect).toHaveAttribute(
      'href',
      `/bootui/#/activity?request=${response.headers()['x-bootui-request-id']}`
    )
    await inspect.click()
    await expect(page.getByRole('dialog', {name: 'Request profile'})).toContainText('/api/sample/boom')
  })
}
