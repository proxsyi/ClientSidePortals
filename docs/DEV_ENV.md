# Development environment

Keep local agent configuration and private project notes outside the published repository.

- Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3, Loom 1.19.7, Gradle Wrapper 9.8.2.
- Java 25; use the bundled IntelliJ JetBrains Runtime 25 for enhanced class redefinition on macOS. Use an OS/architecture-appropriate JBR on other machines.
- Local run mods: Sodium 0.9.4, Hotwire 0.9.7.3 beta, Hotwire MCP 1.0.0, Mod Menu 21.0.2, and its dependency Text Placeholder API 3.2.0+26.3. See `dev-mods.lock.json` for artifact provenance. They are not release dependencies.
- Rust/Cargo 1.94.0 available locally. `native/` is a dependency-free scaffold, currently not linked to Java.
- The per-project `run/` folder is isolated from personal gameplay. Use a disposable save. Keep `run/`, `.mcp.json`, and credentials out of Git. Player preferences belong only in the local run directory; do not copy saves, server lists, account data, pack assets, or other mods from a gameplay profile.

Example on macOS with IntelliJ installed, from the repository root:

```bash
export JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew --console=plain build
cargo test --manifest-path native/Cargo.toml
./gradlew --console=plain -PportalEnhancedReload runClient
```

Leave the dev client running while editing Java. In another terminal, use the same JAVA_HOME and run `./gradlew --console=plain classes clientClasses`. Open the Hotwire menu with its configured key or `/hotwire` to see applied builds and diagnostics. Native libraries are not assumed to hot-reload.

## Agent handoff

Read the project’s development rules, inspect the working tree, and reuse the current dev client if healthy. Hotwire MCP provides authenticated Streamable HTTP on loopback while the client runs. Read the current port and bearer token locally from `run/config/hotwire-mcp.json` without printing them. Keep the ignored project-root `.mcp.json` set to `{"mcpServers":{}}` to prevent Hotwire from auto-registering with an agent. Create this placeholder before the first launch if it is missing; preserve any unrelated server entries. Do not register a client by default. On an explicitly approved agent handoff, verify the receiving client supports the transport and follow its project-scoped connection procedure. Never put secrets in agent memory, chat, source control, or Notion.

First meaningful check: launch an isolated world, confirm the scaffold appears in the client log, and verify a benign code change reloads in place. The baseline is not proof of portal behavior.

Verified locally: Gradle build passed; Fabric 26.3 launched with the scaffold, Sodium, and Hotwire; the loopback MCP returned its tool list and reported the new client build active without a restart. The Rust scaffold compiled (no tests implemented). No portal-world validation or native bridge has been performed.
