// @ts-check

/**
 * @param {typeof import('@playwright/test').test} test
 * @param {typeof import('@playwright/test').expect} expect
 * @param {{uiPath?: string, apiPath?: string}} [options]
 */
export function registerJvmSizingInputTests(test, expect, {uiPath = '/bootui', apiPath = '/bootui/api'} = {}) {
  test.describe('JVM sizing input provenance', () => {
    test('switches tabs cleanly with semantic uniqueness and keyboard navigation', async ({page}) => {
      await page.goto(`${uiPath}/#/jvm-tuning`)
      await expect(page.getByRole('heading', {name: 'JVM Tuning', exact: true})).toBeVisible()

      const tablist = page.getByRole('tablist', {name: 'JVM tuning sections'})
      await expect(tablist).toHaveCount(1)
      await expect(page.getByRole('tabpanel')).toHaveCount(1)

      const memoryBudgetTab = tablist.getByRole('tab', {name: /^Memory budget$/})
      const bareMetalTab = tablist.getByRole('tab', {name: /^Bare metal$/})
      const kubernetesTab = tablist.getByRole('tab', {name: /^Kubernetes$/})
      const argumentsTab = tablist.getByRole('tab', {name: /^JVM arguments/})
      await expect(memoryBudgetTab).toHaveAttribute('aria-selected', 'true')
      await expect(bareMetalTab).toHaveAttribute('aria-selected', 'false')
      await expect(kubernetesTab).toHaveAttribute('aria-selected', 'false')
      await expect(page.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', 'jvm-tuning-tab-memory-budget')
      await expect(page.locator('#jvm-target-memory')).toBeVisible()
      await expect(page.locator('.card', {hasText: 'Bare metal JVM options'})).toHaveCount(0)
      await expect(page.locator('#kubernetesBurstableEnabled')).toHaveCount(0)

      await memoryBudgetTab.focus()
      await page.keyboard.press('ArrowRight')
      await expect(bareMetalTab).toBeFocused()
      await expect(bareMetalTab).toHaveAttribute('aria-selected', 'true')
      await expect(page.getByRole('tabpanel')).toHaveCount(1)
      await expect(page.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', 'jvm-tuning-tab-bare-metal')
      await expect(page.locator('#jvm-target-memory')).toHaveCount(0)
      await expect(page.locator('.card', {hasText: 'Bare metal JVM options'})).toBeVisible()

      await page.keyboard.press('ArrowRight')
      await expect(kubernetesTab).toBeFocused()
      await expect(kubernetesTab).toHaveAttribute('aria-selected', 'true')
      await expect(page.getByRole('tabpanel')).toHaveCount(1)
      await expect(page.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', 'jvm-tuning-tab-kubernetes')
      await expect(page.locator('#jvm-target-memory')).toHaveCount(0)
      await expect(page.locator('.card', {hasText: 'Bare metal JVM options'})).toHaveCount(0)
      await expect(page.locator('#kubernetesBurstableEnabled')).toBeVisible()

      await page.keyboard.press('End')
      await expect(argumentsTab).toBeFocused()
      await expect(argumentsTab).toHaveAttribute('aria-selected', 'true')
      await expect(page.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', 'jvm-tuning-tab-arguments')
      await expect(page.locator('#jvm-target-memory')).toHaveCount(0)

      await page.keyboard.press('Home')
      await expect(memoryBudgetTab).toBeFocused()
      await expect(memoryBudgetTab).toHaveAttribute('aria-selected', 'true')
    })

    test('keeps the Metaspace cap coherent and explains its snapshot limits', async ({page}) => {
      await page.goto(`${uiPath}/#/jvm-tuning`)
      await expect(page.getByRole('heading', {name: 'JVM Tuning', exact: true})).toBeVisible()
      const total = page.locator('#jvm-target-memory')
      await expect(total).not.toHaveValue('')
      await page.getByLabel('Toggle auto-refresh', {exact: true}).uncheck()
      const totalMiB = Number(await total.inputValue()) === 65536 ? 32768 : 65536
      const [response] = await Promise.all([
        page.waitForResponse((response) => {
          const url = new URL(response.url())
          return (
            response.request().method() === 'GET' &&
            url.pathname === `${apiPath}/jvm-tuning` &&
            url.searchParams.get('totalMemoryMb') === String(totalMiB)
          )
        }),
        total.fill(String(totalMiB)).then(() => total.blur())
      ])
      expect(response.status()).toBe(200)
      const report = await response.json()
      expect(report.calculation.valid).toBe(true)
      expect(report.calculation.totalMemoryBytes).toBe(totalMiB * 1024 * 1024)
      const metaspaceMiB = report.calculation.metaspaceBytes / (1024 * 1024)
      expect(Number.isInteger(metaspaceMiB)).toBe(true)
      expect(metaspaceMiB).toBeGreaterThan(0)
      const observedMetaspace = report.pools.find((pool) => pool.name === 'Metaspace')
      if (observedMetaspace) {
        expect(Number.isInteger(observedMetaspace.committedBytes)).toBe(true)
        expect(observedMetaspace.committedBytes).toBeGreaterThanOrEqual(0)
        expect(report.calculation.metaspaceBytes).toBeGreaterThanOrEqual(
          Math.ceil(observedMetaspace.committedBytes * 1.25)
        )
      } else {
        expect(report.kubernetes.warnings.join(' ')).toContain('Metaspace committed is unavailable')
      }
      const option = `-XX:MaxMetaspaceSize=${metaspaceMiB}m`
      expect(report.suggestedJvmOptions.split(' ')).toContain(option)
      expect(report.kubernetes.javaToolOptions.split(' ')).toContain(option)
      const calculator = page.locator('.jvm-budget-card')
      await expect(calculator).toContainText('observed committed metadata plus 25%, when available')
      await expect(calculator).not.toContainText('metaspace sized for')

      await page.getByRole('tab', {name: /^Bare metal$/}).click()
      await expect(
        page.locator('.card', {hasText: 'Bare metal JVM options'}).locator('.options-box code')
      ).toContainText(option)

      await page.getByRole('tab', {name: /^Kubernetes$/}).click()
      const kubernetes = page.locator('.card', {hasText: 'Kubernetes calculator'})
      await expect(kubernetes.locator('.options-box code')).toContainText(option)
      await expect(kubernetes).toContainText('OutOfMemoryError: Metaspace')
      const heapMiB = (report.calculation.heapBytes / (1024 * 1024)).toFixed(3).replace(/\.?0+$/, '')
      await expect(kubernetes.locator('.kubernetes-heap-model')).toContainText(`MODEL: ${heapMiB} MiB heap`)
      await expect(kubernetes.locator('.kubernetes-heap-model')).toContainText(`Assumes ${totalMiB} MiB memory limit`)
      await expect(kubernetes).toContainText(`Initial RAM percentage: ${report.kubernetes.initialRamPercentage}%`)
      await expect(kubernetes.locator('.kubernetes-heap-guidance')).toContainText(
        'Recalculate and replace the snippet whenever the memory limit changes'
      )
      await expect(kubernetes).toContainText("Paketo Java buildpacks' memory calculator")
      await expect(kubernetes).toContainText('Red Hat UBI OpenJDK run-java.sh')
      await test.info().attach('heap-percentage-model', {
        body: await kubernetes.locator('.kubernetes-heap-model').locator('..').screenshot(),
        contentType: 'image/png'
      })
    })

    test('keeps MODEL heap context tied to the returned limit and hides it for an infeasible fixture', async ({
      page
    }) => {
      const MB = 1024 * 1024
      await page.route(`**${apiPath}/jvm-tuning*`, async (route) => {
        const pathname = new URL(route.request().url()).pathname
        if (pathname.endsWith('/startup-check') || pathname.endsWith('/advisor')) {
          await route.continue()
          return
        }
        const response = await route.fetch()
        const report = await response.json()
        const limitMiB = Number(new URL(route.request().url()).searchParams.get('totalMemoryMb') ?? 1024)
        const valid = limitMiB !== 128
        const heapMiB = limitMiB === 400 ? 2 : limitMiB === 2048 ? 1536.5 : 512
        const percentage = limitMiB === 400 ? 0.5 : limitMiB === 2048 ? 75.024 : 50
        const javaToolOptions = valid
          ? `-XX:MaxRAMPercentage=${percentage} -XX:MinRAMPercentage=${percentage} -XX:InitialRAMPercentage=${percentage}`
          : ''
        report.jvmInputArguments = ['-Xms256m', '-Xmx256m']
        report.suggestedJvmOptions = valid ? `-Xms${Math.floor(heapMiB)}m -Xmx${Math.floor(heapMiB)}m` : ''
        report.calculation = {
          ...report.calculation,
          totalMemoryBytes: limitMiB * MB,
          heapBytes: valid ? heapMiB * MB : 0,
          jvmOptions: report.suggestedJvmOptions,
          valid,
          error: valid ? null : 'Insufficient heap budget (fixture).'
        }
        report.kubernetes = {
          ...report.kubernetes,
          requestMemoryBytes: valid ? limitMiB * MB : 0,
          requestMemory: valid ? `${limitMiB}Mi` : '',
          limitMemoryBytes: limitMiB * MB,
          limitMemory: `${limitMiB}Mi`,
          detectedContainerLimitBytes: 4096 * MB,
          detectedContainerLimitMemory: '4096Mi',
          maxRamPercentage: valid ? percentage : 0,
          initialRamPercentage: valid ? percentage : 0,
          javaToolOptions,
          qosClass: valid ? 'Depends on CPU' : 'Unavailable',
          warnings: valid ? [] : [report.calculation.error],
          yaml: valid ? `limits:\n  memory: "${limitMiB}Mi"\nJAVA_TOOL_OPTIONS: "${javaToolOptions}"` : ''
        }
        await route.fulfill({response, json: report})
      })
      await page.goto(`${uiPath}/#/jvm-tuning`)
      await expect(page.getByRole('heading', {name: 'JVM Tuning', exact: true})).toBeVisible()
      await expect(page.locator('#jvm-target-memory')).toHaveValue('1024')
      await page.getByLabel('Toggle auto-refresh', {exact: true}).uncheck()

      await page.getByRole('tab', {name: /^JVM arguments/}).click()
      await expect(page.locator('.card', {hasText: 'Current JVM Arguments'})).toContainText('-Xmx256m')

      await page.getByRole('tab', {name: /^Kubernetes$/}).click()
      const kubernetes = page.locator('.card', {hasText: 'Kubernetes calculator'})
      await expect(kubernetes.locator('.kubernetes-heap-model')).toContainText('MODEL: 512 MiB heap')
      for (const [limitMiB, heapMiB, percentage] of [
        [2048, 1536.5, 75.024],
        [400, 2, 0.5]
      ]) {
        await page.getByRole('tab', {name: /^Memory budget$/}).click()
        await page.locator('#jvm-target-memory').fill(String(limitMiB))
        await page.locator('#jvm-target-memory').blur()
        await page.getByRole('tab', {name: /^Kubernetes$/}).click()
        await expect(kubernetes.locator('.kubernetes-heap-model')).toContainText(`Assumes ${limitMiB} MiB memory limit`)
        await expect(kubernetes.locator('.kubernetes-heap-model')).toContainText(`MODEL: ${heapMiB} MiB heap`)
        await expect(kubernetes).toContainText(`Initial RAM percentage: ${percentage}%`)
        await expect(kubernetes).toContainText('Detected cgroup memory limit: 4096Mi')
        await expect(kubernetes.locator('.kubernetes-heap-guidance')).toContainText(
          'not actual JVM -Xmx or a peak-workload guarantee'
        )
        await expect(kubernetes.locator('.options-box code')).toContainText(`MaxRAMPercentage=${percentage}`)
      }
      await page.getByRole('tab', {name: /^Memory budget$/}).click()
      await page.locator('#jvm-target-memory').fill('128')
      await page.locator('#jvm-target-memory').blur()
      await page.getByRole('tab', {name: /^Kubernetes$/}).click()
      await expect(kubernetes.locator('.options-box code')).toHaveText(
        'Adjust calculator inputs until a valid heap is available.'
      )
      await expect(kubernetes.locator('.kubernetes-heap-model')).toHaveCount(0)
      await expect(kubernetes.locator('.kubernetes-heap-guidance')).toHaveCount(0)
      await expect(kubernetes.getByRole('button', {name: /Copy YAML$/})).toBeDisabled()
    })

    test('keeps defaults automatic until a sizing input is edited', async ({page}) => {
      await page.goto(`${uiPath}/#/jvm-tuning`)
      await expect(page.getByRole('heading', {name: 'JVM Tuning', exact: true})).toBeVisible()

      const total = page.locator('#jvm-target-memory')
      const refresh = page.getByRole('button', {name: 'Refresh panel', exact: true})
      await expect(total).not.toHaveValue('')
      await expect(refresh).toBeEnabled()
      await page.getByLabel('Toggle auto-refresh', {exact: true}).uncheck()

      /**
       * @param {() => Promise<unknown>} action
       * @param {(url: URL) => boolean} [matches]
       */
      async function responseFor(action, matches = () => true) {
        const [response] = await Promise.all([
          page.waitForResponse((response) => {
            const url = new URL(response.url())
            return response.request().method() === 'GET' && url.pathname === `${apiPath}/jvm-tuning` && matches(url)
          }),
          action()
        ])
        expect(response.status()).toBe(200)
        await expect(refresh).toBeEnabled()
        return new URL(response.url())
      }

      /** @param {URL} url */
      function expectAutomaticSizing(url) {
        for (const name of ['totalMemoryMb', 'threadCount', 'headRoomPercent']) {
          expect(url.searchParams.has(name), `${name} remains a server default`).toBe(false)
        }
      }

      expectAutomaticSizing(await responseFor(() => refresh.click()))

      await page.getByRole('tab', {name: /^Kubernetes$/}).click()
      const burstable = page.locator('#kubernetesBurstableEnabled')
      const nextBurstable = !(await burstable.isChecked())
      expectAutomaticSizing(
        await responseFor(
          () => burstable.setChecked(nextBurstable),
          (url) => url.searchParams.get('kubernetesBurstableEnabled') === String(nextBurstable)
        )
      )

      await page.getByRole('button', {name: 'Edit memory budget', exact: true}).click()
      await expect(total).toBeFocused()
      const currentTotal = Number(await total.inputValue())
      expect(Number.isFinite(currentTotal)).toBe(true)
      const editedTotal = currentTotal < 65536 ? Math.min(65536, currentTotal + 64) : currentTotal - 64
      const edited = await responseFor(
        async () => {
          await total.fill(String(editedTotal))
          await total.blur()
        },
        (url) => url.searchParams.get('totalMemoryMb') === String(editedTotal)
      )
      expect(edited.searchParams.get('totalMemoryMb')).toBe(String(editedTotal))
      expect(edited.searchParams.has('threadCount')).toBe(false)
      expect(edited.searchParams.has('headRoomPercent')).toBe(false)
    })

    test('evaluates GC & workload candidates, applies a GC to Bare metal and Kubernetes, and renders Run comparison', async ({
      page
    }) => {
      await page.goto(`${uiPath}/#/jvm-tuning`)
      await expect(page.getByRole('heading', {name: 'JVM Tuning', exact: true})).toBeVisible()
      await page.getByLabel('Toggle auto-refresh', {exact: true}).uncheck()
      await page.locator('#jvm-target-memory').fill('32768')
      await page.locator('#jvm-target-memory').blur()

      const advisorTab = page.getByRole('tab', {name: /^GC & workload/})
      const comparisonTab = page.getByRole('tab', {name: /^Run comparison$/})
      await expect(advisorTab).toBeVisible()
      await expect(comparisonTab).toBeVisible()

      const [initialRes] = await Promise.all([
        page.waitForResponse((response) => {
          const url = new URL(response.url())
          return response.request().method() === 'GET' && url.pathname === `${apiPath}/jvm-tuning/advisor`
        }),
        advisorTab.click()
      ])
      expect(initialRes.status()).toBe(200)
      const initialBody = await initialRes.json()
      expect(initialBody.status).toBe('AVAILABLE')
      expect(initialBody.targetJavaVersion).toBeNull()
      expect(initialBody.objective).toBeNull()

      await expect(page.getByRole('tabpanel')).toHaveCount(1)
      await expect(page.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', 'jvm-tuning-tab-advisor')
      await expect(page.locator('.jvm-candidates-card')).toContainText('Garbage collector candidates')
      await expect(page.locator('.jvm-evidence-card')).toContainText('Passive workload & GC observations')
      await expect(page.locator('.jvm-planning-card')).toContainText('Memory accounting & heap bounds')

      // Verify Garbage collector candidates sits directly beneath the target form, above the two observation cards.
      const cardOrder = await page
        .locator('.jvm-advisor-stack > .card h3')
        .evaluateAll((headings) => headings.map((h) => h.textContent.trim()))
      expect(cardOrder).toEqual([
        'Target deployment & tuning objective',
        'Garbage collector candidates',
        'Passive workload & GC observations',
        'Memory accounting & heap bounds'
      ])

      await expect(page.locator('#advisor-evaluate-btn')).toBeDisabled()
      await page.locator('#advisor-target-jdk').fill('25')
      await page.locator('#advisor-target-vendor').selectOption('oracle')
      await page.locator('#advisor-cpu-cores').fill('4')
      await page.locator('#advisor-memory-budget').fill('4096')
      await expect(page.getByTestId('unapplied-edits-badge')).toHaveText('Unapplied edits')
      await expect(page.locator('#advisor-evaluate-btn')).toBeEnabled()

      // Pressing Enter inside an input submits the form and preserves focus on that input.
      const [enterRes] = await Promise.all([
        page.waitForResponse((response) => {
          const url = new URL(response.url())
          return (
            response.request().method() === 'GET' &&
            url.pathname === `${apiPath}/jvm-tuning/advisor` &&
            url.searchParams.get('targetJavaVersion') === '25' &&
            url.searchParams.get('targetJvmVendor') === 'oracle' &&
            url.searchParams.get('cpuCores') === '4' &&
            url.searchParams.get('memoryBudgetMb') === '4096'
          )
        }),
        page.locator('#advisor-memory-budget').press('Enter')
      ])
      expect(enterRes.status()).toBe(200)
      await expect(page.locator('#advisor-memory-budget')).toBeFocused()
      await expect(page.getByTestId('unapplied-edits-badge')).toHaveCount(0)
      await expect(page.getByTestId('active-target-badge')).toHaveText('Custom target active')

      // Reset target inputs restores observed defaults and focuses #advisor-target-jdk, then clicking Evaluate target
      // with keyboard/button focus also restores focus cleanly.
      const [resetRes] = await Promise.all([
        page.waitForResponse((response) => {
          const url = new URL(response.url())
          return (
            response.request().method() === 'GET' &&
            url.pathname === `${apiPath}/jvm-tuning/advisor` &&
            url.searchParams.toString() === ''
          )
        }),
        page.locator('#advisor-reset-btn').click()
      ])
      expect(resetRes.status()).toBe(200)
      await expect(page.locator('#advisor-target-jdk')).toBeFocused()

      await page.locator('#advisor-target-jdk').fill('25')
      await page.locator('#advisor-target-vendor').selectOption('oracle')
      await page.locator('#advisor-cpu-cores').fill('4')
      await page.locator('#advisor-memory-budget').fill('4096')

      const [oracleRes] = await Promise.all([
        page.waitForResponse((response) => {
          const url = new URL(response.url())
          return (
            response.request().method() === 'GET' &&
            url.pathname === `${apiPath}/jvm-tuning/advisor` &&
            url.searchParams.get('targetJavaVersion') === '25' &&
            url.searchParams.get('targetJvmVendor') === 'oracle' &&
            url.searchParams.get('cpuCores') === '4' &&
            url.searchParams.get('memoryBudgetMb') === '4096'
          )
        }),
        (async () => {
          await page.locator('#advisor-evaluate-btn').focus()
          await page.locator('#advisor-evaluate-btn').click()
        })()
      ])
      expect(oracleRes.status()).toBe(200)
      await expect(page.locator('#advisor-target-jdk')).toBeFocused()
      await expect(page.getByTestId('unapplied-edits-badge')).toHaveCount(0)
      await expect(page.getByTestId('active-target-badge')).toHaveText('Custom target active')
      const oracleBody = await oracleRes.json()
      const oracleShenandoah = oracleBody.candidates.find((c) => c.id === 'shenandoah')
      expect(oracleShenandoah.status).toBe('UNSUPPORTED')
      expect(oracleShenandoah.jvmFlags).toEqual([])
      await expect(page.locator('.jvm-candidates-card')).toContainText('Generational ZGC')

      // Apply Generational ZGC from GC & workload and verify it propagates to Bare metal and Kubernetes.
      const zgcItem = page.locator('.candidate-item', {hasText: 'Generational ZGC'})
      const applyZgcBtn = zgcItem.getByRole('button', {name: /Apply to Bare metal & Kubernetes/})
      await applyZgcBtn.click()
      await expect(zgcItem.getByRole('button', {name: /Applied to Bare metal & Kubernetes/})).toHaveAttribute(
        'aria-pressed',
        'true'
      )

      await page.getByTestId('applied-gc-banner').getByRole('button', {name: 'View Bare metal'}).click()
      await expect(page.locator('#jvm-tuning-tab-bare-metal')).toBeFocused()
      await expect(page.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', 'jvm-tuning-tab-bare-metal')
      const bareMetalCode = page.locator('.card', {hasText: 'Bare metal JVM options'}).locator('.options-box code')
      await expect(bareMetalCode).toContainText('-XX:+UseZGC')
      await expect(page.getByTestId('bare-metal-shared-context')).toContainText('Applied GC: Generational ZGC')

      await page.getByRole('tab', {name: /^Kubernetes$/}).click()
      const kubernetesCode = page.locator('.card', {hasText: 'Kubernetes calculator'}).locator('.options-box code')
      await expect(kubernetesCode).toContainText('-XX:+UseZGC')
      await expect(page.getByTestId('kubernetes-shared-context')).toContainText('Applied GC: Generational ZGC')

      // Reset collector from Kubernetes and verify collector reverts cleanly.
      await page.getByTestId('kubernetes-shared-context').getByRole('button', {name: 'Reset collector'}).click()
      await expect(kubernetesCode).not.toContainText('-XX:+UseZGC')
      await expect(page.getByTestId('kubernetes-shared-context')).toContainText('Collector unchanged')

      await comparisonTab.click()
      await expect(page.getByRole('tabpanel')).toHaveCount(1)
      await expect(page.getByRole('tabpanel')).toHaveAttribute('aria-labelledby', 'jvm-tuning-tab-comparison')
      await expect(page.locator('.jvm-comparison-verdict-card')).toContainText('Controlled before/after run comparison')
    })
  })
}
