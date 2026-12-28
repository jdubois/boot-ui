import {flushPromises, mount} from '@vue/test-utils'
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest'

import HeapDump from './HeapDump.vue'
import MemoryOffloadButton from './components/MemoryOffloadButton.vue'
import PanelHeader from './components/PanelHeader.vue'

const {confirm} = vi.hoisted(() => ({confirm: vi.fn()}))
vi.mock('../utils/useConfirm.js', () => ({useConfirm: () => ({confirm})}))

function heapReport(overrides = {}) {
  return {
    hotspotAvailable: true,
    captureEnabled: true,
    rawDownloadEnabled: false,
    outputDirectory: '/tmp/bootui',
    maxDumps: 5,
    dumpCount: 0,
    liveHeapUsedBytes: 1024,
    freeDiskBytes: 1024 * 1024,
    capture: {
      status: 'ANALYZED',
      message: 'Live heap analyzed without writing a dump',
      capturedAtEpochMs: 1780200000000
    },
    dumps: [],
    histogramTotalInstances: 10,
    histogramTotalBytes: 100,
    topClasses: [
      {
        rank: 1,
        className: 'java.lang.String',
        instances: 10,
        bytes: 100
      }
    ],
    ...overrides
  }
}

function jsonResponse(body, ok = true, status = 200) {
  return {ok, status, json: () => Promise.resolve(body)}
}

describe('HeapDump', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    confirm.mockReset()
  })

  it('sends explicit JSON confirmation only after the user accepts heap capture', async () => {
    document.cookie = 'XSRF-TOKEN=test; path=/'
    const name = 'new.hprof'
    const captured = heapReport({
      capture: {status: 'CAPTURED', message: name},
      dumpCount: 1,
      dumps: [{name, sizeBytes: 100, live: false}]
    })
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(heapReport()))
      .mockResolvedValue(jsonResponse(captured))
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(HeapDump, {attachTo: document.body})
    await flushPromises()
    expect(wrapper.get('#heap-tab-live').attributes('aria-selected')).toBe('true')
    expect(wrapper.get('#heap-tab-files').text()).toContain('0')
    await wrapper.get('[aria-label="Capture settings"]').trigger('click')
    await wrapper.get('#heapDumpLive').setValue(false)
    const capture = wrapper.findAll('button').find((button) => button.text().includes('Capture heap dump'))
    confirm.mockResolvedValueOnce(false)
    await capture.trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    confirm.mockResolvedValueOnce(true)
    await capture.trigger('click')
    await flushPromises()
    const request = fetchMock.mock.calls.find(([url]) => url.includes('/capture'))
    expect(request[1].method).toBe('POST')
    expect(request[0]).toBe('api/heap-dump/capture?live=false')
    expect(new Headers(request[1].headers).get('Content-Type')).toBe('application/json')
    expect(JSON.parse(request[1].body)).toEqual({confirm: true})
    expect(wrapper.get('#heap-tab-files').attributes('aria-selected')).toBe('true')
    expect(wrapper.get('#heap-tab-files').text()).toContain('1')
    expect(wrapper.get('#heap-capture-settings').isVisible()).toBe(false)
    expect(wrapper.get('[aria-current="true"]').text()).toContain(name)
    expect(document.activeElement).toBe(wrapper.get('[aria-current="true"]').element)
    expect(fetchMock.mock.calls.filter(([, init]) => init.method === 'POST')).toHaveLength(1)
    wrapper.unmount()
  })

  it('stays on the live view when the capture returns an error report', async () => {
    document.cookie = 'XSRF-TOKEN=test; path=/'
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce(jsonResponse(heapReport()))
        .mockResolvedValue(
          jsonResponse(heapReport({capture: {status: 'ERROR', message: 'Not enough free disk space'}}))
        )
    )
    const wrapper = mount(HeapDump)
    await flushPromises()
    confirm.mockResolvedValueOnce(true)
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('Capture heap dump'))
      .trigger('click')
    await flushPromises()
    expect(wrapper.get('#heap-panel-live').isVisible()).toBe(true)
    expect(wrapper.get('.alert-danger').text()).toContain('Not enough free disk space')
  })

  it('shows where to open the latest dump locally without a request or losing the live filter', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      jsonResponse(
        heapReport({
          dumpCount: 2,
          dumps: [{name: 'recent.hprof'}, {name: 'older.hprof'}]
        })
      )
    )
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(HeapDump)
    await flushPromises()
    const filter = wrapper.get('[aria-label="Filter heap histogram classes"]')
    await filter.setValue('java.lang')
    await vi.advanceTimersByTimeAsync(250)
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('Latest dump'))
      .trigger('click')
    expect(wrapper.get('[aria-current="true"]').text()).toContain('recent.hprof')
    const files = wrapper.get('#heap-panel-files')
    expect(files.text()).toContain('/tmp/bootui')
    expect(files.text()).toContain('Eclipse Memory Analyzer')
    expect(files.find('a[download]').exists()).toBe(false)
    await wrapper.get('#heap-tab-live').trigger('click')
    expect(filter.element.value).toBe('java.lang')
    await wrapper.get('#heap-tab-files').trigger('click')
    expect(wrapper.get('[aria-current="true"]').text()).toContain('recent.hprof')
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(confirm).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  afterEach(() => {
    document.cookie = 'XSRF-TOKEN=; Max-Age=0; path=/'
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('keeps the class prefix filter editable when it matches no histogram rows', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce(jsonResponse(heapReport()))
    vi.stubGlobal('fetch', fetchMock)

    const wrapper = mount(HeapDump)
    await flushPromises()

    fetchMock.mockResolvedValueOnce(jsonResponse(heapReport({topClasses: []})))
    await wrapper.get('input[type="text"]').setValue('com.missing')
    await vi.advanceTimersByTimeAsync(250)
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith('api/heap-dump?filter=com.missing', expect.anything())
    expect(wrapper.text()).toContain('No classes match the current filter')
    expect(wrapper.get('input[type="text"]').attributes('disabled')).toBeUndefined()

    fetchMock.mockResolvedValueOnce(jsonResponse(heapReport()))
    await wrapper.get('input[type="text"]').setValue('')
    await vi.advanceTimersByTimeAsync(250)
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith('api/heap-dump', expect.anything())
    expect(wrapper.text()).toContain('java.lang.String')
  })

  it('ignores stale filtered responses after the filter changes', async () => {
    let resolveFiltered
    const fetchMock = vi.fn().mockResolvedValueOnce(jsonResponse(heapReport()))
    vi.stubGlobal('fetch', fetchMock)

    const wrapper = mount(HeapDump)
    await flushPromises()

    fetchMock.mockImplementationOnce(() => new Promise((resolve) => (resolveFiltered = resolve)))
    await wrapper.get('input[type="text"]').setValue('com.missing')
    await vi.advanceTimersByTimeAsync(250)

    fetchMock.mockResolvedValueOnce(jsonResponse(heapReport()))
    await wrapper.get('input[type="text"]').setValue('')
    await vi.advanceTimersByTimeAsync(250)
    await flushPromises()

    expect(wrapper.text()).toContain('java.lang.String')

    resolveFiltered(jsonResponse(heapReport({topClasses: []})))
    await flushPromises()

    expect(wrapper.text()).toContain('java.lang.String')
    expect(wrapper.text()).not.toContain('No classes match the current filter')
  })

  it('retains the histogram and shows a warning when another heap action is active', async () => {
    const busy = {
      error: 'BootUI action already in progress',
      operation: 'heap-dump.analyze',
      activeOperation: 'heap-dump.capture',
      message: "Operation 'heap-dump.analyze' cannot start while 'heap-dump.capture' is in progress."
    }
    document.cookie = 'XSRF-TOKEN=test-token; path=/'
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(jsonResponse(heapReport()))
      .mockResolvedValueOnce(
        new Response(JSON.stringify(busy), {status: 409, headers: {'Content-Type': 'application/json'}})
      )
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(HeapDump)
    await flushPromises()

    await wrapper
      .findAll('button')
      .find((button) => button.text().includes('Analyze live heap'))
      .trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('java.lang.String')
    expect(wrapper.text()).toContain(busy.message)
    expect(wrapper.find('[role="status"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('Unable to run heap dump action')
  })

  it('offers the shared BootUI memory offload in the header and reloads the report after it ran', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse(heapReport()))
    vi.stubGlobal('fetch', fetchMock)

    const wrapper = mount(HeapDump)
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledTimes(1)

    const offload = wrapper.getComponent(PanelHeader).getComponent(MemoryOffloadButton)
    expect(offload.props('followUp')).toContain('Analyze the live heap')
    offload.vm.$emit('offloaded', {reclaimedBytes: 0})
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(String(fetchMock.mock.calls[1][0])).toContain('api/heap-dump')
  })
})
