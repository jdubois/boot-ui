// @ts-check
export function registerHeapFileTests(test, expect, acceptConfirm) {
  test('reveals the captured dump for local analysis and deletes it', async ({page}) => {
    await page.goto('/bootui/#/heap-dump')
    const live = page.getByRole('tab', {name: 'Live heap'})
    const files = page.getByRole('tab', {name: /Captured dumps/})
    const panel = page.getByRole('tabpanel', {name: /Captured dumps/})
    await live.press('ArrowRight')
    await expect(files).toBeFocused()
    await expect(panel).toBeVisible()
    await files.press('ArrowLeft')
    await expect(live).toBeFocused()

    await page.getByRole('button', {name: 'Capture heap dump'}).click()
    const response = page.waitForResponse((r) => new URL(r.url()).pathname.endsWith('/heap-dump/capture'))
    await acceptConfirm(page)
    const report = await (await response).json()
    expect(report.capture.status).toBe('CAPTURED')
    const row = panel.getByRole('row').filter({has: page.getByText(report.capture.message, {exact: true})})
    try {
      await expect(files).toHaveAttribute('aria-selected', 'true')
      await expect(files).toContainText(String(report.dumpCount))
      await expect(row).toBeFocused()
      await expect(row).toBeInViewport()
      await expect(panel).toContainText(report.outputDirectory)
      await expect(panel).toContainText('Eclipse Memory Analyzer')
      await live.click()
      await expect(page.getByRole('table', {name: 'Live class histogram'})).toBeVisible()
      await page.getByRole('button', {name: /Latest dump/}).click()
      await expect(row).toBeFocused()
    } finally {
      await files.click()
      await row.getByRole('button', {name: 'Delete'}).click()
      await acceptConfirm(page)
      await expect(row).toHaveCount(0)
    }
  })
}
