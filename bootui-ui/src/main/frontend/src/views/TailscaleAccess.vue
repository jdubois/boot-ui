<script setup>
import {computed, inject, nextTick, onBeforeUnmount, ref} from 'vue'
import {getJson} from '../api.js'
import {getBootUiApplicationPath, getBootUiBasePath} from '../utils/bootUiPath.js'
import {
  diagnosticActionError,
  getDiagnosticAcknowledgement,
  isTailscaleAccessStatus,
  isTailscaleCheck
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
const checking = ref(false)
let checkController
let disposed = false
onBeforeUnmount(() => {
  disposed = true
  checkController?.abort()
})
const discovery = ref(null)
const userError = ref('')
const checkButton = ref(null)
const userButton = ref(null)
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
  discovery.value = report.request.origin === 'DIRECT' && !reason.value ? report.lastCheck : null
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
const busy = computed(() => loading.value || toggling.value || checking.value)
const switchBusy = computed(() => loading.value || toggling.value || (checking.value && !status.value.enabled))
const connection = {CONNECTED: 'Connected', DISCONNECTED: 'Disconnected', UNKNOWN: 'Unknown'}
const canAllow = computed(() => !reason.value && discovery.value?.checkId && !status.value.allowedUserCount)
const warnings = computed(() =>
  status.value.readiness.filter((check) => check.severity !== 'INFO' && !['users', 'host', 'token'].includes(check.id))
)
const tokenHelp = computed(() => status.value.readiness.find((check) => check.id === 'token'))
function describe(value, yes, no) {
  return value === null ? 'Unknown' : value ? yes : no
}

async function checkConfiguration() {
  if (disposed || reason.value || busy.value) return
  const controller = new AbortController()
  checkController = controller
  checking.value = true
  discovery.value = null
  userError.value = ''
  try {
    const result = await getJson('api/tailscale-access/check', {
      method: 'POST',
      signal: controller.signal,
      headers: {'Content-Type': 'application/json'},
      body: '{}'
    })
    if (controller.signal.aborted || reason.value) return
    if (!isTailscaleCheck(result)) throw new Error('Invalid Tailscale check response')
    discovery.value = result
  } catch (e) {
    if (!controller.signal.aborted)
      userError.value = diagnosticActionError(e, 'Could not check Tailscale configuration')
  } finally {
    if (checkController === controller) {
      checkController = null
      checking.value = false
    }
  }
}

async function changeUser() {
  if (reason.value || busy.value) return
  const remove = status.value.temporaryUser
  if (!remove && (!discovery.value?.checkId || status.value.allowedUserCount)) return
  toggling.value = true
  userError.value = ''
  const body = remove ? {action: 'remove'} : {action: 'allow', checkId: discovery.value.checkId}
  try {
    accept(
      await getDiagnosticAcknowledgement(
        'api/tailscale-access/local-user',
        {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(body)},
        (report) =>
          isTailscaleAccessStatus(report) &&
          report.temporaryUser === !remove &&
          report.allowedUserCount === (remove ? 0 : 1)
      )
    )
  } catch (e) {
    userError.value = diagnosticActionError(e, 'Could not change the allowed user')
    await load()
  } finally {
    toggling.value = false
    await nextTick()
    ;(userButton.value ?? checkButton.value)?.focus()
  }
}

async function toggle(event) {
  // Keep the switch on the last acknowledged state, including while a write is pending.
  event.target.checked = status.value.enabled
  if (reason.value || switchBusy.value) return
  // A slow local check must never prevent turning access off.
  checkController?.abort()
  checking.value = false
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
    return
  } finally {
    toggling.value = false
  }
  if (enabled) await checkConfiguration()
}

const tabs = [
  {id: 'serve', label: 'Tailscale Serve (recommended)'},
  {id: 'direct', label: 'Direct access with a token'},
  {id: 'avoid', label: 'Never do this'}
]
const selected = ref('serve')
const basePath = getBootUiBasePath()
const applicationPath = getBootUiApplicationPath()
const hostname = computed(() => {
  if (status.value.request.origin !== 'DIRECT') return null
  const name = discovery.value?.hostname ?? status.value.configuredHostname
  return name && /^[a-z0-9-]+(?:\.[a-z0-9-]+)+\.ts\.net$/.test(name) ? name : null
})
const endpoint = computed(() => {
  const check = discovery.value
  if (
    check?.connection !== 'CONNECTED' ||
    !check.hostname ||
    !hostname.value ||
    !check.serve ||
    check.funnel !== false ||
    !check.httpsPort
  )
    return null
  const origin = `https://${hostname.value}${check.httpsPort === 443 ? '' : `:${check.httpsPort}`}`
  return {text: `${origin}${basePath}/`, origin}
})
const serveCommand = computed(() => ({
  label: 'Example: start Serve in the foreground after enabling access',
  text: `tailscale serve --https=8443 http://127.0.0.1:${status.value.port}`
}))
const applicationUrl = computed(() =>
  endpoint.value && status.value.applicationProtected ? {text: `${endpoint.value.origin}${applicationPath}`} : null
)
const showServeCommand = computed(() => {
  const check = discovery.value
  return !reason.value && check?.connection === 'CONNECTED' && check.serve === false && check.funnel === false
})
const endpointTip = computed(() => {
  if (status.value.locked) return 'Use the Tailscale URL printed by the launcher after Serve starts.'
  if (reason.value) return 'The Serve URL is available only after a local configuration check on the application host.'
  if (checking.value) return 'Checking for a Serve route to this application…'
  const check = discovery.value
  if (check?.funnel) return 'No URL while Funnel is configured. Never share BootUI publicly through Funnel.'
  if (check?.connection === 'DISCONNECTED') return 'Connect Tailscale on this host, then check the configuration again.'
  if (check?.connection === 'CONNECTED' && !hostname.value)
    return 'No MagicDNS hostname is available. Check MagicDNS on the application host.'
  if (check?.serve === false) {
    return `The app listens on port ${status.value.port}, but Tailscale Serve is not forwarding to it.`
  }
  if (check?.serve && check.funnel === false)
    return 'No matching HTTPS route was found. Check that Serve forwards / to this application’s loopback port.'
  if (check)
    return 'BootUI could not verify the Serve route. Check the Tailscale configuration on the application host.'
  const hostWarning = status.value.readiness.find((item) => item.id === 'host' && item.severity !== 'INFO')
  if (!status.value.configuredHostname && hostWarning)
    return [hostWarning.message, hostWarning.fix].filter(Boolean).join(' ')
  return 'Serve can use a different port from the local app. Check the configuration to find the URL.'
})
const snippets = computed(() => {
  const {port, apiPath} = status.value
  const detected = reason.value ? null : discovery.value
  const magicDns = hostname.value ?? '<node>.<tailnet>.ts.net'
  const login = detected?.login && detected.login !== '******' ? detected.login : '<tailnet-login>'
  const bind = panels?.value?.platform === 'quarkus' ? 'quarkus.http.host' : 'server.address'
  return {
    serve: [
      {
        label: 'Optional: protect the whole app (restart required)',
        text: `${bind}=127.0.0.1
bootui.tailscale.protect-application=true
# bootui.tailscale.application-only-users=teammate@example.org`
      },
      {
        label: 'Optional: configure console access at startup',
        text: `bootui.tailscale.enabled=ON
bootui.tailscale.allowed-users=${login}
bootui.allowed-hosts=${magicDns}`
      },
      endpoint.value
        ? {
            label: 'Check the console and API',
            text: `${endpoint.value.text}\n${endpoint.value.origin}${apiPath}/panels`
          }
        : serveCommand.value,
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
      subtitle="Tailscale Serve gives this app a private HTTPS address on your tailnet."
      :loading="busy"
      :last-fetched="lastFetched"
      :error="error"
      :refreshable="manifestAvailable"
      @refresh="load"
    />
    <UnavailableState v-if="!manifestAvailable" icon="bi-router" :message="manifestUnavailableReason" />
    <PanelSkeleton v-else-if="loading && !status" />
    <template v-else-if="status">
      <section class="card access-panel mb-4" aria-labelledby="guard-state">
        <div class="card-body p-3 p-md-4">
          <div class="d-flex align-items-center gap-3 mb-2">
            <div class="flex-grow-1" role="status" aria-live="polite" aria-atomic="true">
              <h3 id="guard-state" class="h5 fw-bold mb-1">
                Tailscale access is
                <span :class="status.enabled ? 'text-success' : 'text-muted'">{{ status.enabled ? 'ON' : 'OFF' }}</span>
              </h3>
              <p class="d-flex flex-wrap column-gap-3 small text-muted mb-0">
                <span v-if="status.overridden"
                  >Overrides configured <code>{{ status.configuredMode }}</code> until restart.</span
                >
                <span v-else
                  >Configured: <code>{{ status.configuredMode }}</code>. Changes apply until restart.</span
                >
                <span
                  >This request: <strong>{{ origins[status.request.origin] }}</strong></span
                >
                <template v-if="status.request.login">
                  <span
                    >Reported login: <code class="text-break">{{ status.request.login }}</code></span
                  >
                </template>
              </p>
              <p v-if="actionError" class="alert alert-danger mt-2 mb-0">{{ actionError }}</p>
            </div>
            <label class="form-check form-switch access-switch m-0 p-0" for="tailscale-guard">
              <input
                id="tailscale-guard"
                class="form-check-input bootui-keyboard-target"
                type="checkbox"
                role="switch"
                :checked="status.enabled"
                :disabled="!!reason"
                :aria-disabled="switchBusy || !!reason"
                :aria-busy="toggling"
                :aria-describedby="reason ? 'guard-reason guard-policy' : 'guard-policy'"
                @change="toggle"
              />
              <span class="visually-hidden">Enable Tailscale access</span>
            </label>
          </div>
          <p v-if="reason" id="guard-reason" class="small mt-2 mb-0">
            <i class="bi bi-lock me-1" aria-hidden="true"></i>{{ reason }}
          </p>
          <div id="guard-policy" class="small">
            <p class="mb-1">
              <strong class="me-1">{{ status.applicationProtected ? 'App and console' : 'Console only' }}.</strong>
              <template v-if="status.enabled"
                >Only listed users with a valid identity can connect through Serve to
                {{ status.applicationProtected ? 'the app or console' : 'BootUI' }}.</template
              >
              <template v-else
                >BootUI blocks detected Tailscale requests to
                {{ status.applicationProtected ? 'the app and console' : 'the console' }}. Local access stays
                available.</template
              >
              BootUI always blocks detected Funnel requests
              {{ status.applicationProtected ? 'to both' : 'to the console' }}.
            </p>
            <p v-if="status.applicationProtected" class="mb-0">
              Console users can also reach the app. App-only users cannot open BootUI. The app’s own sign-in still
              applies.
            </p>
            <p v-else class="mb-0">
              Serve shares the whole app. Turning this switch off leaves the app reachable. To protect it too, set
              <code>bootui.tailscale.protect-application=true</code> in development and restart.
            </p>
            <p v-if="!status.enabled && !reason" class="text-muted mt-1 mb-0">
              Turning access on checks the Serve address. It does not start sharing.
            </p>
          </div>
          <div v-for="warning in warnings" :key="warning.id" class="alert alert-warning small mt-3 mb-0" role="note">
            <i class="bi bi-exclamation-triangle me-1" aria-hidden="true"></i>
            <strong>{{ warning.message }}</strong>
            <span v-if="warning.fix" class="ms-1">{{ warning.fix }}</span>
          </div>
          <section v-if="!reason" class="access-row" aria-labelledby="tailscale-host">
            <h4 class="h6 fw-semibold mb-0" id="tailscale-host">This host</h4>
            <div class="small" role="status">
              <template v-if="discovery">
                <div class="d-flex flex-wrap align-items-baseline gap-2">
                  <strong :class="{'text-success': discovery.connection === 'CONNECTED'}">{{
                    connection[discovery.connection]
                  }}</strong>
                  <code v-if="discovery.hostname" class="text-break">{{ discovery.hostname }}</code>
                </div>
                <div class="host-services">
                  <span>MagicDNS: {{ describe(discovery.magicDns, 'Enabled', 'Disabled') }}</span>
                  <span>Serve: {{ describe(discovery.serve, 'Configured', 'Not configured') }}</span>
                  <span :class="{'text-danger-emphasis fw-semibold': discovery.funnel}"
                    >Funnel: {{ describe(discovery.funnel, 'Configured', 'Not configured') }}</span
                  >
                </div>
                <p v-if="discovery.temporaryHost" class="mb-0">
                  Serve address allowed until you turn access off or restart.
                </p>
                <p v-if="discovery.message" class="mb-0">{{ discovery.message }}</p>
                <p class="text-muted mb-0 mt-1">
                  Last checked {{ new Date(discovery.checkedAt).toLocaleString()
                  }}<template v-if="discovery.source"> via {{ discovery.source }}</template>
                </p>
              </template>
              <span v-else-if="checking">Reading local Tailscale settings…</span>
              <span v-else class="text-muted">Not checked yet. Check the local account and sharing settings.</span>
            </div>
            <button
              ref="checkButton"
              type="button"
              class="btn btn-outline-secondary btn-sm"
              :aria-disabled="busy"
              :aria-busy="checking"
              @click="checkConfiguration"
            >
              <i class="bi bi-arrow-clockwise me-1" aria-hidden="true"></i
              >{{ checking ? 'Checking Tailscale…' : 'Check Tailscale configuration' }}
            </button>
          </section>
          <p v-if="userError" role="alert" class="alert alert-danger small mt-2 mb-0">{{ userError }}</p>
          <section class="access-row" aria-labelledby="tailscale-users">
            <h4 id="tailscale-users" class="h6 fw-semibold mb-0">
              {{ status.applicationProtected ? 'Console users' : 'Allowed users' }}: {{ status.allowedUserCount }}
            </h4>
            <div role="status" class="small">
              <ul v-if="status.request.origin === 'DIRECT' && status.allowedUsers.length" class="list-unstyled mb-0">
                <li v-for="(user, index) in status.allowedUsers" :key="index" class="text-break">
                  <strong>{{ status.allowedUserNames[index] }}</strong>
                  <code v-if="user !== '******' && user !== status.allowedUserNames[index]" class="ms-1">{{
                    user
                  }}</code>
                </li>
              </ul>
              <p v-else-if="status.allowedUserCount" class="text-muted mb-0">
                Logins are visible only locally when the exposure policy permits.
              </p>
              <p v-else-if="!canAllow" class="text-muted mb-0">
                No one can connect to BootUI through Serve yet.
                <template v-if="!reason"
                  >Check the local account or set <code>bootui.tailscale.allowed-users</code>.</template
                >
              </p>
              <p v-if="status.temporaryUser" class="text-muted mb-0">Local account allowed until restart.</p>
              <p
                v-if="!reason && discovery?.login && !status.allowedUserNames.includes(discovery.displayName)"
                class="mb-0 text-break"
              >
                Local account: <strong>{{ discovery.displayName ?? 'Masked' }}</strong>
                <code v-if="discovery.login !== '******' && discovery.login !== discovery.displayName" class="ms-1">{{
                  discovery.login
                }}</code>
              </p>
              <p v-if="canAllow" class="text-muted mb-0">
                Confirm this account in Tailscale first. Access applies to all its devices.
              </p>
            </div>
            <button
              v-if="!reason && (status.temporaryUser || canAllow)"
              ref="userButton"
              type="button"
              class="btn btn-sm"
              :class="status.temporaryUser ? 'btn-outline-secondary' : 'btn-outline-primary'"
              :aria-disabled="busy"
              @click="changeUser"
            >
              {{ status.temporaryUser ? 'Remove temporary user' : 'Allow this user until restart' }}
            </button>
          </section>
          <section v-if="status.applicationProtected" class="access-row" aria-labelledby="app-only-users">
            <h4 id="app-only-users" class="h6 fw-semibold mb-0">
              App-only users: {{ status.applicationOnlyUserCount }}
            </h4>
            <div class="small">
              <ul
                v-if="status.request.origin === 'DIRECT' && status.applicationOnlyUserNames.length"
                class="list-unstyled mb-0"
              >
                <li
                  v-for="(name, index) of status.applicationOnlyUserNames"
                  :key="index"
                  class="text-break fw-semibold"
                >
                  {{ name }}
                </li>
              </ul>
              <span v-else-if="status.applicationOnlyUserCount">Names are hidden in this view.</span>
              <span v-else>Only console users can reach the app through Serve when access is on.</span>
              <p class="text-muted mb-0">
                Set <code>bootui.tailscale.application-only-users</code> and restart to change this list.
              </p>
            </div>
          </section>
          <div v-if="applicationUrl" class="access-row">
            <strong class="h6 fw-semibold mb-0">App URL</strong>
            <div class="small">
              <code class="text-break user-select-all">{{ applicationUrl.text }}</code>
              <p v-if="copyFailed === applicationUrl.text" role="alert" class="mb-0">
                Clipboard unavailable. Select the URL and copy it manually.
              </p>
            </div>
            <button type="button" class="btn btn-outline-secondary btn-sm" @click="copy(applicationUrl)">
              <i class="bi bi-clipboard me-1" aria-hidden="true"></i
              >{{ copiedKey === applicationUrl.text ? 'Copied' : 'Copy app URL' }}
            </button>
          </div>
          <div class="access-row">
            <strong class="h6 fw-semibold mb-0">BootUI URL</strong>
            <p v-if="endpoint && !discovery.hostAllowed" class="small text-muted mb-0">
              {{ status.enabled ? 'Turn access off and back on locally' : 'Turn access on locally' }} to allow this
              Serve address for this run.
            </p>
            <template v-else-if="endpoint">
              <div class="small">
                <code class="text-break user-select-all">{{ endpoint.text }}</code>
                <p v-if="copyFailed === endpoint.text" role="alert" class="mb-0">
                  Clipboard unavailable. Select the URL and copy it manually.
                </p>
              </div>
              <button
                id="copy-bootui-url"
                type="button"
                class="btn btn-outline-secondary btn-sm"
                @click="copy(endpoint)"
              >
                <i class="bi bi-clipboard me-1" aria-hidden="true"></i
                >{{ copiedKey === endpoint.text ? 'Copied' : 'Copy URL' }}
              </button>
            </template>
            <template v-else-if="showServeCommand">
              <div class="small">
                <p class="mb-1">{{ endpointTip }}</p>
                <p class="text-muted mb-2">
                  This will share the whole app. Bind it to <code>127.0.0.1</code>, restrict tailnet access and check
                  that port 8443 is free. Then run in a second terminal:
                </p>
                <code class="d-block text-break user-select-all">{{ serveCommand.text }}</code>
                <p class="text-muted mt-1 mb-0">
                  Check the configuration again for the URL. Press Ctrl+C to stop sharing.
                </p>
                <p v-if="copyFailed === serveCommand.text" role="alert" class="mb-0">
                  Clipboard unavailable. Select the command and copy it manually.
                </p>
              </div>
              <button type="button" class="btn btn-outline-secondary btn-sm" @click="copy(serveCommand)">
                <i class="bi bi-clipboard me-1" aria-hidden="true"></i
                >{{ copiedKey === serveCommand.text ? 'Copied' : 'Copy command' }}
              </button>
            </template>
            <p v-else class="small text-muted mb-0">{{ endpointTip }}</p>
          </div>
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
            <button type="button" class="btn btn-outline-secondary btn-sm ms-auto" :disabled="busy" @click="load()">
              <i class="bi bi-arrow-clockwise me-1" aria-hidden="true"></i>Refresh log
            </button>
          </div>
          <p class="small text-muted mb-2">
            Latest 50 console decisions, newest first. App requests are not logged here. Allowed means the request
            passed access checks, not that the operation succeeded.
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
                  <td class="text-break">
                    <template v-if="event.displayName">{{ event.displayName }}</template>
                    <template v-else-if="!event.login">Unknown</template>
                    <template v-else-if="event.login === '******'">Masked</template>
                    <code
                      v-if="event.login && event.login !== '******' && event.login !== event.displayName"
                      class="d-block"
                      >{{ event.login }}</code
                    >
                  </td>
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
            <template v-if="tab.id === 'serve'">
              <p>
                <template v-if="tokenHelp">{{ tokenHelp.message }} </template>
                Bind the app to <code>127.0.0.1</code> and enable MagicDNS and HTTPS certificates. Turn access on
                locally and confirm your account. Start Serve in a separate terminal.
                <template v-if="!endpoint"
                  >Check that port 8443 is free before running the example, then check the configuration
                  again.</template
                >
              </p>
              <p>
                <strong>Whole-app protection is optional.</strong> Add the properties below to your development profile
                before sharing. With protection on, direct loopback requests still work. Other network connections and
                unidentified proxies are blocked. Only listed accounts can use Serve when access is on. App-only users
                still need to sign in if your app requires it.
              </p>
              <p>
                Uncomment the app-only example and replace it with exact, comma-separated logins for testers. Keep them
                out of the console list. Stop Serve before stopping the app: this protection runs only while BootUI is
                active.
              </p>
            </template>
            <template v-else-if="tab.id === 'direct'">
              <p v-if="status.applicationProtected" class="alert alert-warning">
                Direct remote app access is blocked by whole-app protection. Use Tailscale Serve instead.
              </p>
              <p>
                This connects directly to the app’s Tailscale IP without Serve. The switch above does not control this
                connection. Keep remote devices outside trusted proxies and use HTTPS to protect the token.
              </p>
              <p>
                After restarting with direct access enabled, search the application startup log for
                <code>BootUI bearer token for non-local API access:</code>. Paste only the value after the colon into
                <strong>Unlock BootUI</strong>. A generated token changes on restart.
              </p>
              <p>
                If you set <code>bootui.authentication.token</code> (for example, through
                <code>BOOTUI_AUTHENTICATION_TOKEN</code>), use that value instead. BootUI never prints it.
              </p>
            </template>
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
.access-panel {
  container-type: inline-size;
}
.access-switch {
  display: flex;
  align-items: center;
  min-block-size: 44px;
  cursor: pointer;
}
.access-switch .form-check-input {
  width: 3.25rem;
  height: 1.75rem;
  min-block-size: 1.75rem;
  flex-shrink: 0;
  margin: 0;
  cursor: inherit;
}
.access-row {
  display: grid;
  grid-template-columns: 10rem minmax(0, 1fr) auto;
  align-items: center;
  gap: 0.5rem 1rem;
  margin-top: 1rem;
  padding-top: 1rem;
  border-top: 1px solid var(--bootui-border-alt);
}
.access-row > :nth-child(2):where(:last-child) {
  grid-column: 2 / -1;
}
.access-row > button {
  justify-self: end;
}
.host-services {
  display: flex;
  flex-wrap: wrap;
  gap: 0.125rem 1rem;
  margin-top: 0.25rem;
}
@container (max-width: 48rem) {
  .access-row {
    grid-template-columns: minmax(0, 1fr) auto;
  }
  .access-row > :nth-child(2) {
    grid-column: 1 / -1;
    grid-row: 2;
  }
}
@container (max-width: 30rem) {
  .access-row {
    grid-template-columns: minmax(0, 1fr);
  }
  .access-row > button {
    justify-self: start;
  }
}
.access-history {
  max-height: 24rem;
}
.access-history td {
  padding-block: 0.65rem;
}
.access-history th {
  white-space: nowrap;
}
pre {
  background: var(--bootui-surface-alt);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
</style>
