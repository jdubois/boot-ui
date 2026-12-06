import {test, expect} from '@playwright/test'

async function expectReadingPositionToStay(page, heading) {
  const positions = await heading.evaluate(async (element) => {
    const top = window.scrollY + element.getBoundingClientRect().top + 24
    window.scrollTo({top, behavior: 'instant'})
    const samples = []
    const started = performance.now()
    while (performance.now() - started < 1600) {
      await new Promise(requestAnimationFrame)
      samples.push({top: window.scrollY, hash: window.location.hash})
    }
    return {top, samples}
  })

  expect(positions.samples.every(({hash}) => hash === '')).toBe(true)
  expect(Math.max(...positions.samples.map(({top}) => Math.abs(top - positions.top)))).toBeLessThanOrEqual(1)
}

test('reading an article does not navigate to or snap back to its heading', async ({page}) => {
  await page.goto('/workshop/participant-worksheet')
  await page.getByRole('button', {name: 'Decline', exact: true}).click()
  await expectReadingPositionToStay(page, page.getByRole('heading', {name: 'Requests and observations', exact: true}))
})

test('closely spaced headings do not cause an automatic scrolling loop', async ({page}) => {
  await page.goto('/specification')
  await page.getByRole('button', {name: 'Decline', exact: true}).click()
  const heading = page.getByRole('heading', {name: '2.1 Primary goal', exact: true})
  const separation = await heading.evaluate((element) => {
    const previous = element.previousElementSibling
    return element.getBoundingClientRect().top - previous.getBoundingClientRect().top
  })
  expect(separation).toBeLessThan(200)
  await expectReadingPositionToStay(page, heading)
})

test('sidebar follows the section being read without changing the address', async ({page}, testInfo) => {
  await page.goto('/workshop/participant-worksheet')
  await page.getByRole('button', {name: 'Decline', exact: true}).click()
  if (testInfo.project.name === 'mobile') {
    await page.getByRole('button', {name: 'toggle sidebar', exact: true}).click()
  }

  const sidebar = page.locator('.vp-sidebar')
  const requests = sidebar.getByRole('link', {name: 'Requests and observations', exact: true})
  const approval = sidebar.getByRole('link', {name: 'Approval', exact: true})

  await page.evaluate(() => {
    const heading = document.getElementById('requests-and-observations')
    window.scrollTo({top: window.scrollY + heading.getBoundingClientRect().top, behavior: 'instant'})
  })
  await expect(requests).toHaveAttribute('aria-current', 'location')
  await expect(page).toHaveURL(/\/participant-worksheet$/)

  // An explicitly visited hash must not leave the old section highlighted after scrolling.
  await requests.click()
  await expect(page).toHaveURL(/#requests-and-observations$/)
  await page.evaluate(() => {
    const heading = document.getElementById('approval')
    window.scrollTo({top: window.scrollY + heading.getBoundingClientRect().top, behavior: 'instant'})
  })
  await expect(approval).toHaveAttribute('aria-current', 'location')
  await expect(requests).not.toHaveAttribute('aria-current')
  await expect(requests).not.toHaveClass(/(?:^|\s)active(?:\s|$)/)
  await expect(page).toHaveURL(/#requests-and-observations$/)
  await expect(sidebar.locator('[aria-current="location"]')).toHaveCount(1)

  await page.evaluate(() => window.scrollTo({top: document.documentElement.scrollHeight, behavior: 'instant'}))
  await expect(sidebar.getByRole('link', {name: 'Handoff', exact: true})).toHaveAttribute('aria-current', 'location')
  await expect(sidebar.locator('[aria-current="location"]')).toHaveCount(1)

  await page.goto('/privacy')
  await expect(sidebar.locator('[aria-current="location"]')).toHaveCount(0)
})

test('explicit heading links, deep links and browser history still navigate', async ({page}, testInfo) => {
  await page.goto('/workshop/participant-worksheet')
  await page.getByRole('button', {name: 'Decline', exact: true}).click()

  if (testInfo.project.name === 'mobile') {
    await page.getByRole('button', {name: 'toggle sidebar', exact: true}).click()
  }
  await page.locator('.vp-sidebar').getByRole('link', {name: 'Requests and observations', exact: true}).click()
  await expect(page).toHaveURL(/#requests-and-observations$/)
  if (testInfo.project.name === 'mobile') {
    await page.getByRole('button', {name: 'toggle sidebar', exact: true}).click()
  }
  await expect(page.getByRole('heading', {name: 'Requests and observations', exact: true})).toBeInViewport()

  await page.locator('#approval .header-anchor').click()
  await expect(page).toHaveURL(/#approval$/)
  await page.goBack()
  await expect(page).toHaveURL(/#requests-and-observations$/)
  await expect(page.getByRole('heading', {name: 'Requests and observations', exact: true})).toBeInViewport()
  await page.goForward()
  await expect(page).toHaveURL(/#approval$/)
  await expect(page.getByRole('heading', {name: 'Approval', exact: true})).toBeInViewport()

  const response = await page.goto('/privacy#your-rights-and-contact')
  expect(response?.status()).toBe(200)
  await expect(page.getByRole('heading', {name: 'Your rights and contact', exact: true})).toBeInViewport()
})

test('back restores the reading position after navigating to another page', async ({page}) => {
  await page.goto('/workshop/participant-worksheet')
  await page.getByRole('button', {name: 'Decline', exact: true}).click()
  await page.evaluate(() => window.scrollTo({top: 1200, behavior: 'instant'}))
  const position = await page.evaluate(() => window.scrollY)
  expect(position).toBeGreaterThan(0)

  await page.goto('/privacy')
  await page.goBack()
  await expect(page).toHaveURL(/\/workshop\/participant-worksheet$/)
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBeCloseTo(position, 0)
})

test('CI headings retain their permalinks and legacy anchors', async ({page}) => {
  const headings = [
    ['add-bootui-to-github-actions', 'quick-start-github-actions'],
    ['what-appears-in-github-actions', 'results'],
    ['optional-complete-sample', 'try-a-complete-sample']
  ]

  await page.goto('/ci')
  await page.getByRole('button', {name: 'Decline', exact: true}).click()
  for (const [id, legacyId] of headings) {
    const heading = page.locator(`h2#${id}`)
    await expect(heading.locator('.header-anchor')).toHaveAttribute('href', `#${id}`)
    await expect(heading.locator(`#${legacyId}`)).toHaveCount(1)
    await page.goto(`/ci#${legacyId}`)
    await expect(heading).toBeInViewport()
  }
})

test('malformed same-page fragments do not break navigation', async ({page}) => {
  const errors = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto('/privacy')
  await page.getByRole('button', {name: 'Decline', exact: true}).click()
  await page.evaluate(
    () =>
      new Promise((resolve) => {
        window.addEventListener('hashchange', () => requestAnimationFrame(resolve), {once: true})
        window.location.hash = '#invalid%ZZ'
      })
  )
  expect(errors).toEqual([])
  await expect(page.locator('h1')).toBeVisible()
})
