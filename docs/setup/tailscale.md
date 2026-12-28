# BootUI over Tailscale Serve

**Unreleased**: the latest release does not check Tailscale identities. Do not use Serve with that release.
Live verification is [incomplete](https://github.com/jdubois/boot-ui/issues/1969). For an alternative, see
[direct binding](environments.md#direct-access-over-a-tailnet).

Tailscale Serve gives devices on your tailnet a private HTTPS address and forwards requests to your local app.
BootUI checks the Tailscale login supplied by Serve. You do not need a BootUI token for this connection.
[Direct remote access](../PROPERTIES.md#remote-api-authentication) uses a token instead.
Restrict the HTTPS port to your own devices with tailnet grants or ACLs. Serve shares the whole app, not just BootUI.

## Prepare a development instance

Use an isolated development app bound to `127.0.0.1`. Enable MagicDNS and HTTPS certificates in your tailnet.
Keep `bootui.allow-non-localhost` off. Check the [proxy rules](../PROPERTIES.md#tailscale-identity)
if you use other development proxies.

1. Open **Tailscale Access** on the application host and turn access on. BootUI checks the local Tailscale
   configuration. If Serve already forwards to this app, BootUI allows that exact hostname and HTTPS port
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

After verifying the proxy and access rules with a disposable backend, check that the port is free.
If both Serve and Funnel are off, select **Copy command** and run it in a second
terminal. The command uses your app's HTTP port (`8080` in this example):

```bash
tailscale serve --https=8443 http://127.0.0.1:8080
```

Here, `8080` is the application's HTTP port and `8443` is Serve's HTTPS port. The BootUI switch
does not start Serve. Select **Check Tailscale configuration** to allow the new route, then **Copy URL** to open BootUI on another
device. If BootUI cannot identify an HTTPS route forwarding `/` to this application's loopback port,
it shows a tip instead of guessing the URL. Refresh the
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
