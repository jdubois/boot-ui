// @ts-check
import {acceptConfirm, expect, test} from './fixtures.js'
import {registerHeapFileTests} from '../scenarios/heap-file.js'

const busyMessage = "Operation 'heap-dump.analyze' cannot start while 'heap-dump.capture' is in progress."

test.describe('Heap Dump view', () => {
  test('keeps captured dumps and settings reachable without a live scan', async ({openView, page}) => {
    await openView('heap-dump', 'Heap Dump')

    await expect(page.getByText(/Local heap dumps can contain unmasked secrets/)).toBeVisible()
    await expect(page.getByRole('tabpanel', {name: 'Live heap'})).toContainText('heap used')
    await expect(page.getByRole('tab', {name: /Captured dumps \d+/})).toBeInViewport()
    await page.getByRole('button', {name: 'Capture settings'}).click()
    await expect(page.getByLabel('Live objects only (run GC first)')).toBeChecked()
    await expect(page.getByText(/Output directory:/)).toContainText('free')

    await expect(page.getByRole('button', {name: 'Analyze live heap'})).toBeEnabled()
    await expect(page.getByRole('button', {name: /Capture heap dump/})).toBeEnabled()
  })

  test('analyzing the live heap populates the class histogram', async ({openView, page}) => {
    await openView('heap-dump', 'Heap Dump')

    const histogramCard = page.locator('.card', {hasText: 'Live classes by shallow size'})
    await expect(histogramCard).toContainText('No heap analysis yet')

    await page.getByRole('button', {name: 'Analyze live heap'}).click()

    const rows = histogramCard.locator('tbody tr')
    await expect.poll(async () => rows.count(), {timeout: 15_000}).toBeGreaterThan(0)
    await expect(histogramCard).not.toContainText('No heap analysis yet')

    await expect(histogramCard).toContainText('Analyzed')
    await expect(page.getByRole('tab', {name: /Captured dumps/})).toBeInViewport()
  })

  test('keeps the class prefix filter editable when no classes match', async ({openView, page}) => {
    await openView('heap-dump', 'Heap Dump')

    const histogramCard = page.locator('.card', {hasText: 'Live classes by shallow size'})
    await page.getByRole('button', {name: 'Analyze live heap'}).click()

    const rows = histogramCard.locator('tbody tr')
    await expect.poll(async () => rows.count(), {timeout: 15_000}).toBeGreaterThan(0)

    const filter = histogramCard.getByPlaceholder('Filter by class prefix…')
    await filter.fill('zzzz.bootui.NoSuchClass')

    await expect(histogramCard).toContainText('No classes match the current filter')
    await expect(filter).toBeEnabled()

    await filter.fill('')

    await expect.poll(async () => rows.count(), {timeout: 15_000}).toBeGreaterThan(0)
    await expect(histogramCard).not.toContainText('No classes match the current filter')
  })

  test('shows a warning when another heap action owns admission', async ({openView, page}) => {
    await page.route(
      (url) => url.pathname === '/bootui/api/heap-dump/analyze',
      async (route) => {
        await route.fulfill({
          status: 409,
          contentType: 'application/json',
          body: JSON.stringify({
            error: 'BootUI action already in progress',
            operation: 'heap-dump.analyze',
            activeOperation: 'heap-dump.capture',
            message: busyMessage
          })
        })
      }
    )

    await openView('heap-dump', 'Heap Dump')
    const lastActionCard = page.getByRole('tabpanel', {name: 'Live heap'}).getByRole('heading')
    const reportBeforeConflict = (await lastActionCard.textContent()) ?? ''

    await page.getByRole('button', {name: 'Analyze live heap'}).click()

    await expect(page.getByRole('status')).toHaveText(busyMessage)
    await expect(lastActionCard).toHaveText(reportBeforeConflict)
    await expect(page.locator('.alert-danger')).toHaveCount(0)
    await expect(page.getByRole('button', {name: 'Analyze live heap'})).toBeEnabled()
  })
})

registerHeapFileTests(test, expect, acceptConfirm)
