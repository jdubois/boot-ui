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
const denials = {
  TAILSCALE_DISABLED: 'Access is off',
  AMBIGUOUS_PROXY: 'Forwarded host and address without identity',
  FUNNEL_REQUEST: 'Funnel blocked',
  NO_TAILNET_IDENTITY: 'Missing or invalid identity',
  TAILNET_USER_NOT_ALLOWED: 'User not allowed',
  TOGGLE_REFUSED: 'Switch locked',
  NON_LOOPBACK_SOURCE: 'Untrusted connection',
  DISALLOWED_HOST: 'Host not allowed',
  CROSS_SITE_WRITE: 'Cross-site write',
  AUTHENTICATION_REQUIRED: 'Authentication required',
  ACCESS_DENIED: 'Permission denied'
}
const reason = computed(() => {
  const policy = panelActionReason(props.panel)
  if (policy) return policy
  if (status.value.locked) return 'Managed Serve keeps access ON for this launch. Use the launcher to stop sharing.'
  if (status.value.vetoed) return 'The application launcher disabled Tailscale access for this run.'
  if (!status.value.canToggle || status.value.request.origin !== 'DIRECT') {
    return 'Change this from the machine that runs the application. Connect over loopback without a proxy.'
  }
  return null
})
const denialCounts = computed(() =>
  Object.entries(status.value?.accessLog.byReason ?? {}).filter(([, count]) => count > 0)
)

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
    actionError.value = diagnosticActionError(e, 'Could not change Tailscale access')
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
        label: 'Start Serve in the foreground after enabling access',
        text: `tailscale serve --https=8443 http://127.0.0.1:${port}`
      },
      {
        label: 'Check the console and API',
        text: `https://${magicDns}:8443${basePath}/\nhttps://${magicDns}:8443${apiPath}/panels`
      },
      {
        label: 'Press Ctrl+C in the Serve terminal, then check that the route is gone',
        text: 'tailscale serve status'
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
      subtitle="Control access to BootUI through Tailscale Serve. This switch does not start or stop Serve."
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
              <h3 id="guard-state" class="h5 fw-bold mb-1">Tailscale access is {{ status.enabled ? 'ON' : 'OFF' }}</h3>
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
              <label for="tailscale-guard" class="visually-hidden">Enable Tailscale access</label>
            </div>
          </div>
          <p v-if="reason" id="guard-reason" class="small mt-2 mb-0">
            <i class="bi bi-lock me-1" aria-hidden="true"></i>{{ reason }}
          </p>
          <p id="guard-policy" class="small mt-3 mb-0">
            <template v-if="status.enabled"
              >Only listed users with a valid identity can connect through Serve.</template
            >
            <template v-else>BootUI blocks detected Tailscale requests. Local access stays available.</template>
            BootUI always blocks detected Funnel requests.
          </p>
          <p class="small text-muted mt-2 mb-0">
            This request: <strong>{{ origins[status.request.origin] }}</strong>
            <template v-if="status.request.login">
              · Reported login: <code class="text-break">{{ status.request.login }}</code>
            </template>
          </p>
        </div>
      </section>

      <section class="card mb-4" aria-labelledby="access-log">
        <div class="card-body p-3 p-md-4">
          <div class="d-flex align-items-center flex-wrap gap-3 mb-2">
            <h3 id="access-log" class="h5 fw-bold mb-0">Access log</h3>
            <span class="small"
              ><strong>{{ status.accessLog.allowed }}</strong> allowed</span
            >
            <span class="small"
              ><strong>{{ status.accessLog.denied }}</strong> denied</span
            >
            <button
              type="button"
              class="btn btn-outline-secondary btn-sm ms-auto"
              :disabled="loading || toggling"
              @click="load()"
            >
              <i class="bi bi-arrow-clockwise me-1" aria-hidden="true"></i>Refresh log
            </button>
          </div>
          <p class="small text-muted mb-2">
            Latest 50 decisions, newest first. Allowed means the request passed access checks, not that the operation
            succeeded.
          </p>
          <details v-if="denialCounts.length" class="small mb-2">
            <summary class="bootui-keyboard-target">Denials by reason since startup</summary>
            <ul class="mb-2 mt-1">
              <li v-for="[key, count] of denialCounts" :key="key">{{ denials[key] ?? key }}: {{ count }}</li>
            </ul>
          </details>
          <div v-if="status.accessLog.recent.length" class="table-responsive access-history">
            <table class="table table-sm small align-middle mb-0">
              <caption class="visually-hidden">
                Recent Tailscale access decisions
              </caption>
              <thead>
                <tr>
                  <th scope="col">Local time</th>
                  <th scope="col">User</th>
                  <th scope="col">Request</th>
                  <th scope="col">Result</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(event, index) in status.accessLog.recent" :key="index">
                  <td class="font-monospace text-nowrap">{{ formatClockTime(event.time) }}</td>
                  <td class="text-break">{{ event.login === '******' ? 'Masked' : event.login || 'Unknown' }}</td>
                  <td class="font-monospace text-break">{{ event.method }} {{ event.path.split('?')[0] }}</td>
                  <td>
                    <span class="fw-semibold" :class="event.allowed ? 'text-success-emphasis' : 'text-danger-emphasis'">
                      {{ event.allowed ? 'Allowed' : 'Denied' }}
                    </span>
                    <span v-if="!event.allowed" class="d-block text-muted">{{
                      denials[event.reason] ?? event.reason
                    }}</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else class="small mb-0">No access attempts recorded. Direct local browsing does not fill this log.</p>
        </div>
      </section>

      <section class="card mb-4" aria-labelledby="tailscale-users">
        <div class="card-body p-3 p-md-4">
          <h3 id="tailscale-users" class="h5 fw-bold mb-2">Allowed users: {{ status.allowedUserCount }}</h3>
          <ul v-if="status.request.origin === 'DIRECT' && status.allowedUsers.length" class="list-inline small mb-2">
            <li v-for="(user, index) in status.allowedUsers" :key="index" class="list-inline-item">
              <code class="text-break">{{ user }}</code>
            </li>
          </ul>
          <p v-else-if="status.allowedUserCount" class="small mb-2">
            Logins are visible only locally when the exposure policy permits.
          </p>
          <p v-else class="small mb-2">No one can connect through Serve until you list a user.</p>
          <p class="small text-muted mb-0">
            Set <code>bootui.tailscale.allowed-users</code> in application configuration and restart to change the list.
          </p>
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

      <details class="card mb-4" id="tailscale-setup">
        <summary class="bootui-keyboard-target h5 fw-bold p-3 p-md-4 mb-0">Setup and cleanup</summary>
        <div class="card-body p-3 p-md-4 pt-md-0">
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
                Avoid <code>--tcp</code> and <code>--tls-terminated-tcp</code>. BootUI cannot detect headerless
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
      </details>
    </template>
  </div>
</template>

<style scoped>
.access-history {
  max-height: 24rem;
}
.access-history td {
  padding-block: 0.65rem;
}
.access-history th {
  white-space: nowrap;
}
.check-severity {
  flex: 0 0 5rem;
}
pre {
  background: var(--bootui-surface-alt);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
</style>
