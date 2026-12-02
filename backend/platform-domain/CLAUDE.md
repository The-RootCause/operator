# CLAUDE.md — platform-domain

Framework-free core domain types: `Agent`, `Tool`, `FunctionDefinition`, `KnowledgeBase`, `ModelConfig`,
`GitRef`, `SubagentEdge`, `EnvironmentScope`, plus the enums
(`Provider`, `ToolKind`, `SyncStatus`). See [backend/CLAUDE.md](../CLAUDE.md)'s module graph — this
is the module every other backend module depends on, directly or transitively.

## Dependency rules

No Spring, no JPA, no HTTP, no persistence framework — the only dependency is
`jackson-databind`, needed because several records carry a raw `JsonNode` field (`Tool.jsonSchema`/
`implementationBinding`, `ModelConfig.params()`) rather than a fully-typed shape. Keep it that way:
because every other module depends on `platform-domain`, any framework choice added here cascades
into all of them, defeating the point of having a framework-free core.

## Conventions

- Every type is a plain `record` — no behavior, no builders, no Lombok. If a type needs derived
  logic, put it in `platform-application`, not here.
- `Provider` (`Provider.java`) enumerates `OPENAI`, `ANTHROPIC`, `AZURE_OPENAI`, `BEDROCK`,
  `OLLAMA`, `OPENAI_COMPATIBLE` — see its javadoc for the `OLLAMA` vs `OPENAI_COMPATIBLE`
  distinction (same OpenAI-compatible `/v1` wire protocol; `OLLAMA` has a default local `baseUrl`,
  `OPENAI_COMPATIBLE` always requires an explicit one). `platform-langchain4j`'s
  `ChatModelFactoryImpl` is the single place that maps this enum to a concrete chat model — check
  there, not here, for actual provider implementation status.
- `Tool` (`Tool.java`) has no `name` field — only `slug`, `description`, `kind`, `jsonSchema`,
  `implementationBinding`. This is the source of that fact referenced in the root/backend
  CLAUDE.md's gotcha list; any new code assuming a display name exists is wrong at the type level,
  not just by convention.
- `ToolKind` (`ToolKind.java`) now has five values: `HTTP`, `MCP_SERVER`, `JAVA_BEAN`,
  `LANGCHAIN4J_BUILTIN`, and `JAVASCRIPT` (added for the sandboxed-JS tool kind — see
  `platform-langchain4j/CLAUDE.md`'s "Variable system" section for the full design: the
  `{"code": "<js source>"}` binding shape, the GraalVM Polyglot sandbox, and the shared
  `input`/`state`/`vars` variable-resolution system both `HTTP` and `JAVASCRIPT` tools read from).
