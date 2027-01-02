# BootUI over Tailscale Serve

**Unreleased**: the latest release does not check Tailscale identities. Do not use Serve with that release.
Live verification is [incomplete](https://github.com/jdubois/boot-ui/issues/1969). For an alternative, see
[direct binding](environments.md#direct-access-over-a-tailnet).

**Tailscale Access controls BootUI only.** The switch and allowed users apply to the console and its API.
They never change who can use your application. Its own security rules still apply.

Tailscale Serve gives devices on your tailnet a private HTTPS address for the BootUI path.
BootUI checks the Tailscale login supplied by Serve. You do not need a BootUI token for this connection.
[Direct remote access](../PROPERTIES.md#remote-api-authentication) uses a token instead.
Restrict the HTTPS port to your own devices with tailnet grants or ACLs.

## Prepare a development instance

Use an isolated development app bound to `127.0.0.1`. Enable MagicDNS and HTTPS certificates in your tailnet.
Keep `bootui.allow-non-localhost` off. Check the [proxy rules](../PROPERTIES.md#tailscale-identity)
if you use other development proxies.

1. Open **Tailscale Access** on the application host and turn access on. BootUI checks the local Tailscale
   configuration. If Serve already forwards the BootUI paths, BootUI allows that exact hostname and HTTPS port
   for listed users until you switch access off or restart. No property change is needed.
2. If the user list is empty, confirm the local account in Tailscale and select **Allow this user until restart**.
   This permits the account, not just the current device. Tagged nodes have no personal login.
3. If the route already exists, select **Copy URL** and open the address on your other device.
   Otherwise, [start Serve](#connect-and-disconnect).

BootUI reads the local daemon socket on Linux or an installed client, including the macOS app.
If the check is unavailable (for example, inside a container), inspect `tailscale serve status` and
`tailscale funnel status` on the host. **Unknown** does not mean sharing is off.

## Persistent or manual setup

For access at startup, including `bootui run --tailscale`, set these development properties instead.
Use the full MagicDNS name without a port or trailing dot. Restart after changing properties.

```properties
bootui.tailscale.enabled=ON
bootui.tailscale.allowed-users=developer@example.org
bootui.allowed-hosts=<node>.<tailnet>.ts.net
```

## Connect and disconnect

After verifying the proxy and access rules with a disposable backend, check `tailscale serve status`.
If you previously forwarded `/`, stop that route first: it can expose the entire app even with the
BootUI switch off. Press Ctrl+C in its terminal or remove only the background route you own.
If both Serve and Funnel are off, select **Copy command** and run it in a second
terminal. The command uses your app's HTTP port (`8080` in this example):

```bash
tailscale serve --https=8443 --set-path=/bootui http://127.0.0.1:8080/bootui
```

Serve listens on HTTPS port `8443`. It strips the [public mount](https://tailscale.com/docs/reference/tailscale-cli/serve),
so the target must include `/bootui` too. This keeps `/bootui/api` under the console without forwarding `/`.
Reserve the entire console path for BootUI. A path mount is not a substitute for application security.

Select **Check Tailscale configuration**, then **Copy URL**. From your other device, confirm the console
loads and that the same HTTPS address with `/` does not open the application. Check the
[access log](../features/developer-tools.md#tailscale-access) locally.

To disconnect, press Ctrl+C in the Serve terminal. Switching BootUI access off blocks new detected
console requests, not existing streams or other routes. Check `tailscale serve status` before restarting
or reusing the port. For a background route you own, repeat its command with `off` instead of resetting all routes.

### Custom paths

Use the full console path, including any application prefix, on both sides of the command. If the API
is outside that path, the panel and CLI won't suggest a broader route. Configure two separate mounts
manually on the same private HTTPS listener, each targeting its identical loopback path. For example,
map `/host/dev-console` to `http://127.0.0.1:8080/host/dev-console` and `/host/internal/bootui-api`
to `http://127.0.0.1:8080/host/internal/bootui-api`. Recheck to verify both before copying the URL.

## Limits

- Do not use Funnel, `--tcp`, `--tls-terminated-tcp` or a second proxy. Without proxy markers the request
  looks direct. A proxy that passes through client identity headers cannot establish a trusted identity.
- Tagged devices lack user logins. A forwarded request without a login is refused, even with an API token.
- Spring requires a supported raw socket binding. If native forwarding loses the peer, use framework forwarding.
  On Quarkus, disable forwarded-host rewriting so the original Host remains available.
- Browser writes still require same-origin protections. Origin-only clients must match the backend scheme and
  port as well as the host. BootUI does not use forwarded scheme information to grant access.
