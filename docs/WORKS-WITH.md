# The BootUI family

[Dr JSkill](https://www.julien-dubois.com/dr-jskill/) generates a Spring Boot application. BootUI provides a local
developer console for Spring Boot and Quarkus. Both projects are by [Julien Dubois](https://www.julien-dubois.com).

## How they work together

1. Use Dr JSkill to generate the project layout, build files, and dependencies for your Spring Boot app.
2. [Add the BootUI starter](SETUP.md) and run the app with the `dev` or `local` profile.
3. Open `/bootui/` on the running app to inspect its health, startup time, and configuration.

## Where BootUI fits

BootUI runs inside the application, so you can inspect live metrics and run advisor scans against the code you just
started. You can also [add BootUI to an existing project](SETUP.md) without using Dr JSkill.

## Learn more

- [AI agents](AI-AGENTS.md) — connect Copilot, Claude Code, or any MCP client to BootUI, or install the Claude Code
  plugin.
- [Features](features/README.md) — the full list of BootUI panels and what each one shows.
