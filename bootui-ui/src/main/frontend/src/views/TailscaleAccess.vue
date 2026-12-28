<script setup>
import {computed, inject, ref} from 'vue'
import {getJson} from '../api.js'
import {getBootUiBasePath} from '../utils/bootUiPath.js'
import {
  diagnosticActionError,
  getDiagnosticAcknowledgement,
  isTailscaleAccessStatus
} from '../utils/diagnosticAcknowledgement.js'
import {formatClockTime} from '../utils/format.js'
import {describeLoadError} from '../utils/loadError.js'
import {panelActionReason, panelProps, usePanelState} from '../utils/panelState.js'
import {useAutoRefresh} from '../utils/useAutoRefresh.js'
import {useCopyToClipboard} from '../utils/useCopyToClipboard.js'
import PanelHeader from './components/PanelHeader.vue'
import PanelSkeleton from './components/PanelSkeleton.vue'
import PanelTabs from './components/PanelTabs.vue'
import UnavailableState from './components/UnavailableState.vue'

const props = defineProps(panelProps)
const {manifestAvailable, manifestUnavailableReason} = usePanelState(props)
const panels = inject('panels', null)
const status = ref(null)
const error = ref(null)
const actionError = ref('')
const toggling = ref(false)
const lastFetched = ref(null)
const origins = {
  DIRECT: 'Direct (loopback)',
  REMOTE: 'Remote (non-loopback)',
  PROXY: 'Through a proxy',
  TAILSCALE_SERVE: 'Tailscale Serve headers',
  TAILSCALE_FUNNEL: 'Tailscale Funnel headers',
  TAILSCALE_NO_IDENTITY: 'Tailscale headers without a usable identity'
}
const reason = computed(() => {
  const policy = panelActionReason(props.panel)
  if (policy) return policy
  if (status.value.locked) return 'Managed Serve locks the guard ON until the launcher removes its route.'
  if (status.value.vetoed) return 'The application launcher disabled Tailscale access for this run.'
  if (!status.value.canToggle || status.value.request.origin !== 'DIRECT') {
    return 'Change this from the machine that runs the application. Connect over loopback without a proxy.'
  }
  return null
})

function accept(report) {
  status.value = report
  lastFetched.value = Date.now()
}

async function fetchStatus() {
  error.value = null
  if (!toggling.value) actionError.value = ''
  try {
    const report = await getJson('api/tailscale-access')
    if (!isTailscaleAccessStatus(report)) throw new Error('Invalid Tailscale access status response')
    accept(report)
  } catch (e) {
    status.value = null
    const failure = describeLoadError(e, 'Could not load Tailscale access')
    if (actionError.value) failure.message = `${actionError.value} ${failure.message}`
    error.value = failure
  }
}

const {loading, load} = useAutoRefresh(fetchStatus, {enabled: manifestAvailable, defaultEnabled: false})

async function toggle(event) {
  // Keep the switch on the last acknowledged state, including while a write is pending.
  event.target.checked = status.value.enabled
  if (reason.value || toggling.value || loading.value) return
  toggling.value = true
  actionError.value = ''
  const enabled = !status.value.enabled
  try {
    accept(
      await getDiagnosticAcknowledgement(
        'api/tailscale-access/toggle',
        {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({enabled})},
        (report) => isTailscaleAccessStatus(report) && report.enabled === enabled
      )
    )
  } catch (e) {
    actionError.value = diagnosticActionError(e, 'Could not change the Tailscale guard')
    await load()
  } finally {
    toggling.value = false
  }
}

const tabs = [
  {id: 'serve', label: 'Serve (recommended)'},
  {id: 'direct', label: 'Direct bind + token'},
  {id: 'avoid', label: 'Never do this'}
]
const selected = ref('serve')
const basePath = getBootUiBasePath()
const magicDns = '<node>.<tailnet>.ts.net'
const snippets = computed(() => {
  const {port, apiPath} = status.value
  const bind = panels?.value?.platform === 'quarkus' ? 'quarkus.http.host' : 'server.address'
  return {
    serve: [
      {
        label: 'Development properties',
        text: `bootui.tailscale.enabled=ON
bootui.tailscale.allowed-users=<tailnet-login>
bootui.allowed-hosts=${magicDns}`
      },
      {
        label: 'Start Serve after restarting with the guard ON',
        text: `tailscale serve --bg --https=8443 http://127.0.0.1:${port}`
      },
      {
        label: 'Check the console and API',
        text: `https://${magicDns}:8443${basePath}/\nhttps://${magicDns}:8443${apiPath}/panels`
      },
      {
        label: 'Remove this route before turning the guard OFF',
        text: `tailscale serve --https=8443 ${port} off\ntailscale serve status`
      }
    ],
    direct: [
      {
        label: 'Development properties',
        text: `${bind}=<tailnet-ip>
bootui.allow-non-localhost=true
bootui.allowed-hosts=${magicDns},<tailnet-ip>`
      },
      {
        label: 'Check for HTTP 401 before signing in from another device',
        text: `http://<tailnet-ip>:${port}${apiPath}/panels`
      }
    ],
    avoid: []
  }
})
const {copyToClipboard, copiedKey} = useCopyToClipboard()
const copyFailed = ref('')
async function copy(block) {
  copiedKey.value = null
  copyFailed.value = (await copyToClipboard(block.text)) ? '' : block.text
}
</script>

<template>
  <div>
    <PanelHeader
      title="Tailscale Access"
      icon="bi-router"
      subtitle="Control BootUI’s identity checks for proxied requests. This switch never starts or stops Tailscale."
      :loading="loading || toggling"
      :last-fetched="lastFetched"
      :error="error"
      :refreshable="manifestAvailable"
      @refresh="load"
    />
    <UnavailableState v-if="!manifestAvailable" icon="bi-router" :message="manifestUnavailableReason" />
    <PanelSkeleton v-else-if="loading && !status" />
    <template v-else-if="status">
      <section class="card mb-4" aria-labelledby="guard-state">
        <div class="card-body p-3 p-md-4">
          <div class="d-flex align-items-center gap-3">
            <div class="flex-grow-1" role="status" aria-live="polite" aria-atomic="true">
              <h3 id="guard-state" class="h5 fw-bold mb-1">Identity guard is {{ status.enabled ? 'ON' : 'OFF' }}</h3>
              <p class="small mb-0">
                <template v-if="status.overridden"
                  >Overrides configured <code>{{ status.configuredMode }}</code> until restart.</template
                >
                <template v-else
                  >Configured: <code>{{ status.configuredMode }}</code>. Changes apply until restart.</template
                >
              </p>
              <p v-if="actionError" class="alert alert-danger mt-2 mb-0">{{ actionError }}</p>
            </div>
            <div class="form-check form-switch m-0 fs-4">
              <input
                id="tailscale-guard"
                class="form-check-input bootui-keyboard-target"
                type="checkbox"
                role="switch"
                :checked="status.enabled"
                :disabled="!!reason"
                :aria-disabled="toggling || loading || !!reason"
                :aria-busy="toggling"
                :aria-describedby="reason ? 'guard-reason guard-policy' : 'guard-policy'"
                @change="toggle"
              />
              <label for="tailscale-guard" class="visually-hidden">Enable Tailscale identity guard</label>
            </div>
          </div>
          <p v-if="reason" id="guard-reason" class="small mt-2 mb-0">
            <i class="bi bi-lock me-1" aria-hidden="true"></i>{{ reason }}
          </p>
          <div id="guard-policy" class="small mt-3">
            <template v-if="status.enabled">
              BootUI refuses Funnel and requires an allowed login on requests with proxy headers.
              <strong v-if="!reason"
                >Stop Serve and verify removal before switching OFF. OFF removes these checks, not the route.</strong
              >
            </template>
            <div v-else class="alert alert-warning mb-0">
              <strong v-if="status.request.origin.startsWith('TAILSCALE_')"
                >This request has Tailscale headers, but the guard is OFF.</strong
              >
              BootUI does not check tailnet logins or block Funnel. Through Serve, every device your tailnet grants
              admit can get local access. Stop Serve or configure allowed users and turn the guard ON.
            </div>
          </div>
          <div class="row g-3 border-top mt-3 small">
            <div class="col-md-7">
              <h4 class="h6 fw-bold">How this request reached BootUI</h4>
              <span>{{ origins[status.request.origin] }}</span>
              <template v-if="status.request.login">
                · Reported login: <code class="text-break">{{ status.request.login }}</code></template
              >
              <p class="text-muted mb-0">Headers alone do not prove identity. Headerless forwarding can look direct.</p>
            </div>
            <div class="col-md-5">
              <h4 class="h6 fw-bold">Allowed users: {{ status.allowedUserCount }}</h4>
              <details v-if="status.request.origin === 'DIRECT' && status.allowedUsers.length">
                <summary class="bootui-keyboard-target">Configured logins</summary>
                <ul class="mb-0">
                  <li v-for="(user, index) in status.allowedUsers" :key="index">
                    <code class="text-break">{{ user }}</code>
                  </li>
                </ul>
              </details>
              <span v-else-if="status.allowedUserCount">Only a direct local request can list logins.</span>
              <span v-else>With the guard ON, BootUI refuses all requests with proxy headers.</span>
            </div>
          </div>
        </div>
      </section>

      <section class="card mb-4" aria-labelledby="tailscale-readiness">
        <div class="card-body p-3 p-md-4">
          <h3 id="tailscale-readiness" class="h5 fw-bold mb-1">Readiness checks</h3>
          <p class="small text-muted mb-2">
            Based on configuration only. BootUI cannot tell whether Serve or Funnel is running.
          </p>
          <ul v-if="status.readiness.length" class="list-unstyled small mb-0">
            <li v-for="check in status.readiness" :key="check.id" class="d-flex gap-3 border-top py-2">
              <strong class="check-severity">{{ check.severity }}</strong>
              <div class="text-break">
                {{ check.message }}
                <div v-if="check.fix" class="text-muted">{{ check.fix }}</div>
              </div>
            </li>
          </ul>
          <p v-else class="mb-0">No configuration checks reported.</p>
        </div>
      </section>

      <section class="card mb-4" aria-labelledby="tailscale-setup">
        <div class="card-body p-3 p-md-4">
          <h3 id="tailscale-setup" class="h5 fw-bold">Setup and cleanup</h3>
          <p class="small">
            Both options expose the entire application. Restrict access to your devices with tailnet grants. Replace the
            placeholders before use.
          </p>
          <PanelTabs
            :tabs="tabs"
            :selected="selected"
            label="Tailscale setup"
            id-prefix="tailscale"
            @select="selected = $event"
          />
          <div
            v-for="tab in tabs"
            :key="tab.id"
            v-show="selected === tab.id"
            role="tabpanel"
            :id="`tailscale-panel-${tab.id}`"
            :aria-labelledby="`tailscale-tab-${tab.id}`"
            class="bootui-keyboard-target mt-3 small"
            tabindex="0"
          >
            <p v-if="tab.id === 'serve'">
              Enable MagicDNS and HTTPS certificates. Use a trusted loopback backend and check that port 8443 is free.
              Serve terminates HTTPS and can keep forwarding after the app restarts.
            </p>
            <p v-else-if="tab.id === 'direct'">
              Set <code>bootui.authentication.token</code> through <code>BOOTUI_AUTHENTICATION_TOKEN</code> before
              binding. Keep remote devices outside trusted proxies. Token sign-in and MagicDNS access are not yet
              verified. Plain HTTP is not a secure browser context, even over WireGuard.
            </p>
            <ul v-else class="mb-0">
              <li>Never use Funnel. It can expose the console to the public internet.</li>
              <li>
                Avoid <code>--tcp</code> and <code>--tls-terminated-tcp</code>. The guard cannot detect headerless
                forwarding.
              </li>
              <li>Do not rely on the Host allow-list for authentication.</li>
            </ul>
            <div v-for="block in snippets[tab.id]" :key="block.label" class="mt-3">
              <div class="d-flex flex-wrap align-items-center gap-2 mb-2">
                <strong>{{ block.label }}</strong>
                <button
                  type="button"
                  class="btn btn-sm btn-outline-secondary ms-auto"
                  :aria-label="`${copiedKey === block.text ? 'Copied' : 'Copy'}: ${block.label}`"
                  @click="copy(block)"
                >
                  <i class="bi bi-clipboard me-1" aria-hidden="true"></i
                  >{{ copiedKey === block.text ? 'Copied' : 'Copy' }}
                </button>
              </div>
              <p v-if="copyFailed === block.text" role="alert">
                Clipboard unavailable. Select the text and copy it manually.
              </p>
              <pre class="p-3 rounded border mb-0"><code>{{ block.text }}</code></pre>
            </div>
          </div>
        </div>
      </section>

      <section class="card" aria-labelledby="tailscale-refusals">
        <div class="card-body p-3 p-md-4">
          <h3 id="tailscale-refusals" class="h5 fw-bold">Recent refusals</h3>
          <ul class="list-inline small text-break mb-2">
            <li v-for="(count, key) in status.refusals.byReason" :key="key" class="list-inline-item me-3">
              <code>{{ key }}</code>: {{ count }}
            </li>
          </ul>
          <div v-if="status.refusals.recent.length" class="table-responsive">
            <table class="table table-sm small mb-0">
              <caption class="visually-hidden">
                Most recent requests refused by BootUI
              </caption>
              <thead>
                <tr>
                  <th scope="col">Local time</th>
                  <th scope="col">Method</th>
                  <th scope="col">Path</th>
                  <th scope="col">Reason</th>
                </tr>
              </thead>
              <tbody class="font-monospace">
                <tr v-for="(event, index) in status.refusals.recent" :key="index">
                  <td>{{ formatClockTime(event.time) }}</td>
                  <td>{{ event.method }}</td>
                  <td class="text-break">{{ event.path.split('?')[0] }}</td>
                  <td>{{ event.reason }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else class="small mb-0">No recent refusals recorded.</p>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.check-severity {
  flex: 0 0 5rem;
}
pre {
  background: var(--bootui-surface-alt);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
</style>
