# BootUI over Tailscale Serve

**Unreleased**: the latest release does not check Tailscale identities. Do not use Serve with that release.
Live verification is [incomplete](https://github.com/jdubois/boot-ui/issues/1969). For an alternative, see
[direct binding](environments.md#direct-access-over-a-tailnet).

Serve connects to the application over loopback. The application sees a local peer, so setting an API token
or allowing a MagicDNS hostname alone does not authenticate the person at the browser. Restrict the HTTPS port
to your own devices with tailnet grants or ACLs. Serve forwards the application, not just BootUI.

## Prepare a development instance

Use an isolated development app bound to `127.0.0.1`. Enable MagicDNS and HTTPS certificates in your tailnet.
Check `tailscale serve status` and `tailscale funnel status` first. Do not reuse a configured port.
Use the full MagicDNS name without a port or trailing dot, and list each permitted login:

```properties
bootui.tailscale.enabled=ON
bootui.tailscale.allowed-users=developer@example.org
bootui.allowed-hosts=<node>.<tailnet>.ts.net
```

Keep `bootui.allow-non-localhost` off. **Tailscale Access** defaults to off. Enable it from direct loopback
for this run, or set `ON` as above to persist the choice. Identity verification is mandatory either way.
Check the [proxy detection rules](../PROPERTIES.md#tailscale-identity) if you use other development proxies.

## Connect and disconnect

After verifying the proxy and access rules with a disposable backend, use a foreground session so you can
stop sharing with Ctrl+C. Replace `8080` with the application's port:

```bash
tailscale serve --https=8443 http://127.0.0.1:8080
```

On another device, open the HTTPS URL printed by Serve with the console path appended. Refresh the
[access log](../features/developer-tools.md#tailscale-access) locally to see the results. Switching access
off blocks new detected requests, not existing streams or the rest of the app. Stop Serve separately
and check `tailscale serve status` before restarting or reusing the port. For a background route you own, use
`tailscale serve --https=8443 http://127.0.0.1:8080 off` rather than resetting all routes.

## Limits

- Do not use Funnel, `--tcp`, `--tls-terminated-tcp` or a second proxy. Without proxy markers the request
  looks direct. A proxy that passes through client identity headers cannot establish a trusted identity.
- Tagged devices lack user logins. A forwarded request without a login is refused, even with an API token.
- Spring requires a supported raw socket binding. If native forwarding loses the peer, use framework forwarding.
  On Quarkus, disable forwarded-host rewriting so the original Host remains available.
- Browser writes still require same-origin protections. Origin-only clients must match the backend scheme and
  port as well as the host. BootUI does not use forwarded scheme information to grant access.
