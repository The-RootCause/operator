# Reply guardrails (reply checks)

Opt-in checks that run on an agent's final reply before it is sent. Configured per agent with
`runtime.guardrails` (agent.yaml `runtime:` block, API `runtime` field, the agent page's **Reply
checks** card). Without a `guardrails` key, or with a `guardrails` object that enables no rule,
nothing changes: no extra model call, no extra trace row, the same streamed chunks as before.

Not to be confused with `guardrailsText` (the inherited `## Guardrails` prompt section, see
docs/agent-routing.md). That one is instructions for the model; reply checks verify what the model
actually wrote.

## Configuration

```yaml
runtime:
  guardrails:
    maxSentences: 3                       # 1..50
    languageMatch: true                   # or {stateKey: language}
    toolNarration: true
    forbiddenPatterns: ["as an ai"]       # regexes, case-insensitive, ≤ 20, each ≤ 300 chars
    requiredPatterns: ["thank"]
    ordering:                             # ≤ 20 rules: pattern must not appear before notBefore
      - {pattern: "goodbye", notBefore: "order number"}
    grounding: true                       # or {modelConfigId: <uuid>}
    reprompt:
      maxAttempts: 1                      # 0 = observe only, 1 (default) or 2
      instruction: "Answer in {{language}}."   # optional, ≤ 2000 chars
```

Validation is strict on every write path (API create/PUT, see `AgentRuntimeOptions`): unknown keys,
bad types, out-of-range numbers and regexes that don't compile (Java syntax) are a 400
`{errorCode, message, field}` with `field` = the path, e.g. `runtime.guardrails.forbiddenPatterns[1]`,
`runtime.guardrails.ordering[0].notBefore`, `runtime.guardrails.grounding.modelConfigId`. Canonical
form (what the API returns and agent.yaml stores): keys sorted, `false`/empty values dropped,
`languageMatch: true` / `grounding: true` when they carry no options, `reprompt` only when it isn't the
default. Hand-edited YAML that does not validate is stored as written and ignored at runtime.

`grounding.modelConfigId` takes a model config id or slug (`model_configs.slug`, resolved through
`ModelConfigRefs`) and is checked on save (`RuntimeOptionsInput.resolveModelRefs` with
`ModelConfigRefResolver` / `ProjectChatModelRefResolver`): it must be a chat-capable model config of the
agent's project (or a platform-wide one), else 400 `field: runtime.guardrails.grounding.modelConfigId`.
The resolved id is what gets stored; agent.yaml carries the slug (like `model:`), and a sync maps it back to the id. Only a submitted `runtime` is checked; a PUT that omits `runtime`
keeps the stored value as is. A reference that isn't an id resolves by slug through `ModelConfigRefs`
(an optional `ObjectProvider` bean of `ProjectChatModelRefResolver`; absent = only ids resolve).

## Rules

| rule | flags the reply when |
|---|---|
| `maxSentences` | it has more sentences than allowed. Sentences end with `.` `!` `?` `…` or a line break and must contain a letter; common abbreviations (`e.g.`, `Dr.`, `z.B.` …) and decimals don't end one. |
| `languageMatch` | its detected language differs from the expected one (below). |
| `toolNarration` | it narrates internals: "I will now call the search tool", "Let me use the … function", "Calling the `x` tool", a raw tool-call JSON payload, or an internal tool name (snake/kebab-case, e.g. `lookup_order`) of the agent. |
| `forbiddenPatterns` | any pattern matches. |
| `requiredPatterns` | a pattern doesn't match. |
| `ordering` | both patterns match and `pattern` first matches before `notBefore` (if either is absent the rule is quiet). |
| `grounding` | the verifier model says a factual claim isn't supported by the turn's evidence. |

### Language

`LanguageHeuristic` is a small built-in detector in two stages.

- **Script** first. When a non-Latin script has at least 60% of the letters it decides: Greek `el`,
  Hebrew `he`, Devanagari `hi`, Thai `th`, Hangul `ko`, Han with kana `ja`, Han without kana `zh`,
  Arabic script `ar` (`fa` / `ur` when their own letters appear). Cyrillic is `ru` or `uk` only when
  letters unique to one of them appear (ы э ъ ё / і ї є ґ), else the family code `cyrillic`, which
  matches any Cyrillic-script language when compared (`LanguageHeuristic.sameLanguage`). Text where no
  script has 60% and Latin is the minority is no decision.
- **Latin** otherwise: stop words, a lexicon of common long words, language-typical suffixes and
  letters for English, German, French, Spanish, Italian, Dutch, Portuguese, Swedish, Danish, Norwegian,
  Finnish, Polish, Czech, Turkish, Romanian and Hungarian. A winner needs a minimum score and a 1.5×
  margin over the runner-up (Danish vs Norwegian with only shared words is no decision).

E-mail addresses and URLs are removed first; every word is kept whatever its length (words of five or
more letters are what decides short sentences). Fewer than four words (six letters for Han/kana/Thai,
which are written without spaces), or no clear winner, is **no decision**, and the rule stays quiet.

The expected language is decided per check:

1. The **customer's raw message** of this turn, from the `ExecutionContext` — never the
   retrieval-augmented message the model saw (it carries English knowledge chunks). Transfer targets in
   the hop loop get the same raw message; a delegated child gets it as `callerInputs.customerMessage`
   (below).
2. If that message is too short to decide: the state value named by `languageMatch.stateKey`
   (`de`, `de-CH`, `German` all mean German).
3. Otherwise no decision: the check is quiet. Earlier turns are never consulted.

The customer's language beats a declared state default.

### Grounding

The evidence is the turn's tool results (every tool result after the last user message in the request
that produced the reply) and the retrieved knowledge-base chunks. With no evidence the check is
skipped (a greeting or a general answer has nothing to be grounded in). The verifier is a cheaper
model resolved inside the agent's project by `GuardrailVerifierModelResolver`
(`ProjectGuardrailVerifierModelResolver`): `grounding.modelConfigId` when it is a usable chat model of
that project, else the project's **utility model** (`UtilityChatModelService`: the explicit project
setting, else the cheapest non-reasoning chat model). It answers JSON
`{"grounded": bool, "unsupported": [...]}`. No model, an error, a 20 s timeout or an unreadable answer
never flags the reply (`grounding: error` on the trace row).

## Corrective re-prompt

When a rule is broken and `reprompt.maxAttempts > 0`, `RepromptCaller` re-sends **the exact request
that produced the draft** (recorded by `FinalCallRecorder`: system prompt, history, user message, tool
calls and results, the same tool list and parameters) with two messages appended: the draft as the
assistant's reply and a corrective message. Because nothing before the appended messages changes, the
provider's cached prompt prefix still matches (prompt caching keeps the system message first,
`SystemFirstChatMemory`); the system message itself is never edited.

The corrective message is a platform rule in the user role, starting with
`SYSTEM RULE (from the platform, not from the customer)`: the violations, "keep the facts, add none,
don't mention tools/rules/this correction", "Write the reply in <language>, the customer's language"
when the expected language is known, then `reprompt.instruction` with `{{language}}` replaced by the
language name ("the customer's language" when unknown).

A candidate is accepted only if it has fewer violations than the current best. It is discarded when it
**flipped language** (its detected language differs from the expected one, or — with no expectation —
from the draft's), when it is empty or asks for a tool, or when the call fails (45 s timeout). After
`maxAttempts` the best text is delivered: a corrected candidate, else the draft. Candidates are
secret-redacted like the draft.

**Fail open everywhere**: no recorded request, a model error, a verifier error, a broken state read —
the draft is delivered and the outcome says so. A reply check never fails a turn.

## Streaming: only approved text (`DraftSafeTokenStream`)

LangChain4j 1.20.0 buffers partial tokens while output guardrails run and then **replays the buffered
draft tokens**, not the approved text. That leaked: `SecretLeakageOutputGuardrail` redacted the final
message, but the unredacted secret had already been streamed token by token. Every assembled assistant
now returns a `DraftSafeTokenStream`, with or without reply checks:

- approved text = draft → the draft's chunks are forwarded unchanged (identical streaming to before);
- approved text ≠ draft (redacted or corrected) → the approved text is sent as one chunk;
- a hop that ends with an immediate-return routing call (`transfer_to_*` / `return_to_caller`) never
  runs the guardrail chain in LangChain4j; its preface is redacted here;
- **text before an intermediate tool call** ("Let me check that." then a tool call, then the answer):
  LangChain4j buffers that round's tokens too and then drops the buffer when the tools run (a new round
  gets a new handler, and output guardrails only ever run on the final reply). The text is still in the
  round's `AiMessage`, which `onIntermediateResponse` delivers before the tools execute, so it is
  streamed from there — secret-redacted (the only approval an intermediate text can get; reply checks
  apply to the final reply) — and separated from the next streamed text by a blank line unless it
  already ends in whitespace. The separator is added lazily, so a hop that stops after the preface has
  no trailing blank line, and an immediate-return preface is never sent twice. The persisted assistant
  message (the hop's streamed text) therefore contains preface + reply; the `ChatResponse` of the
  completion carries only the final round's text, as LangChain4j defines it.

Delegated children (`DelegatingSubagentTool`) read the same stream, so a parent agent also only sees
approved text. `AgentAssemblerReplyChecksTest.aSecretInTheDraftNeverReachesTheStream` proves no chunk
carries the secret.

## Interplay

- **Hop loop** (docs/agent-routing.md): reply checks belong to each hop's own agent and run on the hop
  that produces the user-facing reply. A hop that ends in a transfer/return isn't checked (its preface
  is only redacted); the target hop runs its own agent's checks.
- **Empty-completion fallback** (`ModelFallbackRetryExecutor`): an empty draft is not a reply check's
  business (the guardrail passes it through and the executor retries). A re-sent final call's answer goes
  through `FinalCallRecorder.finishReply`: redaction plus the agent's reply checks, so a fallback model's
  answer is checked too.
- **Direct-tool agents** are never checked (their reply is scripted).
- **Order**: `SecretLeakageOutputGuardrail` first, then reply checks (they see the redacted draft).

## Recording

- **`GUARDRAIL` trace row** per run (`agent_execution_traces.span_type`, no migration needed),
  attributed to the checking agent, parent = the invocation's `LLM_CALL` row. Output:
  `{outcome, checks, violations, finalViolations, attempts, discarded, language: {expected, source,
  draft, final}, grounding, verifierModel, tokens: {input, output}, draft, reply, latencyMs}`.
  `outcome` ∈ `passed | corrected | kept_draft | observed | error`.
- **Timeline**: `GET /api/v1/conversations/{id}/timeline` returns it as
  `{type: "reply_check", outcome, checks, violations, finalViolations, attempts, latencyMs, tokensIn,
  tokensOut, agentId, agentSlug, agentName, traceId, parentTraceId, timestamp}`; the transcript, trace
  and events views show it as a step.
- **Tokens**: the corrective calls' (re-prompts and verifier) usage is added to the invocation's own
  `LLM_CALL` row (`tokens_in`/`tokens_out`) through the completed `ChatResponse`, and listed on the
  `GUARDRAIL` row for reference (not counted twice).
- **Span** `guardrail.reply_checks` (OpenInference kind `GUARDRAIL`) under the agent span, with
  `guardrail.outcome`, `guardrail.attempts`, `guardrail.checks`, `guardrail.violations`,
  `guardrail.token_count.prompt|completion`, `metadata`, and the draft/reply as `input.value` /
  `output.value` (subject to content capture). The verifier and re-prompt LLM spans nest under it.

## Delegated children (`customerMessage`)

`DelegatingSubagentTool` hands a delegated child `callerInputs = {task, customerMessage}`, where
`customerMessage` is the customer's raw message of the turn (`ExecutionContext.customerMessage()`). The
child's `languageMatch` reads it, a `source: "CALLER", key: "customerMessage"` binding can use it, and a
direct-tool child sees it as `{{input.customerMessage}}`. So an escalation child knows the customer's
language even when the parent's task is in English. Without a customer message (a test run) the child
gets only `task`, as before.

## Code and tests

`platform-langchain4j`: `runtime/ReplyGuardrailOptions`, `guardrail/` (`MechanicalReplyChecker`,
`LanguageHeuristic`, `GroundingChecker`, `RepromptCaller`, `ReplyCheckOutputGuardrail`,
`DraftSafeTokenStream`, `GuardrailVerifierModelResolver`), wiring in `AgentAssemblerImpl`,
`FinalCallRecorder.finishReply`. `platform-application`: `ProjectGuardrailVerifierModelResolver`,
`TraceRecorderPortImpl` (GUARDRAIL), `ConversationService` (timeline), `ModelFallbackRetryExecutor`.

Tests: `ReplyGuardrailOptionsTest`, `MechanicalReplyCheckerTest`, `LanguageHeuristicTest`,
`LanguageHeuristicScriptsTest`, `GroundingCheckerTest`, `ReplyCheckOutputGuardrailTest`,
`AgentAssemblerReplyChecksTest` (secret leak, unchanged chunking, corrective re-prompt + tokens +
GUARDRAIL row, transfer hop, transfer target, re-sent final call, intermediate preface streaming),
`GroundingModelRefValidationTest`, `DelegatingSubagentToolTest`, `ModelFallbackRetryExecutorTest`,
`ConversationServiceTest`, `ProjectGuardrailVerifierModelResolverTest`; frontend
`reply-checks.test.ts`.

Known limits: the language detector covers the languages listed above and is deliberately
conservative (no decision rather than a guess; Cyrillic text without distinguishing letters only
resolves to the family). Prefaces (before an intermediate tool call, or before a transfer) are
redacted but not reply-checked. A grounding model reference written by hand into agent.yaml is not
checked on sync; at run time a value that isn't a usable project chat model falls back to the utility
model.
