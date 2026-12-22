---
description: Trace an unexpected Spring Boot property to the source that supplied it. Reproduce a port override and distinguish Spring configuration from Docker port forwarding.
---

# Why is Spring Boot ignoring my application properties?

Your `application.properties` says `server.port=8080`, but the server starts on 9090. Before editing another
file, check what the running process received. In a normal Spring Boot launch, command-line arguments take
precedence over environment variables, which in turn take precedence over application configuration files.
If you've used BootUI to save [runtime overrides](../setup/activation.md#runtime-overrides), check those
first: on Spring they take priority even over command-line arguments.

## Reproduce a three-way conflict

Stop any previous sample. This variation of the [Spring MVC sample](../TRY-SAMPLE-APP.md) supplies the same
property three ways: the packaged file says `8080`, the environment says `8085` and the argument says `9090`.

```bash
docker run --rm -p 127.0.0.1:9090:9090 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO -e SERVER_PORT=8085 \
  jdubois/bootui-sample-app --server.port=9090
```

Open [BootUI on port 9090](http://localhost:9090/bootui). Docker's `-p` only forwards a host port to a
container port. It doesn't configure the embedded web server. If you publish `9090:8080` instead, the browser
would reach port 8080 inside the container, where this process isn't listening.

## Find the source that won

Open **Configuration**, note the active profiles and search for `server.port`. Look for the command-line
source and the value `9090`. `SERVER_PORT` is Spring's environment-variable spelling of the same key.
If both spellings appear, don't assume the first search result wins. Check the server's startup message too.

![Configuration in the default sample before adding the port overrides](../images/bootui-configuration.webp)

When the source is a file, check **Profile Diff**. A value in `application-dev.properties` can override
`application.properties` when `dev` is active. A profile comparison alone can't tell you whether an IDE launch
argument supersedes both. For credentials, inspect only the source and keep the value masked.

## Remove the override, not the default

Stop the container. If the environment is meant to own the setting, remove the argument and publish the new port:

```bash
docker run --rm -p 127.0.0.1:8085:8085 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO -e SERVER_PORT=8085 \
  jdubois/bootui-sample-app
```

Check [port 8085](http://localhost:8085/bootui) and confirm `SERVER_PORT` comes from the environment.
The `server.port` row from the packaged file can still say `8080`: the two spellings are listed separately.
Use `local.server.port` to confirm what actually bound. Stop the container and run the
[unmodified sample](README.md#run-the-examples) to get back to 8080.

If the effective value is right but behavior is still wrong, check the bean that consumes it. A server port is
bound at startup; changing a property after the server has started doesn't move its listener. For less common
sources, see Spring Boot's [property source order](https://docs.spring.io/spring-boot/reference/features/external-config.html).
