# CLAUDE.md — platform-langchain4j

LangChain4j integration layer: assembles an `Agent`'s Postgres-cached spec into a live `AiServices`
instance per chat turn. See [backend/CLAUDE.md](../CLAUDE.md)'s dedicated "LangChain4j" section for
the high-level narrative (version pin, why the starter/`langchain4j-agentic` module weren't
adopted, streaming-cancellation status) — this file goes one level deeper into the actual package
layout for anyone editing inside this module.

## Dependency rules

Depends only on `platform-domain` (see the `implementation(project(":platform-domain"))` comment in
this module's `build.gradle.kts`) — deliberately, so it stays swappable/testable behind
`platform-application`'s `AgentExecutionPort` rather than reaching into persistence itself.

## Package layout

- **`assembly/`** — the core wiring: `AgentAssembler`/`AgentAssemblerImpl` (builds the per-turn
  `AiServices`), `ChatModelFactory`/`ChatModelFactoryImpl` (provider → concrete chat model — see its
  javadoc for the full per-`Provider` rationale: `OPENAI`/`OLLAMA`/`OPENAI_COMPATIBLE`/`AZURE_OPENAI`
  now share one `OpenAiChatModel`-based path, `ANTHROPIC` stays separate, and `BEDROCK` is now real
  too via `langchain4j-bedrock`, its own genuinely-separate AWS SigV4 path), `EmbeddingModelFactory`/
  `EmbeddingModelFactoryImpl` (same OPENAI-compatible unification, one level down, for embeddings),
  `ToolSpecFactory`/`ToolSpecFactoryImpl`, and the four tool executors —
  `HttpToolExecutor`, `JavaBeanToolExecutor`, `McpToolExecutor`, `JsSandboxToolExecutor` — plus
  `ToolExecutionErrors` (`.sanitize(...)`, used by all four: never let a caught exception's raw
  `getMessage()` reach the model). `HttpToolExecutor`/`JsSandboxToolExecutor` additionally
  implement `TestableToolExecutor` (`runForTest`, returning the rich `ToolTestOutcome` — success/
  output/console logs/error — that `ToolExecutor.execute` collapses down to a single sanitized
  `String`); `ToolExecutorTestSupport` is the one public seam a caller outside this package (namely
  `platform-application`'s `ToolTestRunService`) uses to construct one directly from a draft,
  never-persisted `Tool`, bypassing `ToolSpecFactory`/`ToolAccessGuard` (which assume a real,
  granted tool).
- **`variables/`** — the variable-resolution system shared by `HttpToolExecutor` and
  `JsSandboxToolExecutor` (see "Variable system" below): `ToolVariablesPort` (the port this module
  defines and `platform-application`'s `ToolVariablesPortImpl` implements against Postgres) and
  `VariableResolver` (the pure `{{...}}` mustache-style template engine `HttpToolExecutor` uses —
  public entry point over the package-private `TemplateParser`/`TemplateAst`/`TemplateRenderer`/
  `TemplateValidator`;
  `JsSandboxToolExecutor` doesn't need it — see that class's javadoc for why).
- **`guard/`** — `ToolAccessGuard` + `ToolAccessContext`: ACL gating for which tools/subagents a
  given assembly is allowed to expose.
- **`guardrail/`** — `SecretLeakageOutputGuardrail`: redacts credential-shaped substrings from the
  final model response. Reply checks (`runtime.guardrails`, docs/reply-guardrails.md):
  `ReplyCheckOutputGuardrail` (per assembly; `MechanicalReplyChecker`, `LanguageHeuristic`,
  `GroundingChecker`, `RepromptCaller`), `GuardrailVerifierModelResolver` (port, implemented in
  platform-application) and `DraftSafeTokenStream` (wraps every assembled assistant's stream so only
  approved text is streamed — never the buffered draft LangChain4j replays).
- **`observability/`** — OpenTelemetry spans with OpenInference attributes (`OpenInferenceAttributes`
  = key names, `OpenInferenceSpans` = the writer that honours `capture-content`, `OpenInferenceTracing`
  = static tracer holder for per-request objects): `TracingChatModelListener` (`LLM` spans, wired into
  every chat model `ChatModelFactoryImpl` builds), three `AgentInvocation*Listener`s
  (`Started`/`Completed`/`Error` → `AGENT` spans, registered on every assembled `AiServices`),
  `ToolSpanDecorator` (`AgentAssemblerImpl` wraps every tool executor — granted, `delegate_to_*`,
  built-ins — in a `TOOL` span covering the real execution; while it runs the span is on the
  conversation's registry stack so a delegated child's `AGENT` nests under it),
  `TracingContentRetriever` (`RETRIEVER`, wraps each KB retriever), `TracingEmbeddingModel`
  (`EMBEDDING`, only inside a traced retrieval) and the `RERANKER` span in
  `integration/RerankingContentRetriever`; `AgentInvocationSpanRegistry` (explicit parenting across
  LangChain4j's thread hops — never rely on ambient context), `ToolSecretParamRegistry` (masks
  SECRET-bound args in TOOL spans) and `OpenTelemetryConfig` (the SDK + `Tracer`). `observability/export/`
  holds the vendor-neutral OTLP export: `ObservabilityProperties` (`platform.observability.*`),
  `ObservabilityPreset`s, `OtlpExporterFactory`, `PlatformSpanProcessor` (copies
  `platform.project_id`/`platform.environment_id`/`session.id`/`user.id` from parent to child, fans
  out to one `BatchSpanProcessor` per global exporter + the router), `ProjectDestinationRouter`
  (per-project destinations via the `ProjectObservabilityPort` that `platform-application`
  implements; cached, rebuilt on `invalidate`), `PlatformSampler` (drops everything when nothing would
  receive it), `SanitizingSpanExporter` (export-time secret redaction of every string attribute /
  event / status, content stripping, per-destination resource overlay) and `TestSpans` ("Send test
  span"). Config contract: SETUP.md "Observability (OpenTelemetry / OpenInference)".
- **`retrieval/`** — `RetrievalAugmentorFactory`/`Impl` (query compression + multi-KB
  routing/fusion) and `KnowledgeRetrieverFactory`/`Impl`, wired in only when an agent has linked
  knowledge bases. The per-KB pipeline (docs/retrieval.md): `RelevanceScoringRetriever` (normalise +
  `minRelevance`), `HybridContentRetriever` + `ReciprocalRankFusion` (hybrid, keyword side from
  `KeywordSearch` = `integration/PgFullTextSearch`), re-ranking, `RetrievalStatsRetriever` (score
  distribution + `retrieval.weak_hit` on the RETRIEVER span); `RetrievalRelevance` holds the
  normalisation and metadata keys. `LlmListwiseScoringModel` (LLM re-ranker) and
  `ContextualQueryTransformer` (query rewrite) both fail open. `integration/RerankResponseParser`
  reads platform/Cohere/Jina/TEI re-rank responses for the custom endpoint.
- **`tool/`** — `DelegatingSubagentTool`. Note it lives here, not in `assembly/` alongside the
  other tool executors, despite being tool-executor-shaped. It follows the same never-leak-the-raw-
  exception principle as `ToolExecutionErrors.sanitize(...)` for a failed delegated child-agent call
  (assembling or running the child), but doesn't call that helper directly — it's package-private to
  `assembly/` — so it logs via its own `Logger` and returns a generic `"Error: delegation to
  subagent '<slug>' failed."` message instead (see `tool/DelegatingSubagentToolTest.java` for the
  sanitization regression coverage).
- **`cache/`** — opt-in prompt caching ([docs/prompt-caching.md](../../docs/prompt-caching.md)):
  `PromptCacheConfig` (reads `params.promptCache`, per-provider mode), `PromptCacheRequestRewriter`
  (pure JSON body rewrite: Anthropic TTL + automatic `cache_control`; OpenAI-compatible content-block
  breakpoints), `PromptCacheHttpClientBuilder` (wraps LangChain4j's default HTTP client, installed by
  `ChatModelFactoryImpl` only when caching is on) and `PromptCacheUsage` (cache read/write tokens
  from Anthropic/OpenAI/Bedrock usage → OpenInference `llm.token_count.prompt_details.*` and the
  `LLM_CALL` trace output).
- **`memory/`** — `SystemFirstChatMemory`: a `ChatMemory` view that returns system messages first
  (AiServices adds the system prompt after the loaded history, which put it third from turn 2).
  `AgentAssemblerImpl` uses it only when the model has prompt caching on.
- **`util/`** — `JsonNodes`, small `JsonNode` field-extraction helpers used across `assembly/` and
  `observability/`.

## Conventions

- `ExecutionContext` (top-level, not in a subpackage) is the per-turn context object threaded
  through assembly, tool execution, and observability listeners — check its fields before adding a
  new one anywhere else if you need turn-scoped state. Also now carries `callerInputs`
  (`Map<String, JsonNode>`, the turn's raw text bucket — see "Per-grant parameter bindings" below)
  — seeded at the root via the `ExecutionContext(Map<String, JsonNode>)` constructor and carried to
  a child via `withChild(childAgentId, callerInputs)`.
- `ToolAccessContext` (in `guard/`) now also carries `conversationId` (nullable) — added so
  `ToolSpecFactoryImpl.executorFor` can build an `HttpToolExecutor`/`JsSandboxToolExecutor` that
  resolves/persists the `state` variable namespace against the right `conversation_state` rows.
  `AssemblyRequest` (in `assembly/`) carries the same `conversationId` field one level up, set by
  `TurnContextAssembler.buildAssemblyRequest` (`platform-application` `chat/`) from the real `conversations.id` — including for a
  delegated subagent turn, which shares the parent's conversation id (just with a fresh in-memory
  `ChatMemory`, per that method's existing javadoc) so a JS tool a subagent calls still reads/writes
  the same conversation's state. Also now carries `paramBindingsByToolId`/`callerInputs` (see
  "Per-grant parameter bindings" below) — both default to an empty map for any pre-existing caller
  that builds one without them.

## Variable system (`input`/`state`/`vars`, plus read-only `system`)

`system.*` (docs/system-variables.md) is a fourth, read-only, computed namespace:
`ToolVariablesPort.loadSystemVariables(conversationId, environmentId)` (default: empty object) is
called fresh per message (`AgentAssemblerImpl`: instructions, `descriptionOverride`,
`triggerGuidance` via the 5-arg `ToolSpecFactory.specificationFor`), per tool call
(`HttpToolExecutor` templates, `JsSandboxToolExecutor`'s deep-frozen `system` global,
`ToolParamBindingResolver`'s `{"source": "SYSTEM", "key", "fallback"?}`) and per delegation
(`DelegatingSubagentTool` conditions). `VariableResolver.render/renderJson` have 5-arg overloads
taking `system`; the 4-arg forms resolve `{{system.*}}` as missing. `JsState.set` rejects the
reserved `__clock_*` keys.


Three variable sources, all readable from both `HTTP` and `JAVASCRIPT` tools:

- **`input`** — the model-provided tool-call arguments for this call. No storage/port needed —
  it's just `ToolExecutionRequest.arguments()`, parsed.
- **`state`** — conversation-scoped, mutable, stored in Postgres' `conversation_state` table
  (`conversation_id`, `key`, `value jsonb`, `updated_at`, PK on `(conversation_id, key)`). Read-only
  from `HTTP` tools (`{{state.foo}}`); a `JAVASCRIPT` tool can also write via its sandboxed
  `state.set(key, value)` global — writes are staged in-memory during execution
  (`JsSandboxToolExecutor.JsState`) and only persisted (via `ToolVariablesPort.saveConversationState`)
  after the call completes successfully, never from inside the sandbox itself. A separate,
  environment-scoped **declarative registry** for this namespace now exists too —
  `state_variable_declarations` (`id`, `environment_id`, `key`, `type`, `description`,
  `default_value jsonb`), CRUD at `/api/v1/environments/{envId}/state-variables`
  (`platform-api`'s `StateVariableController` → `platform-application`'s
  `StateVariableService`) — the thing `vars`/`environment_variables` and a tool's own JSON
  Schema (`input`) already had and `state` didn't. It is **not** an alternate source this module's
  executors read from: `HttpToolExecutor`/`JsSandboxToolExecutor` still only ever resolve `state`
  from live `conversation_state` rows via `ToolVariablesPort`, exactly as before. The registry's
  only executable effect is at conversation creation — `ChatExecutionService.startConversation`
  seeds a brand-new conversation's `conversation_state` rows from each declaration's
  `default_value`, overlaid with a caller-supplied initial `state` from the start request or
  Voiceflow `state.variables` (once, at creation only, so it never overwrites state a running
  conversation already set for itself; later API writes go through `PATCH
  /api/v1/conversations/{id}/state` — see `backend/CLAUDE.md` "Initial conversation state") — plus it's what backs the frontend's declared-state-variables table and
  the "state" source picker for per-grant param bindings below.
- **`vars`** — environment-scoped, human-managed, read-only from a tool's perspective. Stored in
  Postgres' `environment_variables` table (`id`, `environment_id`, `key`, `value`, `is_secret`,
  `created_at`, `updated_at`, unique `(environment_id, key)`) — CRUD via
  `platform-api`'s `EnvironmentVariableController` (`/api/v1/environments/{envId}/variables`) and
  `platform-application`'s `EnvironmentVariableService`. `is_secret` rows are encrypted at rest
  (AES-256-GCM, `platform-application`'s `AesGcmCipher` — the same cipher/secret
  `ApiKeyService` uses for `api_keys.encrypted_value`, extracted out into its own class specifically
  so both tables share it — base64-encoded to fit `environment_variables.value`'s `text` column) and
  never returned in plaintext by the CRUD API (`EnvironmentVariableSummary.value` is `null` for
  `is_secret = true` rows); the resolver used inside tool execution
  (`EnvironmentVariableService.resolveDecryptedValues`, called by `ToolVariablesPortImpl`) gets
  the real decrypted value.

`ToolVariablesPort` (this module) is the seam: `HttpToolExecutor`/`JsSandboxToolExecutor` call
`loadEnvironmentVariables(tool.environmentId())`/`loadConversationState(conversationId)` at the
start of each call and `saveConversationState(...)` after a `JAVASCRIPT` tool's successful
execution — this module never touches Postgres itself, so `platform-application`'s
`ToolVariablesPortImpl` implements the port against `EnvironmentVariableService`/
`ConversationStateRepository` (the same define-here/implement-in-platform-application inversion
already used for `platform-syncintegration`'s and `platform-github-sync`'s ports).

`{{...}}` templating (`VariableResolver.render`/`renderJson`) is used only by `HttpToolExecutor` —
for `url`, each `headers` value, and (for `POST`/`PUT`/`PATCH`) an optional `body` template — since
a `JAVASCRIPT` tool gets `input`/`state`/`vars` injected as real JS objects/globals instead (native
`input.foo` access, no string templating). Only the underlying data *loading* (`ToolVariablesPort`)
is actually shared between the two executors, which is what avoids duplicating the resolution
logic.

## Per-grant parameter bindings (`agent_tool_grants.constraints.paramBindings`)

A *grant* (`agent_tool_grants` row — see `platform-application`'s `AgentToolGrantService`,
which owns the read/write REST-facing side of this) can override individual tool-call parameters
at execution time, independent of the three-source `input`/`state`/`vars` system above. This is
grant-scoped (per agent-tool pair), not tool-scoped: the same tool granted to two different agents
can have completely different bindings. Shape, inside a grant's `constraints` JSONB — this is the
**canonical shape shared with a tool-level default binding**: `Tool` itself now carries its own
git-backed `paramBindings` field (a sibling to `jsonSchema`, same shape minus the grant-only
`CALLER` source — see `Tool`'s javadoc in `platform-domain`), and `variables/ToolParamBindingResolver`
(below) is the shared engine that merges the two layers. See "Tool-level default bindings and
`ToolParamBindingResolver`" further down for the full merge/resolution/schema-hiding story — the
paragraphs immediately below describe the grant layer alone.

```json
{
  "descriptionOverride": "Look up an invoice by id.",
  "paramBindings": {
    "invoiceId": { "source": "STATE", "stateKey": "lastInvoiceId", "fallback": "INV-UNKNOWN" },
    "region":    { "source": "GLOBAL", "varKey": "defaultRegion" },
    "apiKey":    { "source": "SECRET", "varKey": "upstreamApiKey" },
    "notes":     { "source": "CALLER", "key": "message" },
    "amount":    { "source": "AGENT" }
  }
}
```

`source` is uppercase on the wire (`AGENT`/`STATE`/`GLOBAL`/`SECRET`/`CALLER`) — matched
case-insensitively by `ParamBindingToolExecutor`, but always write/expect uppercase. Each source
has its own lookup-key field name — they are **not** interchangeable:

- **`AGENT`** (or missing/unrecognized `source`) — no-op; the LLM's own generated argument for that
  parameter is used unchanged. This is the whole system's default — every parameter with no binding
  entry behaves exactly as it did before this feature existed.
- **`STATE`** — reads its lookup key from **`stateKey`**, resolved from
  `ToolVariablesPort.loadConversationState(conversationId)` — the same `conversation_state` rows
  the `{{state.*}}` namespace already reads. Uniquely three-tiered: bound state value (if the key is
  set) → the binding's own **`fallback`** literal (a raw JSON value, used as-is if the state key is
  unset — no `ToolVariablesPort` involvement) → the LLM's own argument, in that order. `fallback` is
  optional; omitting it collapses this to a two-tier state-value-or-LLM-value check.
- **`GLOBAL`** — reads its lookup key from **`varKey`**, resolved from
  `ToolVariablesPort.loadEnvironmentVariables(tool.environmentId())` — the same `environment_variables`
  rows the `{{vars.*}}` namespace already reads.
- **`SECRET`** — reads its lookup key from **`varKey`**, same map/lookup mechanism as `GLOBAL`
  (`ToolVariablesPort.loadEnvironmentVariables`, which already returns `is_secret = true` rows
  decrypted to real plaintext — see that port's own javadoc). Not a different resolution path, just
  a semantically distinct label for "this `varKey` is expected to be a secret row" so a
  grant-editing UI can render/validate it differently (e.g. mask it) without the resolver itself
  needing to know or care.
- **`CALLER`** — reads its lookup key from **`key`** (this field name is *not* renamed to
  `stateKey`/`varKey` — `CALLER` is a grant-override-layer-only concept the shared canonical shape
  doesn't otherwise define a field for), resolved from `ExecutionContext.callerInputs()`.
  **Deliberately narrow, not a general caller-input API**: there is no structured "caller supplied
  these named values" concept elsewhere in this codebase (the wire contract is free-text —
  `ChatExecutionService.streamTurn`'s raw `userMessage` string for a top-level turn,
  `DelegatingSubagentTool`'s parsed `task` string for a delegated turn). Rather than inventing a new
  API surface, the turn's own raw text is threaded through as a small named bucket: a **top-level
  turn** seeds `callerInputs = {"message": <the userMessage text>}` (`HopLoopRunner` behind `ChatExecutionService
  .streamTurn`, via the `ExecutionContext(Map<String, JsonNode>)` constructor); a **delegated turn**
  seeds `callerInputs = {"task": <the RAW task text handed to this child>}` (`DelegatingSubagentTool
  .execute`, via `ExecutionContext.withChild(childAgentId, callerInputs)` — the *raw* task, parsed
  before `exitCondition` is appended, since exitCondition is `DelegatingSubagentTool`'s own injected
  instruction text, not the caller's content). So `source: "CALLER", key: "message"` only ever
  works on a top-level call, and `key: "task"` only ever works on a delegated call — there is no
  other named bucket a binding can reach into today. `ExecutionContext` carries `callerInputs`
  end-to-end (root context → `AssemblyRequest.executionContext()` → `ToolAccessContext.callerInputs()`
  → `ParamBindingToolExecutor`).

Resolution is **override-when-available, not blank-out-otherwise**: if the resolved value is
null/missing (no such state/global/secret key set and, for `STATE`, no `fallback` either, or the
named caller bucket doesn't apply to this call type), the LLM's own argument (or its absence) is
left untouched rather than being cleared.

**Where this sits in the executor chain**: `ToolSpecFactoryImpl.executorFor` builds the tool-kind
delegate (`HttpToolExecutor`/`JsSandboxToolExecutor`/`McpToolExecutor`/`JavaBeanToolExecutor`) as
before, then — only when the grant's `paramBindings` is non-empty — wraps it in a
`ParamBindingToolExecutor`, and only then hands the result to `ToolAccessGuard.wrap(...)`. Call
order for a bound tool: `ToolAccessGuard` (re-checks the grant still exists) → `ParamBindingToolExecutor`
(rewrites bound argument values in the request) → the tool-kind-specific delegate (actually executes
the call). `ParamBindingToolExecutor` rebuilds the `ToolExecutionRequest` via `request.toBuilder()
.arguments(...)`, so the delegate below it never knows a binding was applied.

**Secret redaction (outermost, every tool kind)**: `executorFor` always wraps the chain in
`SecretRedactingToolExecutor` (just inside `ToolAccessGuard`), which runs
`variables/SecretRedactor.forToolCall(...)` over the returned string (and a thrown exception's
message). It covers every `is_secret` env var (`ToolVariablesPort.loadSecretEnvironmentVariables`)
plus the var behind every `SECRET` binding, in raw/JSON-escaped/URL-encoded/base64 forms, including
a secret embedded in a larger base64 blob such as Basic auth. Replacement is
`[secret:<VAR_KEY>]`. That one string feeds the model, `tool_call.end` SSE, tool-call history, the
timeline and the exported TOOL span, so this is the single redaction point. `ToolTestRunService`
applies the same redactor to output, console logs and error. Not covered: server-side log lines and
values a `responseMapping` deliberately copies into `state`.

**HTTP GET/DELETE query params**: only arguments that the `url`/`headers` templates don't already
reference (`VariableResolver.referencedInputKeys`) are appended. So `/orders/{{input.orderId}}`
no longer also sends `?orderId=...`.

A grant's `descriptionOverride` is a separate, model-facing-only concern (never touches execution):
`AgentAssemblerImpl.addGrantedTools` rebuilds the tool's `ToolSpecification` (via `.toBuilder()
.description(...)`) when a non-blank override is present, before the spec is exposed to the model —
same name/parameters, just a different description string.

## Tool-level default bindings and `ToolParamBindingResolver`

`Tool.paramBindings` (`platform-domain`, a `JsonNode` sibling field to `jsonSchema` — see that
record's javadoc) is a tool's own git-backed *default* bindings, in the exact same per-parameter
shape as a grant's `constraints.paramBindings` above (`{"source": "AGENT"|"STATE"|"GLOBAL"|"SECRET",
"stateKey"|"varKey": "...", "fallback": ...}`) — minus `CALLER`, which only makes sense at the
grant layer (it resolves against a specific invocation's `ExecutionContext.callerInputs()`, a
concept a tool's own definition has no business referencing). `Tool.triggerGuidance` is a sibling
natural-language field ("when should the model use this tool") — see its own doc comment and
"Tool kinds" below for where it's surfaced.

**`variables/ToolParamBindingResolver`** (final class, static methods only, styled like
`VariableResolver` in the same package) is the shared engine both the schema-hiding side and the
argument-rewriting side call into, so the two layers are always merged identically instead of two
independently-maintained merge implementations drifting apart:

- **`merge(toolDefaultBindings, grantOverrideBindings)`** — per parameter name, the grant wins
  whenever both layers set the same name; a name set at only one layer passes through unchanged.
  Either argument may be `null`/non-object/empty; always returns a fresh, non-null `ObjectNode`.
- **`nonAgentParamNames(paramBindings)`** — names of every parameter whose *effective* source isn't
  `AGENT` (missing/blank/`"agent"` all count as `AGENT`, case-insensitively) — the parameters that
  must never be offered to the model as a fillable property. Callers pass this the *merged* map from
  `merge(...)`, never a single layer alone, so a grant that binds a parameter the tool itself leaves
  as `AGENT` (or doesn't mention) still gets hidden.
- **`secretParamNames(paramBindings)`** — names whose source is `SECRET` specifically, used to
  redact a resolved value from a trace/log/test-run response (`ToolTestRunService`) even though
  `SECRET` resolves identically to `GLOBAL` — purely a label distinguishing which resolved values
  need redaction, not a different lookup path.
- **`rewriteArguments(paramBindings, args, variablesPort, environmentId, conversationId,
  callerInputs)`** — the actual argument-rewriting logic `ParamBindingToolExecutor.execute` and
  `ToolTestRunService.run` both call (extracted out of `ParamBindingToolExecutor`, which used to
  inline this switch itself — see git history) — same per-source resolution/override-when-available
  semantics documented above for the grant layer, applied to whatever merged map the caller passes
  in.

**Where merging actually happens** (two call sites, same `merge(...)` call, kept in sync
deliberately):

- **Schema hiding** — `ToolSpecFactoryImpl.specificationFor(Tool tool, JsonNode
  grantParamBindings)` (the tool-only `specificationFor(Tool tool)` overload is equivalent to
  passing `null`) merges `tool.paramBindings()` with the grant's own bindings, then hides every
  `nonAgentParamNames(...)` property from the `JsonObjectSchema` via `withoutProperties`.
  `AgentAssemblerImpl.addGrantedTools` is the one real caller that has a grant in scope, and always
  passes the grant's `constraints.paramBindings` through — so a parameter the *grant* newly binds to
  `STATE`/`GLOBAL`/`SECRET` is hidden from the model even when the tool's own default leaves it (or
  doesn't mention it) as `AGENT`. `descriptionWithTriggerGuidance` (same class) folds
  `Tool.triggerGuidance` into the description at the same point, mirroring how
  `DelegatingSubagentTool.specification()` folds `SubagentEdge.entryCondition` into a delegation
  tool's description — same "append, never replace" pattern, different field.
- **Argument rewriting** — `ToolSpecFactoryImpl.executorFor` merges `tool.paramBindings()` with
  `accessContext.paramBindingsByToolId().get(tool.id())` (the grant's bindings) and, only when the
  merged result is non-empty, wraps the tool-kind delegate in a `ParamBindingToolExecutor` carrying
  the already-merged map — so by the time that class's `execute` runs, there is exactly one binding
  layer left to resolve, not two to reconcile (see that class's own javadoc).

A draft, never-persisted test-run tool (`ToolTestRunService`) has no `tool.id()`/grant to merge
against — it calls `ToolParamBindingResolver.rewriteArguments` directly against the draft's own
`paramBindings` alone, and redacts any `SECRET`-sourced resolved value out of the test-run response
before returning it (real plaintext is used for the actual outbound call, just never echoed back to
the caller).

## Tool kinds — binding shapes

- **`HTTP`** — `implementationBinding`:
  ```json
  {
    "url": "https://api.example.com/items/{{input.id}}",
    "method": "POST",
    "headers": { "Authorization": "Bearer {{vars.apiKey}}", "X-Session": "{{state.sessionId}}" },
    "bodyType": "JSON",
    "body": { "name": "{{input.name}}", "count": 3 }
  }
  ```
  `method` is one of `GET`/`POST`/`PUT`/`PATCH`/`DELETE` (default `GET`). `headers`/`bodyType`/`body`
  are all optional. `bodyType` is one of `JSON` (default) / `FORM_URLENCODED` / `RAW` / `NONE` —
  wire values matching frontend-next's `HttpBodyType` exactly (`src/types/platform.ts`), only
  consulted for a body-carrying method:
  - `JSON` — `body` is a JSON template whose string leaves are `{{...}}`-resolved via
    `VariableResolver#renderJson` and sent as a JSON object; when `body` is absent, the raw LLM
    arguments are sent verbatim as JSON (the original, pre-`bodyType` behavior, unchanged). A `body`
    leaf whose entire text is exactly one placeholder preserves the resolved value's real JSON type
    (e.g. a number stays a number) rather than stringifying it.
  - `FORM_URLENCODED` — `body` (an object template, each value `{{...}}`-resolved as a plain string
    via `VariableResolver#render`, never as JSON — a form field has no type system) — or, when
    absent, the raw LLM arguments — is encoded as `application/x-www-form-urlencoded`
    `key=value&...` pairs (`HttpToolExecutor.encodeForm`).
  - `RAW` — `body` is a single string template (`{{...}}`-resolved as plain text, not JSON) sent
    verbatim — the shape for XML (or any other non-JSON/non-form) payload. Default `Content-Type` is
    `bodyContentType` when set, else `text/plain`, unless `headers` sets its own explicitly.
  - `NONE` — no body is sent at all, even for a body-carrying method (a deliberate carve-out from
    the `JSON`-default's raw-arguments fallback, for a call that genuinely takes none).

  Default `Content-Type` (when `headers` doesn't set one explicitly, case-insensitively) is
  `application/json` for `JSON`, `application/x-www-form-urlencoded` for `FORM_URLENCODED`,
  `bodyContentType` (or `text/plain`) for `RAW`; not set at all for `NONE`.
- **`JAVASCRIPT`** — `implementationBinding`: `{"code": "<js source>"}`. Executed in a GraalVM
  Polyglot `Context` (`org.graalvm.polyglot:polyglot` + `:js-community`, pinned in
  `gradle/libs.versions.toml` as `graalvmPolyglot`) locked down per `JsSandboxToolExecutor`'s class
  javadoc: `allowHostAccess` restricted to only `@HostAccess.Export`-annotated methods on the
  specific `console`/`state` objects injected (plus read-only `Map`/`List`/array element access),
  `allowHostClassLookup(name -> false)` (blocks `Java.type(...)` outright), `allowIO`/
  `allowNativeAccess`/`allowCreateThread`/`allowCreateProcess`/`allowEnvironmentAccess` all denied.
  A daemon watchdog thread force-closes the `Context` (`Context.close(true)`, GraalVM's own
  documented cancellation pattern) after a 5s default timeout.
  **Calling convention**: the script runs with `input`/`state`/`vars`/`console` globals already
  bound; if it defines a top-level `function main(input, state, vars) { ... }`, that function is
  called and its return value is the result — otherwise, the script's own completion value (JS's
  normal last-expression-evaluated semantics) is the result. Either shape may reference the globals
  directly. `console.log`/`.warn`/`.error` calls are captured as `{level, message, timestampMs}`
  entries returned via `ToolTestOutcome`/the test-run endpoint's `consoleLogs`.
  `JsSandboxToolExecutorTest` (this module's test source set) verifies both a `Java.type(...)`
  host-escape attempt and a runaway `while(true){}` loop are actually blocked/interrupted, not just
  assumed correct from the builder configuration.

## Tool test-run

`POST /api/v1/tools/test-run` (`platform-api`'s `ToolTestRunController` →
`platform-application`'s `ToolTestRunService`) takes a full draft tool definition inline — mirrors
`ModelConfigController.testConnection`/`ModelConnectionTestService`'s shape exactly, so a tool can
be tried before it's ever saved. `environmentId`/`conversationId` are both optional; when absent,
`vars`/`state` simply resolve to an empty object rather than erroring, so a tool can be test-run
fully standalone. Only `HTTP`/`JAVASCRIPT` are supported (every other `ToolKind` 400s via
`IllegalArgumentException`) — built via `ToolExecutorTestSupport.executorFor` and run through
`TestableToolExecutor.runForTest`, never the plain `ToolExecutor.execute` path (which would collapse
away the console logs/structured error the response needs).
