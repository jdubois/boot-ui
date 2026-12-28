// @ts-check
import {acceptConfirm, expect, test} from './fixtures.js'
import {registerHeapFileTests} from '../../../bootui-spring-sample-app/e2e/scenarios/heap-file.js'

test.describe('Heap Dump (Quarkus)', () => {
  test('analyzes the live heap and renders a class histogram', async ({openView, page}) => {
    await openView('heap-dump', 'Heap Dump')

    await page.getByRole('button', {name: 'Analyze live heap'}).click()

    await expect(page.getByRole('tabpanel', {name: 'Live heap'})).toContainText('Analyzed', {timeout: 20_000})
    await expect(page.locator('main')).toContainText('objects')
    await expect(page.locator('table').filter({hasText: 'Class'}).locator('tbody tr').first()).toBeVisible()
  })

  registerHeapFileTests(test, expect, acceptConfirm)
})
