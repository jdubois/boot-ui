import {test, expect} from '@playwright/test'
import {readFileSync} from 'node:fs'

const release = JSON.parse(readFileSync(new URL('../../../docs/ci/release.json', import.meta.url), 'utf8'))

test.beforeEach(async ({page}) => {
  await page.addInitScript(() => localStorage.setItem('jdubois-analytics-consent', 'denied'))
})

async function checkContrast(page, selectors) {
  const results = await page.evaluate((targets) => {
    const color = (value) => {
      const parts = value.match(/[\d.]+/g).map(Number)
      return [...parts.slice(0, 3), parts[3] ?? 1]
    }
    const composite = (foreground, background) => {
      const alpha = foreground[3]
      return foreground.slice(0, 3).map((value, index) => value * alpha + background[index] * (1 - alpha))
    }
    const luminance = (rgb) => {
      const channels = rgb.map((value) => {
        const channel = value / 255
        return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4
      })
      return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]
    }
    return targets.map((selector) => {
      const element = document.querySelector(selector)
      if (!element || !element.getClientRects().length) return {selector, missing: true}
      const ancestors = []
      for (let node = element; node; node = node.parentElement) ancestors.unshift(node)
      const background = ancestors.reduce(
        (base, node) => composite(color(getComputedStyle(node).backgroundColor), base),
        [255, 255, 255]
      )
      const foreground = composite(color(getComputedStyle(element).color), background)
      const light = Math.max(luminance(foreground), luminance(background))
      const dark = Math.min(luminance(foreground), luminance(background))
      return {selector, ratio: (light + 0.05) / (dark + 0.05)}
    })
  }, selectors)

  for (const result of results) {
    expect(result.missing, `${result.selector} should be visible`).not.toBe(true)
    expect(result.ratio, `${result.selector} contrast`).toBeGreaterThanOrEqual(4.5)
  }
}

test('launch quickstart appears on the homepage only with a supporting release', async ({page, request}) => {
  await page.addInitScript(() => {
    const capture = (text) => sessionStorage.setItem('copied', text)
    Object.defineProperty(navigator, 'clipboard', {
      value: {writeText: async (text) => capture(text)}
    })
    document.execCommand = (command) => {
      if (command !== 'copy') return false
      capture(document.activeElement.value ?? document.getSelection().toString())
      return true
    }
  })
  const [major, minor] = release.version?.split('.').map(Number) ?? []
  await page.goto('/#run-from-source')
  const start = page.locator('.run-start.ready')
  const homeQuickstart = page.getByRole('heading', {name: 'Try BootUI in your app'})
  if (release.available && (major > 2 || (major === 2 && minor >= 9))) {
    await expect(start).toBeVisible()
    // Let VuePress finish scrolling to the fragment before measuring the padded heading's text.
    await expect
      .poll(() => homeQuickstart.evaluate((heading) => Math.abs(heading.getBoundingClientRect().top)))
      .toBeLessThanOrEqual(1)
    await expect(homeQuickstart.locator('span')).toBeInViewport({ratio: 1})
    const title = await homeQuickstart.locator('span').boundingBox()
    const navbar = await page.locator('.vp-navbar').boundingBox()
    expect(title.y).toBeGreaterThan(navbar.y + navbar.height)
  } else {
    await expect(homeQuickstart).toHaveCount(0)
    await page.goto('/setup#run-from-source')
  }
  const agent = start.getByRole('tab', {name: 'Coding agent'})
  const manual = start.getByRole('tab', {name: 'Install manually'})
  const copy = start.getByRole('button', {name: 'Copy prompt'})
  await expect(agent).toHaveAttribute('aria-selected', 'true')
  await expect(copy).toBeInViewport({ratio: 1})
  await expect(start.getByText(/install\.ps1/)).toBeHidden()
  const prompt = start.locator('.run-prompt')
  await expect(prompt).toContainText('https://www.julien-dubois.com/boot-ui/llms.txt')
  await expect(prompt).toContainText('install it if missing')
  await expect(prompt).toContainText('bootui run')
  await expect(start.getByText(/The CLI stays installed/)).toBeVisible()
  await copy.press('Enter')
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('copied')?.trim())).toBe(await prompt.innerText())
  await expect(start.getByRole('status')).toContainText('Copied')
  await agent.press('ArrowRight')
  await expect(manual).toBeFocused()
  await expect(manual).toHaveAttribute('aria-selected', 'true')
  await expect(copy).toBeHidden()
  await expect(start.getByText(/install\.ps1/)).toBeVisible()
  await expect(start.getByText(/install\.sh/)).toBeVisible()
  await start.locator('.vp-copy-code-button:visible').last().press('Enter')
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('copied')?.trim())).toBe('bootui run')
  await manual.press('ArrowLeft')
  await expect(copy).toBeVisible()
  await start.locator('summary').press('Enter')
  await expect(start.locator('details').getByText('--no-mcp')).toBeVisible()
  const guide = await request.get('/llms.txt')
  expect(guide.ok()).toBe(true)
  const instructions = await guide.text()
  expect(instructions).toContain('bootui run --help')
  expect(instructions).toContain('run.instanceId')
  expect(instructions).toContain('Ctrl+C')
})

test('setup keeps the launch prompt readable when clipboard access is denied', async ({page}) => {
  await page.addInitScript(() => Object.defineProperty(navigator, 'clipboard', {value: undefined}))
  await page.goto('/setup#run-from-source')
  const start = page.locator('.run-start.ready')
  await start.getByRole('button', {name: 'Copy prompt'}).click()
  await expect(start.getByRole('status')).toContainText('copy it manually')
  const prompt = start.locator('.run-prompt')
  await expect(prompt).toBeVisible()
  await expect(prompt).toContainText('without editing project files')
  await expect(start.getByText(/The CLI stays installed/)).toBeVisible()
})

test('homepage quickstart and reference sections share the hero and video edges', async ({page}) => {
  await page.goto('/')
  const edges = (locator) =>
    locator.evaluate((element) => {
      const {left, right} = element.getBoundingClientRect()
      return {left, right}
    })
  const hero = await edges(page.locator('.vp-hero'))
  expect(await edges(page.locator('.bootui-showcase-video'))).toEqual(hero)
  const quickstart = page.locator('.bootui-home-start')
  if (await quickstart.count()) expect(await edges(quickstart)).toEqual(hero)
  const reference = page.locator('.vp-home > [vp-content]')
  expect(await edges(reference)).toEqual(hero)
  for (const table of await reference.getByRole('table').all()) {
    const row = await edges(table.getByRole('row').first())
    expect(Math.abs(row.right - hero.right)).toBeLessThanOrEqual(1)
  }
})

test('homepage headline selects and types each verb without moving the copy', async ({page}) => {
  const start = new Date('2026-01-01T12:00:00Z')
  await page.clock.install({time: start})
  await page.clock.pauseAt(new Date(start.getTime() + 60_000))
  await page.emulateMedia({reducedMotion: 'no-preference'})
  await page.goto('/')
  const heading = page.getByRole('heading', {name: 'Understand your Java application easily.', exact: true})
  const verb = heading.locator('.bootui-verb')
  const description = page.locator('.vp-hero-description')
  await expect(page.getByRole('button', {name: 'Pause automatic slideshow'})).toBeVisible()
  await expect(verb).toBeInViewport()
  await expect(verb).toHaveText('Understand')
  const position = await description.boundingBox()
  await page.clock.fastForward(2800)
  await expect(verb.locator('.selecting')).toHaveText('Understand')
  await page.clock.runFor(500)
  await expect(verb).toHaveText('T')
  expect(await description.boundingBox()).toEqual(position)
  await page.clock.runFor(300)
  await expect(verb).toHaveText('Tune')
  for (const word of ['Optimize', 'Observe', 'Audit', 'Fix', 'Pen test', 'Understand']) {
    await page.clock.fastForward(2000)
    await page.clock.runFor(800)
    await expect(verb).toHaveText(word)
    expect(await description.boundingBox()).toEqual(position)
  }

  await page.clock.fastForward(2000)
  await page.clock.runFor(500)
  await expect(verb).toHaveText('T')
  await page.emulateMedia({reducedMotion: 'reduce'})
  await expect(verb).toHaveText('Understand')
  await page.clock.fastForward(6000)
  await expect(verb).toHaveText('Understand')
})

test('homepage slideshow is keyboard operable and respects reduced motion', async ({page}) => {
  await page.emulateMedia({reducedMotion: 'reduce'})
  await page.goto('/')
  await page.bringToFront()

  await expect(page.getByRole('heading', {name: 'Understand your Java application easily.'})).toBeVisible()
  await expect(page.getByRole('link', {name: 'BootUI', exact: true})).toBeVisible()
  await page.keyboard.press('Tab')
  const skip = page.getByRole('link', {name: 'Skip to main content'})
  await expect(skip).toBeFocused()
  await skip.press('Enter')
  await expect(page.locator('#main-content')).toBeFocused()

  const carousel = page.getByRole('region', {name: 'BootUI screenshots'})
  await expect(carousel.locator('[aria-roledescription="slide"]')).toHaveCount(5)
  await expect(carousel.locator('[aria-roledescription="slide"]:visible')).toHaveCount(1)
  await expect(carousel.getByRole('button', {name: 'Start automatic slideshow'})).toBeVisible()
  await expect(carousel.getByRole('button', {pressed: true})).toHaveCount(1)

  const next = carousel.getByRole('button', {name: 'Next screenshot'})
  await next.focus()
  await next.press('Enter')
  await expect(carousel.getByRole('img', {name: 'BootUI application scorecard'})).toBeVisible()
  await expect(carousel.getByRole('status')).toHaveText('Scorecard, 2 of 5')
  await carousel.getByRole('button', {name: 'Show Quarkus advisor screenshot'}).click()
  await expect(carousel.getByRole('button', {name: 'Show Quarkus advisor screenshot'})).toHaveAttribute(
    'aria-pressed',
    'true'
  )
  await next.click()
  await expect(carousel.getByRole('img', {name: 'BootUI Live Activity screen'})).toBeVisible()
  const runtimeImage = page.locator('.bootui-home-runtime-image img')
  await runtimeImage.scrollIntoViewIfNeeded()
  await expect.poll(() => runtimeImage.evaluate((image) => image.naturalWidth)).toBeGreaterThan(0)
})

test('automatic rotation can be paused and stops when reduced motion is requested', async ({page}) => {
  await page.clock.install()
  await page.emulateMedia({reducedMotion: 'no-preference'})
  await page.goto('/')
  const carousel = page.getByRole('region', {name: 'BootUI screenshots'})
  await carousel.scrollIntoViewIfNeeded()
  const pause = carousel.getByRole('button', {name: 'Pause automatic slideshow'})
  await expect(pause).toBeVisible()
  await page.waitForTimeout(150)
  await page.clock.fastForward(7100)
  await expect(carousel.getByRole('img', {name: 'BootUI application scorecard'})).toBeVisible()
  await expect(carousel.getByRole('status')).toBeEmpty()

  await pause.click()
  await expect(carousel.getByRole('button', {name: 'Start automatic slideshow'})).toBeVisible()
  await page.mouse.move(0, 0)
  await page.clock.fastForward(8000)
  await expect(carousel.getByRole('img', {name: 'BootUI application scorecard'})).toBeVisible()

  const start = carousel.getByRole('button', {name: 'Start automatic slideshow'})
  await start.focus()
  await start.press('Enter')
  await expect(carousel.getByRole('button', {name: 'Pause automatic slideshow'})).toBeVisible()
  await page.emulateMedia({reducedMotion: 'reduce'})
  await expect(carousel.getByRole('button', {name: 'Start automatic slideshow'})).toBeVisible()
  await page.clock.fastForward(8000)
  await expect(carousel.getByRole('img', {name: 'BootUI application scorecard'})).toBeVisible()
})

test('carousel pauses for hover, keyboard focus, and offscreen content', async ({page}) => {
  await page.clock.install()
  await page.emulateMedia({reducedMotion: 'no-preference'})
  await page.goto('/')
  const carousel = page.getByRole('region', {name: 'BootUI screenshots'})
  await carousel.scrollIntoViewIfNeeded()
  await expect(carousel.getByRole('button', {name: 'Pause automatic slideshow'})).toBeVisible()
  await page.waitForTimeout(150)

  await carousel.hover()
  await page.clock.fastForward(8000)
  await expect(carousel.getByRole('img', {name: 'BootUI Live Activity screen'})).toBeVisible()
  await page.mouse.move(0, 0)
  await page.clock.fastForward(7100)
  await expect(carousel.getByRole('img', {name: 'BootUI application scorecard'})).toBeVisible()

  await carousel.getByRole('button', {name: 'Next screenshot'}).focus()
  const start = carousel.getByRole('button', {name: 'Start automatic slideshow'})
  await expect(start).toBeVisible()
  await page.clock.fastForward(8000)
  await expect(carousel.getByRole('img', {name: 'BootUI application scorecard'})).toBeVisible()

  await start.focus()
  await start.press('Enter')
  await page.evaluate(() => window.scrollTo({top: document.documentElement.scrollHeight, behavior: 'instant'}))
  await expect(carousel).not.toBeInViewport()
  await page.waitForTimeout(150)
  await page.clock.fastForward(8000)
  await expect(carousel.getByRole('img', {name: 'BootUI application scorecard'})).toBeVisible()
})

test('showcase precedes the getting-started paths and reports playback failures', async ({page}) => {
  await page.addInitScript(() => {
    HTMLMediaElement.prototype.play = () => Promise.reject(new Error('Playback unavailable'))
  })
  await page.goto('/')
  const showcase = page.getByRole('region', {name: 'See BootUI in under five minutes'})
  const video = showcase.locator('video')
  await expect(video).toHaveAttribute('controls', '')
  await expect(video).toHaveAttribute('preload', 'none')
  await expect(video.locator('source')).toHaveAttribute('src', /\/videos\/bootui-showcase\.mp4$/)
  await expect(video.locator('track')).toHaveAttribute('src', /\/videos\/bootui-showcase\.en\.vtt$/)
  expect(
    await page.evaluate(() => {
      const videoSection = document.getElementById('showcase-video')
      const paths = document.getElementById('bootui-home-paths-title')
      return Boolean(videoSection.compareDocumentPosition(paths) & Node.DOCUMENT_POSITION_FOLLOWING)
    })
  ).toBe(true)
  await page.getByRole('link', {name: 'Watch the video'}).click()
  await expect(showcase.getByRole('status')).toHaveText(
    'The video could not start. Use the player controls to try again.'
  )
  expect((await page.request.get('/videos/bootui-showcase.en.vtt')).status()).toBe(200)
})

test('documentation navigation and skip link work from the keyboard', async ({page}, testInfo) => {
  if (testInfo.project.name === 'desktop') await page.setViewportSize({width: 1600, height: 900})
  await page.goto('/setup')
  await page.bringToFront()
  await page.keyboard.press('Tab')
  const skip = page.getByRole('link', {name: 'Skip to main content'})
  await expect(skip).toBeFocused()
  await skip.press('Enter')
  await expect(page.locator('#main-content')).toBeFocused()
  await expect(page.getByRole('heading', {name: 'Setup', exact: true})).toBeVisible()

  if (testInfo.project.name === 'mobile') {
    const toggle = page.getByRole('button', {name: 'toggle sidebar', exact: true})
    const sidebar = page.locator('.vp-sidebar')
    await expect(toggle).toHaveAttribute('aria-expanded', 'false')
    await expect(sidebar).toBeHidden()
    await toggle.focus()
    await toggle.press('Enter')
    await expect(toggle).toHaveAttribute('aria-expanded', 'true')
    await expect(sidebar).toBeVisible()
    await toggle.press('Space')
    await expect(toggle).toHaveAttribute('aria-expanded', 'false')
    await expect(sidebar).toBeHidden()
  } else {
    const contents = page.getByRole('navigation', {name: 'On this page'})
    await expect(contents).toBeVisible()
    await contents.getByRole('link', {name: 'Open the console', exact: true}).click()
    await expect(page).toHaveURL(/#open-the-console$/)
    await expect(page.getByRole('heading', {name: 'Open the console', exact: true})).toBeInViewport()
    await expect(contents.getByRole('link', {name: 'Open the console', exact: true})).toHaveAttribute(
      'aria-current',
      'location'
    )
  }
})

test('overflowing code blocks can be scrolled with the keyboard', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await page.goto('/setup')
  const code = page.locator('[data-ext="xml"] > pre').first()
  await expect.poll(() => code.evaluate((block) => block.scrollWidth > block.clientWidth)).toBe(true)
  await expect(code).toHaveAttribute('tabindex', '0')
  await code.focus()
  await code.press('ArrowRight')
  await expect.poll(() => code.evaluate((block) => block.scrollLeft)).toBeGreaterThan(0)

  await page.setViewportSize({width: 1600, height: 900})
  await expect.poll(() => code.evaluate((block) => block.scrollWidth <= block.clientWidth)).toBe(true)
  await expect(code).not.toHaveAttribute('tabindex', '0')
})

test('code comments and the reading-progress control remain accessible', async ({page}) => {
  await page.goto('/setup')
  await page.getByRole('tab', {name: 'Gradle', exact: true}).first().click()
  await checkContrast(page, ['.language-groovy .token.comment', '.language-kotlin .token.comment'])
  await page.evaluate(() => window.scrollTo({top: 600, behavior: 'instant'}))
  await expect(page.getByRole('progressbar', {name: 'Reading progress'})).toBeAttached()
})

for (const colorScheme of ['light', 'dark']) {
  test(`text and controls have sufficient contrast in ${colorScheme} mode`, async ({page}, testInfo) => {
    await page.emulateMedia({colorScheme, reducedMotion: 'reduce'})
    await page.goto('/')
    await checkContrast(page, [
      '.vp-site-name',
      '#main-title',
      '.bootui-verb',
      '.vp-hero-description',
      '.vp-hero-action-button.primary',
      '.vp-hero-action-button.secondary',
      '.bootui-slideshow-label span',
      '.bootui-slideshow-actions button'
    ])
    await page.goto('/setup')
    const selectors = [
      '.vp-page [vp-content] h1',
      '.vp-page [vp-content] p',
      '.vp-page [vp-content] p a',
      '.run-start .vp-tab-nav.active',
      '.run-start .vp-tab-nav:not(.active)',
      '.run-prompt',
      '.run-actions button',
      '.run-actions [role="status"]',
      '.run-start summary'
    ]
    if (testInfo.project.name === 'desktop') selectors.push('.vp-sidebar .vp-sidebar-heading')
    await checkContrast(page, selectors)
  })
}
