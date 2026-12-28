---
title: Docker and command-line application setup
description: Open BootUI for a Spring Boot app in Docker, configure the trusted container gateway or add a web server to a command-line application.
---

# Non-standard runtimes

BootUI assumes a locally reachable web application. Command-line applications and containers each need one small
adjustment.

## Command-line (non-web) applications

The starter brings no web stack. To serve BootUI from a command-line application, add
`spring-boot-starter-webmvc` (or `spring-boot-starter-web`) as well, providing Spring MVC and an embedded servlet
container. When BootUI is active and both are on the classpath, it starts a servlet
web server even if your application declares `spring.main.web-application-type=none`, or calls
`SpringApplication#setWebApplicationType(NONE)`. Your `CommandLineRunner` and `ApplicationRunner` beans still run as
usual, and the application then keeps running so the console stays reachable.

Without Spring MVC and a supported embedded container, BootUI leaves the application non-web and exposes no console.

Set `bootui.force-web=false` to opt out and keep your declared web-application type. Applications that are already
servlet web applications, or that are explicitly reactive, are left untouched, and because BootUI activates only in
development by default, production is unaffected.

::: tip Spring Cloud bootstrap contexts are never forced
The transient bootstrap context created by `spring-cloud-starter-bootstrap` has no embedded web server, so forcing it
would fail startup with `MissingWebServerFactoryBeanException`. BootUI detects that context, leaves it alone, and
forces the servlet web type on your main application as usual.
:::

## Running inside a Docker container

When you publish a port and browse to `http://localhost:8080/bootui`, the request reaches the application from the
Docker gateway, which is not a loopback address. BootUI fails closed and rejects it. Two settings fix that:

1. **Activate BootUI inside the container.** A repackaged jar strips DevTools, and activation reads the _active_
   profiles rather than `spring.profiles.default`. Set `SPRING_PROFILES_ACTIVE=dev` or `BOOTUI_ENABLED=ON`. Without
   this you get a 404 on `/bootui`, not a rejection.
2. **Trust the container gateway.** Set `bootui.trust-container-gateway=AUTO`. BootUI then detects the gateway
   addresses that published-port traffic arrives from and trusts only those `/32` or `/128` hosts as
   loopback-equivalent, on any Docker flavor.

```bash
docker run -p 127.0.0.1:8080:8080 \
  -e SPRING_PROFILES_ACTIVE=dev \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  your-image
```

Then open <http://localhost:8080/bootui> from the host. Use `ON` instead of `AUTO` to trust a detected gateway even
when the container heuristics are inconclusive.

::: details How detection works, and what stays enforced

On Linux Docker Engine, BootUI reads the bridge default gateway from `/proc/net/route`, typically `172.17.0.1`. On
Docker Desktop the SNAT source is `192.168.65.1`, which is not the route-table gateway, so BootUI resolves the
`gateway.docker.internal` name that Docker Desktop injects into every container. The lookup is resolved once and
cached.

Detection relaxes only the source-address check. The `Host` allow-list and cross-site-write protection stay in force,
and sibling containers are not trusted, because their traffic carries their own address rather than the gateway's.

It also fails closed. On Linux Docker Engine and on bare metal, `gateway.docker.internal` does not resolve, which
means no extra gateway. If that name is unavailable on Docker Desktop, verify the observed gateway and trust that
single address through `bootui.trusted-proxies`, for example `192.168.65.1/32`.

:::

::: warning The published-port bind address matters
`-p 8080:8080` binds `0.0.0.0:8080` on the host, so a LAN client reaching `hostLanIP:8080` is SNAT'd to the same
gateway. Trusting the gateway `/32` therefore trusts anything that can reach the published port, which in this bind
mode includes the LAN. That is why the feature is off by default. For strict loopback equivalence, bind the port to
localhost: `docker run -p 127.0.0.1:8080:8080 …`.
:::

### Run an existing Spring Boot JAR without changing its build

To try BootUI on an existing Spring Boot 4 application without adding the starter to `pom.xml` or `build.gradle`, mount
your repackaged `.jar` or `.war` into `jdubois/bootui-spring-runner`:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  -v "$PWD/target/my-app.jar:/app/app.jar:ro" \
  jdubois/bootui-spring-runner
```

Each release publishes multi-arch (`linux/amd64`, `linux/arm64`) tags `<version>`, `v<version>`, `<major>.<minor>`,
`<major>`, and (on the newest major) `latest`. Or derive a test image — any single `.jar` or `.war` copied into `/app/`
is picked up automatically (set `BOOTUI_APP_JAR=/app/<file>` when `/app/` contains more than one executable archive),
and pass `-e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO` alongside `-p 127.0.0.1:8080:8080` when you run it:

```dockerfile
FROM jdubois/bootui-spring-runner
COPY target/my-app-*.jar /app/
```

The image pre-enables `BOOTUI_ENABLED=ON`, `/var/bootui` state storage, the
BootUI `-javaagent` (`BOOTUI_AGENT_ENABLED=false` disables claiming it), and `/opt/bootui/bootui-cli.jar` for
`docker exec` CLI checks. Both Spring MVC and Spring WebFlux archives keep their own web stack.

Limitations:

- Requires a repackaged Spring Boot 4 JVM `.jar` or `.war` that already includes a web starter, built and run without
  `spring.aot.enabled=true`. Archives on an older Spring Boot `4.x` minor than the runner image must already include
  `spring-boot-starter-actuator` so framework minors are never mixed.
- Packaged Quarkus JARs are rejected; Quarkus wires extensions at build time and needs [dev mode](quarkus.md).

### Custom proxies, bridges, or LAN setups

**Unreleased** guidance for the latest release: the `Host` allow-list and cross-site write checks guard against
browser attacks. They do not authenticate clients. When a proxy connects over loopback, BootUI trusts its clients
without asking for a token. Restrict access at the proxy or network boundary. For Tailscale, see
[direct access over a tailnet](#direct-access-over-a-tailnet).

**Unreleased change**: unlike the latest release, BootUI rejects the combination of `X-Forwarded-For`
and `X-Forwarded-Host` without a Tailscale identity, even from trusted proxies. For a non-Tailscale proxy,
preserve the original `Host`, omit `X-Forwarded-Host` and leave Tailscale access off.

If you front the application with a reverse proxy, use a custom Docker network, or otherwise reach BootUI from a
source other than the detected gateway, use `bootui.trusted-proxies`. It trusts additional source ranges in CIDR
notation while keeping the same Host and cross-site-write defenses. Pick the range that matches your Docker flavor:

```properties
# Linux Docker Engine: verify the actual gateway before trusting this one host
bootui.trusted-proxies=172.17.0.1/32
# Docker Desktop (macOS/Windows): if the observed gateway is 192.168.65.1
#bootui.trusted-proxies=192.168.65.1/32
# Accept the hostname you browse with (localhost is already a built-in loopback name)
bootui.allowed-hosts=localhost
```

Or as environment variables on the container:

```bash
docker run -p 127.0.0.1:8080:8080 \
  -e SPRING_PROFILES_ACTIVE=dev \
  -e BOOTUI_TRUSTED_PROXIES=172.17.0.1/32 \
  your-image
```

On Docker Desktop, use `-e BOOTUI_TRUSTED_PROXIES=192.168.65.1/32` instead when that is the observed gateway.

Scope `bootui.trusted-proxies` as narrowly as you can. Prefer the observed gateway's `/32` or `/128` over a whole
network, and keep it limited to trusted local sources. Check your own setup with
`docker network inspect bridge`, under `IPAM.Config.Gateway`, or read the source address from the BootUI rejection log
line. Reserve `bootui.allow-non-localhost=true` as a last resort.

### Persisting console state across image rebuilds

BootUI keeps two developer-local files under `.bootui/` in the application's working directory:

| File                            | Holds                                                           |
| ------------------------------- | --------------------------------------------------------------- |
| `application-bootui.properties` | Runtime overrides created from the Configuration panel.         |
| `boot-ui.yml`                   | Advisor rules and findings you dismissed, under `dismissedRules:` and `dismissedFindings:` nodes. |

Vulnerability triage decisions are saved separately in `bootui-vex.cdx.json` in the working directory (configurable
with `bootui.vulnerabilities.vex-file`), which `bootui.overrides-file` does not move.

Inside a container that directory belongs to the image, so a rebuild starts from a clean slate: toggles return to
their configured value and dismissed findings reappear. `bootui.overrides-file` fixes both at once, because BootUI
resolves `boot-ui.yml` in the same directory as the configured overrides file on all three stacks. Point it at a
mounted path:

```yaml
services:
  app:
    environment:
      SPRING_PROFILES_ACTIVE: dev
      BOOTUI_TRUST_CONTAINER_GATEWAY: AUTO
      BOOTUI_OVERRIDES_FILE: /var/bootui/application-bootui.properties
    volumes:
      - bootui-state:/var/bootui

volumes:
  bootui-state:
```

BootUI creates the directory if it does not exist. Both files now survive `docker compose up --build`.

::: warning Set it from the environment, not from `application.properties`
An `EnvironmentPostProcessor` reads the overrides file before your configuration files are loaded, while the console's
writes resolve the path later, from the bound properties. A `bootui.overrides-file` declared in
`application.properties` therefore moves where overrides are _written_ but not where they are _read at startup_, so
the values you saved are silently not applied. Use the environment variable or a `-D` system property, as shown above,
so both ends agree on one directory.
:::

A value you want to hold across every environment belongs in configuration rather than in a file the console rewrites.
`BOOTUI_MCP_ENABLED=ON` states that intent explicitly and is reapplied at every start, so the MCP Server panel's
toggle — which is in-memory only and is never written to either file — cannot quietly become the new default.

The volume is the right tool for what a developer discovers while using the console, dismissals above all.
Do not copy `.bootui/application-bootui.properties` or heap dumps into an image or commit them. Persisted application
overrides also apply when the Spring console is inactive, with a warning; review a mounted file before reusing it.
BootUI writes overrides owner-only and creates ignore rules on first write. Safety/bootstrap/management policy belongs
in host-owned configuration, not that file; see [runtime overrides](activation.md#runtime-overrides).

::: details Committing a baseline of accepted findings
Because `boot-ui.yml` is a small, stable file, a team can commit it next to the application configuration and copy it
into the image, so every rebuild starts from the same "these findings are known and accepted here" baseline:

```yaml
# .bootui/boot-ui.yml
dismissedRules:
  - RAPI-MAP-004
  - HIB-FETCH-001
dismissedFindings:
  - HIB-MAP-006 v1:unit=app|entity=com.acme.Order|member=customer
```

```dockerfile
COPY .bootui/boot-ui.yml /var/bootui/boot-ui.yml
```

Two things to know. Dismissing from the console rewrites the whole file, so a read-only mount makes the _Dismiss_
button fail. Either keep the directory writable, since a rebuild still restores the committed baseline, or set the
advisor panels read-only with `bootui.panels.<id>.read-only=true`, which disables the dismiss and restore controls.
Vulnerability dismissals are also keyed `<vulnerability id>::<group:artifact>` rather than by a bare rule id. See
[dismissing a vulnerability](../features/advisors.md#dismissing-a-vulnerability).

Any other top-level section in the file is preserved when BootUI rewrites it.
:::

## Direct access over a tailnet

**Unreleased** guidance for the latest release. On a live tailnet, connecting directly by IPv4 from a second
device showed the BootUI token prompt on Spring Boot MVC and Quarkus. Token sign-in, `Host` enforcement and
MagicDNS access remain **untested** in this setup.

Do not put `tailscale serve` or `tailscale funnel` in front of the latest release. Serve can make remote
clients look local to BootUI. Funnel can expose the console to the public internet. Direct binding uses
ordinary API authentication independently of the Tailscale Access switch. For proxy access, see
[BootUI over Tailscale Serve](tailscale.md). If you already use either, check
`tailscale serve status` and `tailscale funnel status` on the host. Stop any route to the application port
before enabling BootUI, even if the route was set up for another page in the app.

For a development machine, restrict the application port to your own devices with Tailscale grants or ACLs.
Binding changes the listener for the entire application, not just BootUI. Supply `bootui.authentication.token`
through the `BOOTUI_AUTHENTICATION_TOKEN` environment variable. Choose your framework and replace the placeholders
with the machine's Tailscale IPv4 address and full MagicDNS name in your development configuration.

::: tabs

@tab Spring Boot

```properties
server.address=<tailnet-ip>
bootui.allow-non-localhost=true
bootui.allowed-hosts=<node>.<tailnet>.ts.net,<tailnet-ip>
```

@tab Quarkus

```properties
quarkus.http.host=<tailnet-ip>
bootui.allow-non-localhost=true
bootui.allowed-hosts=<node>.<tailnet>.ts.net,<tailnet-ip>
```

:::

Connect directly from another device. Keep its address outside `bootui.trusted-proxies`. The console page
can load without a token, but `GET /bootui/api/panels` on the default API path should return `401` until you
[authenticate](../PROPERTIES.md#remote-api-authentication). If it returns data without credentials, stop sharing the port.

Tailscale encrypts traffic between devices, but plain HTTP does not give the browser a secure context or a
`Secure` session cookie. Use end-to-end HTTPS for those protections.
