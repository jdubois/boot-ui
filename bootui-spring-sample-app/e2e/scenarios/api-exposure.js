// @ts-check

export function registerApiExposureTest(test, expect) {
  test('shows the runtime API exposure inventory only after an explicit scan', async ({openView, page}) => {
    const scans = []
    page.on('request', (request) => {
      if (request.method() === 'POST' && request.url().endsWith('/api/rest-api/scan')) scans.push(request)
    })

    await openView('rest-api', 'REST API')
    const inventory = page.getByRole('region', {name: 'API exposure inventory'})
    await expect(inventory).toBeVisible()
    expect(scans).toHaveLength(0)

    const responsePromise = page.waitForResponse(
      (response) => response.request().method() === 'POST' && response.url().endsWith('/api/rest-api/scan')
    )
    await page.getByRole('button', {name: 'Run REST API checks'}).click()
    const response = await responsePromise
    expect(response.ok()).toBe(true)
    const report = await response.json()
    expect(report.exposure.source).toBe('LIVE')
    expect(report.exposure.endpoints.some((endpoint) => endpoint.path === '/api/errors/not-found')).toBe(true)
    expect(report.exposure.endpoints.every((endpoint) => !endpoint.path.startsWith('/bootui/'))).toBe(true)

    await expect(inventory).toContainText('Runtime mappings')
    const table = inventory.getByRole('region', {name: 'API exposure endpoints'})
    await expect(table).toHaveAttribute('tabindex', '0')
    const dimensions = await table.evaluate((element) => ({
      height: element.clientHeight,
      contentHeight: element.scrollHeight
    }))
    expect(dimensions.contentHeight).toBeGreaterThan(dimensions.height)
    await table.focus()
    await page.keyboard.press('End')
    await expect.poll(() => table.evaluate((element) => element.scrollTop)).toBeGreaterThan(0)
    const row = inventory.locator('tbody tr', {hasText: '/api/errors/not-found'})
    await expect(row).toBeVisible()
    await expect(row).toContainText('Not available')
    await inventory.getByLabel('Show endpoints').selectOption('unknown')
    await expect(row).toBeVisible()
    expect(scans).toHaveLength(1)
  })
}
