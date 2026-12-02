# Transcript view: step placement and translation

This page covers the conversation **Transcript** tab in frontend-next, under
`features/platform/conversations`.

## Steps placement and the "Show steps" toggle

A turn's steps and replies are placed by their real timestamps (`lib/step-placement.ts`):
- Steps are tool calls, KB retrievals, state writes and hand-offs.
- A reply written before a hand-off sits above the steps that followed it. Examples are an agent's
  preface before a transfer, or a greeting.
- Steps that ran after a reply sit below it.
- When a step and a reply share a timestamp, the step comes first.
- Consecutive steps form one group.

With **Show steps** off, each group collapses to one "N steps" row in its place, before or after
the reply. Each row can be expanded on its own.

The toggle is remembered per browser in `localStorage` (`platform.transcript.showSteps`).
- Reads and writes are wrapped in try/catch (`lib/transcript-preferences.ts`).
- Server rendering and hydration use the default; the stored value applies right after
  (`useSyncExternalStore`).

## Translation

`POST /api/v1/conversations/{id}/translate`

```json
{ "messageIds": ["<uuid>", "..."], "targetLanguage": "en" }
```

- Takes at most 20 message ids, all of which must belong to the conversation.
- `targetLanguage` is a BCP 47 tag and defaults to `en`.
- Membership is checked by `OrgAccessInterceptor`'s `{id}` rule for `/conversations/` paths.

Response:

```json
{ "targetLanguage": "en",
  "translations": [{ "messageId": "…", "text": "Where is my order?", "sourceLanguage": "de",
                     "unchanged": false, "cached": false }] }
```

- **Model.** The **project's utility model** does the translation (see below).
- **Prompt.** The model is asked for `{"sourceLanguage", "translation"}`. A non-JSON answer is taken
  as the translation itself.
- **Already in the target language.** The message comes back with `unchanged: true` and its
  original text.
- **Cache.** Table `message_translations` (migration `V11_4__retrieval_and_translation.sql`) holds
  one row per (message, target language).
  - Each row is keyed on the SHA-256 of the message text, so an edited message is translated again.
  - Rows are deleted with their message.
  - A concurrent duplicate insert is ignored.
- **Errors.**
  - 400: a bad id or a bad language.
  - 409 `NO_CHAT_MODEL`: the project has no usable chat model.
  - 502 `TRANSLATION_FAILED`: the model call failed, returned nothing, or did not answer within
    `platform.translation.timeout` (default `PT30S`). The call runs on a virtual thread and is
    interrupted at the deadline, so a hung or unreachable model can't hold the request open.

## Utility model

The chat model platform helper calls use: transcript translation and the contextual query rewrite
(`UtilityChatModelService.utilityChatModel`).

1. **Explicit project setting** (`projects.utility_model_config_id`, migration V11_4), when it is a
   chat model usable in the environment. It may be any chat model, a reasoning one included.
2. Otherwise the **cheapest non-reasoning chat model** of the project:
   - Price is the registry's approximate list price, input + output USD per 1M tokens
     (`ModelCapabilityService.describe`); self-hosted models cost 0; unknown prices sort last; ties
     go by name.
   - **Reasoning models are never picked automatically.** They are slow and spend hidden reasoning
     tokens on short mechanical calls. A model counts as reasoning when its stored `kind` is
     `REASONING`, else when the registry knows the id as `REASONING`, else by the name heuristic
     `UtilityChatModelService.REASONING_NAME` (o1/o3/o4 families, `r1`, `qwq`, `reasoner`,
     `thinking`, `magistral`, `gpt-5` except `-chat`, …; maintained in one place and pinned by
     `UtilityChatModelServiceTest`).
   - The first model whose key resolves in the environment is used.

API: `GET /api/v1/projects/{projectId}/utility-model` (MEMBER) →
`{configuredModelConfigId, effectiveModelConfigId, effectiveModelName, automatic}`;
`PUT` (ADMIN) body `{"modelConfigId": "<uuid>" | null}` (null = automatic; 400 `field: modelConfigId`
when it isn't a chat model of the project; audited as `ProjectUtilityModel`). UI: the "Utility
model" row on **Models & data**.

**UI.** The **Translate** switch sits next to "Show steps" and is remembered as
`platform.transcript.translate`.
- With it on, each message bubble translates **lazily**: the request goes out only once the bubble
  scrolls into view (IntersectionObserver), one message per request.
- The bubble shows **only** the English translation, with a "Show original" / "Show translation"
  link that flips between the two. The two texts are never stacked.
- Translations are cached client-side for the session (React Query), and the backend cache makes
  repeat requests free.
- **Unavailable translation is a conversation-level state, not a per-bubble spinner**
  (`TranscriptTranslationProvider` + `lib/translation-availability.ts`):
  - When the switch turns on, the project's utility model is checked first
    (`GET /projects/{projectId}/utility-model`). With `effectiveModelConfigId: null` no translate
    call is made at all. Bubbles show their original text while the check runs.
  - The first translate call that answers 409 `NO_CHAT_MODEL`, any 5xx (502 `TRANSLATION_FAILED`
    included) or fails without a response (network) trips a breaker for the conversation. Every
    bubble's query is then disabled, in-flight calls are aborted, and bubbles show their original
    text with no "Translating…" line. Other errors (400, 404) stay on their own bubble.
  - One notice sits above the transcript: "Translation unavailable — configure a utility model"
    for a missing model, or "Translation failed — the utility model could not be reached" for a
    5xx/network failure. Both link to **Models & data** (`/orgs/{orgId}/projects/{projectId}/models`).
    The failure notice also has **Retry**, which clears the failed calls, re-runs the utility-model
    check and resets the breaker. Turning the switch off also resets it.

**Tests.** `ConversationTranslationServiceTest` covers caching, re-translation on edit, unchanged
detection, 409, a failing model (502), the timeout → 502 mapping, and validation. `UtilityChatModelServiceTest` covers the ordering, reasoning
exclusion, the name heuristic and the explicit-setting precedence/fallback.
`step-placement.test.ts`, `transcript-preferences.test.ts` and `translation-availability.test.ts`
(error classification, utility-model pre-check, breaker phases, notice copy) cover the frontend.
