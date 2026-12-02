# Models & data connections: contract v2

The wire contract for the Models & data wizards (language models, rerankers, vector databases).
It was written against the UI designs for these wizards (design files are not part of this
repository); v2 replaces v1, which predated the designs. Backend and frontend both build against
this file, and the "As built" subsections record where the implementation deviates.

## 0. Shared concepts
- **Connection:** a project-scoped, configured provider. There are three types, each with its own
  wizard:
  - `LANGUAGE_MODEL` (chat, reasoning and embedding models);
  - `RERANKER`;
  - `VECTOR_DATABASE`.
- **Credentials are environment secret references,** not values stored on the connection. A
  connection stores `credentialRef: "secrets.OPENAI_KEY"`, meaning the environment variable
  `OPENAI_KEY` with `is_secret = true`.
  - The reference is resolved **per environment** with the existing `VariableResolver` /
    environment-variables machinery. So one connection can work on `main` and fail on `staging`
    with "no key".
  - The Credentials step lets the user either pick an existing secret, or paste a value. A pasted
    value is saved as an environment secret into the environments they pick: an existing
    environment-variables write, done atomically with the connection save. The server never echoes
    the value back; the UI shows only `••••9f2a` (the last 4 characters, computed server-side).
- **Environment availability:** every connection has a per-environment row:
  `{ environmentId, envName, enabled, credentialStatus: OK|MISSING|INVALID, lastTest }`.
  - The catalog's "Environments" column renders these as chips. A chip is red with a reason (e.g.
    `staging · no key`) when the credential is missing or the last test failed.
  - The wizard's last step for language models is **Environments: where it's available**.
- **Nothing is saved until the test passes.** Wizards call the *draft test* endpoints with the full
  unsaved payload, then `POST`/`PUT` with `testRunId`.
  - The server rejects a save without a passing `testRunId` from the last 15 minutes for the same
    payload hash (409 `test_required`).
  - Exception: an explicit per-environment skip, e.g. the vector DB "Skip staging for now"
    (`skippedEnvironments`).
- Auth: project `MEMBER` can read. `ADMIN` is required to create, update, delete or test (existing
  `OrgAccess`). Non-members get 404.
- **Connection list for the catalog page:**
  `GET /api/v1/projects/{projectId}/connections` returns `ConnectionSummary[]`, all types merged:
  ```jsonc
  { "id", "type": "LANGUAGE_MODEL|RERANKER|VECTOR_DATABASE", "provider": "ANTHROPIC",
    "name": "Anthropic", "subtitle": "3 models · default for agents",       // server-built, design copy
    "environments": [ { "environmentId", "envName": "staging", "enabled": true,
                        "credentialStatus": "MISSING", "problem": "no key" | null } ],
    "lastTest": { "status": "PASSED|FAILED", "at": "…", "failedEnvironment": "staging" | null },
    "action": "MANAGE" | "FIX" }
  ```
  The built-in pgvector store is listed only once it's used by a KB. The catalog shows
  "Postgres pgvector" as a connectable card.
- **Catalog:** `GET /api/v1/projects/{projectId}/connections/catalog` returns `CatalogEntry[]`.
  Each entry is `{type, provider, name, tagline, status: GA|COMING_SOON, connectedConnectionId|null, docsUrl}`.
  The design's grouping and order:

  | Type | Providers (design order) |
  |---|---|
  | Language models | OpenAI ("Chat, reasoning, embeddings"), Anthropic ("Chat and tool use"), Azure OpenAI ("Your own Azure deployments"), Amazon Bedrock ("Models in your AWS account"), Google Vertex AI ("Models in your GCP project"), OpenAI-compatible ("Self-hosted or proxy endpoint"; also covers Ollama) |
  | Rerankers | Cohere Rerank ("Multilingual reranking"), Voyage AI ("Domain-tuned rerankers"), Jina ("Open-weight rerankers"), Custom endpoint ("Any scoring API over HTTP") |
  | Vector databases | Pinecone ("Serverless"), Qdrant ("Cloud or self-hosted"), Weaviate ("Hybrid keyword + vector"), Postgres pgvector ("Your existing database") |

  A provider without a real implementation this pass is `COMING_SOON`. The UI greys it out. The
  existing `OLLAMA` model configs keep working and show in Connected as "OpenAI-compatible".

### 0.x As built: shared pieces (backend)
Code: `platform-application` `com.platform.application.connections`.
- **`CredentialRefResolver`.** `credentialRef` must match `secrets.<KEY>` (letters, digits, `_`), else 400.
  - Per environment it returns `OK`, or `MISSING` with problem `"no key"`, or `INVALID` with problem
    `"not a secret"` / `"bad reference"`. `keyHint` is `••••` + the last 4 characters.
  - A null `credentialRef` resolves to `OK` and means "no credential needed".
- **Pasting a value.** Payloads carry `secretValue` + `secretEnvironmentIds` (empty means every
  environment) next to `credentialRef`.
  - On save the value is upserted as the secret environment variable that `credentialRef` names,
    in the same transaction as the connection row.
  - It's never stored on the connection and never echoed. Draft tests use it directly for those
    environments.
- **`TestRunRegistry`.** In memory, 15-minute TTL. The payload hash is SHA-256 over canonical JSON
  (sorted keys) of the fields the test actually exercised; each type documents its excluded fields
  below.
  - A save checks that the run exists, is ≤ 15 minutes old, has the same project, type and hash,
    and that `passed` is true. A failed run is accepted only when every failed environment is listed
    in `skippedEnvironments` (ids or names).
  - Otherwise the save gets 409 `{"errorCode":"test_required","message":…}`.
  - A backend restart drops pending runs: test again.
- **Merged per-environment retries (vector databases).** A draft test with
  `environmentIds: [staging]` re-tests only staging. Its new `testRunId` carries a verdict over all
  project environments: earlier results for the same payload hash merged with the retry. Saving
  with the retry's id therefore works.
- **Other errors.** 409 `{"errorCode":"IN_USE","message","usedBy":[…]}` when deleting a connection
  still referenced by a KB or an agent grant.
- **Catalog.**
  - Order: the design's providers first in design order, then every extra provider alphabetically
    by name.
  - `status` is `GA` when an adapter over a LangChain4j module in BOM 1.20.0 exists in this build,
    and `COMING_SOON` only when no module exists.
  - Optional `?type=LANGUAGE_MODEL|RERANKER|VECTOR_DATABASE` on both `/connections` and
    `/connections/catalog`.
  - Rerankers: design order, then IBM watsonx.ai, Local cross-encoder (ONNX), Vertex AI Ranking,
    and Xinference (`COMING_SOON`, no module).
  - Vector databases: design order (Pinecone, Qdrant, Weaviate and Postgres pgvector are all GA),
    then Apache Cassandra, Astra DB, Azure AI Search, Azure Cosmos DB for MongoDB, Azure Cosmos DB
    for NoSQL, Chroma, ClickHouse\*, Couchbase, DuckDB\*, Elasticsearch, Infinispan, MariaDB,
    Milvus, MongoDB Atlas, Neo4j\*, OpenSearch, Oracle Coherence\*, Oracle Database, Redis\*,
    Tablestore and Vespa.
  - \* is `COMING_SOON`: no LangChain4j module in the 1.20.0 BOM, or (Coherence) the module needs
    the Coherence runtime as a provided dependency.
- **Built-in pgvector in the connections list.** `id: null`, `provider: "PGVECTOR_BUILTIN"`, name
  "Postgres pgvector (built-in)". It's listed only once at least one indexed KB uses it.

## 1. Language models (wizard steps: Credentials → Models → Test → Environments)
**Data model.**
- A new `model_connections` table: id, project_id, provider, name, credentialRef, base_url /
  azure deployment / region (per provider), limits, fallback, timestamps.
- Plus `model_connection_environments` for per-environment availability.
- The existing `model_configs` rows stay, one per **enabled model**, with a new
  `model_connection_id` FK. Agents keep referencing `modelConfigId`, so nothing breaks.
- A migration wraps each existing `model_config` in a connection.

**Endpoints.**

| Method | Path | Notes |
|---|---|---|
| POST | `/api/v1/projects/{projectId}/model-connections/verify-credentials` | `{provider, credentialRef | secretValue, baseUrl?, …}` → `{ok, keyHint:"••••9f2a", message}`. Step 1 "Key verified · ••••9f2a" |
| POST | `/api/v1/projects/{projectId}/model-connections/discover` | same credentials → `{ total: 42, models: [{ id:"gpt-4.1", kind:"CHAT_TOOLS"|"CHAT"|"REASONING"|"EMBEDDING", contextTokens: 1000000, dimensions?: 3072 }] }` |
| POST | `/api/v1/projects/{projectId}/model-connections/test` | draft test (below) |
| GET / POST | `/api/v1/projects/{projectId}/model-connections` | |
| GET / PUT / DELETE | `/api/v1/model-connections/{id}` | |

- **Discover:** the provider's list-models API, enriched from the existing model-capabilities
  registry (`/api/v1/model-capabilities`) for kind and context. Unknown models get a
  `kind: "CHAT"` fallback.
- **Payload:**
  ```jsonc
  { "provider": "OPENAI", "name": "OpenAI", "credentialRef": "secrets.OPENAI_KEY",
    "models": [ { "id": "gpt-4.1", "enabled": true, "role": "DEFAULT_CHAT" | "DEFAULT_EMBEDDING" | null } ],
    "limits": { "maxOutputTokens": 2048, "timeoutSeconds": 30, "retries": 2,
                "promptCache": { "enabled": true, "ttl": "5m" | "1h" } },  // optional, off when absent
    "fallback": { "modelConfigId": "…" } | null,          // "If OpenAI is down, fall back to"
    "environments": [ { "environmentId": "…", "enabled": true } ],
    "testRunId": "…" }
  ```
- **Draft test:**
  - Request: `{ …payload, prompt: "Has order #4821 shipped yet?", asAgentId: <main agent id> }`.
  - It runs the prompt through each enabled CHAT model **with that agent's instructions and tools**
    (use the existing agent assembly; tool calls may really execute, as in the existing tool
    test-run, or be dry-run; say which).
  - Response:
  ```jsonc
  { "testRunId": "…", "passed": true, "checksPassed": 5, "checksTotal": 5, "estimatedCostUsd": 0.002,
    "replies": [ { "modelId": "gpt-4.1", "isDefault": true, "latencyMs": 940, "inputTokens": 212, "outputTokens": 88,
                   "toolCalls": [ { "name": "lookup-order", "argsPreview": "order_id: \"4821\"" } ], "text": "…" } ],
    "checks": [ { "key": "KEY_ACCESS", "label": "Key accepted and has access to chosen models", "ok": true, "detail": "120 ms" },
                { "key": "STREAMING", "label": "Replies stream token by token", "ok": true, "detail": "first token 310 ms" },
                { "key": "TOOL_CALLS", "label": "Calls tools with valid arguments", "ok": true, "detail": "2 of 2" },
                { "key": "EMBEDDING_DIMS", "label": "Embedding returns 3072 dimensions", "ok": true, "detail": "matches Pinecone index" },
                { "key": "FALLBACK", "label": "Fallback to Anthropic works when OpenAI times out", "ok": true, "detail": "simulated" } ] }
  ```
  - Checks that don't apply are omitted, e.g. no embedding model enabled, or no fallback set.
- **The "This connection" side panel** is computed client-side from the draft.

### 1.x As built: backend deviations and additions
Additive unless marked. The frontend should code against these.

**Providers.** The catalog has the design's six first, all GA (Vertex AI included), then these
extras alphabetically:
- DeepSeek, Fireworks AI, GitHub Models, Groq, OpenRouter, Together AI. These are
  *OpenAI-compatible presets*: prefilled, editable `baseUrl`, and model rows run as
  `OPENAI_COMPATIBLE`.
- Google AI Gemini, Hugging Face, IBM watsonx, Mistral AI. Each uses its LangChain4j module.
- Ollama. **Deviation:** Ollama is its own catalog provider. Existing `OLLAMA` model configs show
  as connected "Ollama", not "OpenAI-compatible".

**Per-provider fields.** `GET /api/v1/model-connections/catalog/{provider}/fields` returns the
wizard fields, in the same shape as the vector-database fields endpoint. The payload, the
credentials request and the test request gain these fields where the provider uses them:
- `baseUrl`: an OpenAI-compatible or preset base URL, the Azure endpoint, the watsonx region URL,
  or an optional OpenAI proxy.
- `apiVersion`: Azure.
- `region`: the Bedrock region or Vertex location.
- `cloudProject`: the GCP project id (Vertex) or the watsonx project id.

**Delete and the project defaults.** Deleting a connection whose models hold
DEFAULT_CHAT / DEFAULT_EMBEDDING hands each role to a kind-matching model of another connection
whose last test PASSED: same provider first, then the same kind, then the oldest connection. If none
qualifies, the role is left unset. `GET /api/v1/model-connections/{id}/delete-impact` (MEMBER)
returns `{roles: [{role, modelConfigId, modelId, connectionId, connectionName, provider}]}`, with null
ids for a role that will be left unset, so the delete confirmation names the outcome.

Credential rules by provider:
- Vertex `credentialRef` is optional: a service-account JSON secret, or the server's Application
  Default Credentials when empty.
- The Bedrock secret holds `{"accessKeyId","secretAccessKey"}`.
- OpenAI-compatible and Ollama keys are optional.

**verify-credentials** also returns `httpStatus`, `latencyMs` and `modelCount`, and accepts these
optional fields:
- `environmentId`: where to resolve `credentialRef`. The default is the project's default
  environment.
- `connectionId`: reuse a saved connection's stored key.

A wrong key gives `{ok:false, message:"401 invalid key"}`.

**Discover**
- Hides image, audio, moderation and rerank models.
- Includes `message` when the list is curated. That's Vertex, which has no list-models API, so
  any typed id also works.
- Includes `message` when Azure doesn't list deployments.
- Unknown models: `kind: "CHAT"`, null context.
- `suggested: true` marks the registry's recommended default chat model and embedding model, at
  most one of each, for the wizard's pre-selection.

**Payload**
- `models[].kind` is optional (echo what discover returned). The registry decides otherwise.
- A pasted `secretValue` requires `credentialRef` to name the secret. It's stored in every
  environment enabled in `environments`, or in all of them when that's empty, in the same
  transaction as the save.
- The test hash excludes `testRunId`, `name` and `environments`, so renaming or changing the
  Environments step doesn't need a re-test. Changing models, limits, fallback or credentials does.

**Draft test**
- `asAgentId` is optional. The default is the environment's main agent. With no agent at all, the
  model gets the bare prompt (no instructions or tools).
- Optional `environmentId` sets where the secret is resolved.
- Optional `connectionId`, when editing, reuses a legacy key and records `lastTest` on the
  connection.
- **Tool calls really execute**, like the chat console and tool test-run. The response says
  `toolExecution: "LIVE"`, or `"NONE"` when there's no agent.
- Each `toolCalls[]` entry has a `validArguments` flag: the arguments are a JSON object holding
  the schema's required, non-bound properties.
- Replies also carry `firstTokenMs` and `error`.
- The response also has `costIsApproximate: true` (registry list prices) and `environmentName`.
- `KEY_ACCESS` also fails when a chosen model isn't in the provider's listing.
- `EMBEDDING_DIMS` appears once per enabled embedding model, from a real embed call. The vector
  length is compared against the **knowledge-base indexes** built with that same model
  (`knowledge_bases.embedding_dimension`). The detail reads "matches help-center index", or
  "knowledge base X is indexed at 1536: reindex needed". It's not compared against vector-database
  connection names.
- `FALLBACK` runs the real fallback engine with the primary marked as timed out. It sends a fixed
  "Reply with the single word: ok", so tools never run twice.

**Read model**
- `GET …/model-connections` and `GET /model-connections/{id}` return the full connection.
- `credentialMode` is `SECRET_REF`, `LEGACY_API_KEY` or `NONE` (a keyless Ollama/OpenAI-compatible endpoint). Connections wrapped by the migration keep
  their old org `api_keys` key until the wizard saves a `credentialRef`.
- Each model row is `{modelConfigId, id, kind, role, contextTokens, dimensions}`.
- Each environment row is `{environmentId, envName, enabled, credentialStatus, problem, keyHint}`.
- The catalog row comes from the shared `/connections` endpoint. Its subtitle is "3 models · default
  for agents", "… · default for knowledge", or "… · default for agents and knowledge".

**Errors and auth**
- 409 `IN_USE` (with `usedBy`) when turning off a model, or deleting a connection, that an agent,
  knowledge base or another connection's fallback still uses.
- 400 for a fallback that isn't a chat model in this project, or that would form a cycle.
- verify, discover and test are ADMIN-only, because they resolve and send the project's secrets.

**Runtime**
- `DEFAULT_CHAT` is used when an agent is created without `modelConfigRef`; that includes the
  auto-provisioned Oracle.
- `DEFAULT_EMBEDDING` is used when a KB is created without an embedding model.
- Limits materialize onto each model row: `params.maxTokens`, `params.timeoutSeconds`, and
  `max_retries = retries + 1`. `limits.promptCache` (stored in `model_connections.prompt_cache`)
  becomes `params.promptCache` on chat rows, only while it is enabled; see
  [prompt-caching.md](./prompt-caching.md). It can be enabled for `ANTHROPIC`, `BEDROCK`, `OPENAI`,
  `AZURE_OPENAI`, `OPENAI_COMPATIBLE` and `OPENROUTER` (400 otherwise); `ttl` is `5m` or `1h`.
- The fallback goes onto each chat model's `fallback_model_config_id`, so the existing
  retry-then-fallback engine handles it.
- A connection disabled in an environment, or with no key there, fails that model in that
  environment. Inside a chat turn, that moves on to the fallback.

## 2. Rerankers (wizard steps: Credentials → Ranking → Test → Attach)
**Payload:**
```jsonc
{ "provider": "COHERE", "name": "Cohere Rerank", "credentialRef": "secrets.COHERE_KEY",
  "model": "rerank-v3.5", "candidates": 50, "keepTop": 5, "minScore": 0.30,
  "attachKnowledgeBaseIds": ["…"], "testRunId": "…" }
```
- `GET /api/v1/rerankers/catalog/{provider}/models` returns the model cards:
  `[{ id:"rerank-v3.5", description:"100+ languages. Best when customers write in more than English." }, { id:"rerank-english-v3.0", description:"English only, slightly faster." }]`.
  The list is static per provider.
- **Draft test:** `POST /api/v1/projects/{projectId}/rerankers/test` with
  `{…payload, question, knowledgeBaseId}`.
  - It runs real vector search on that KB (`candidates` results), then reranks.
  - Response:
  ```jsonc
  { "testRunId", "passed": true, "rerankedCount": 50, "latencyMs": 142,
    "knowledgeBase": { "id", "name": "Help center", "docCount": 412 },
    "before": [ { "rank": 1, "title": "Headphone buying guide", "source": "guides/audio-buying.md", "score": 0.82, "chunkId": "…" } ],
    "after":  [ { "rank": 1, "title": "Returns for opened items", "source": "policies/returns.md §3", "score": 0.94, "chunkId": "…", "movedBy": 3 } ],
    "dropped": [ { "title": "Headphone buying guide", "source": "…", "score": 0.12, "reason": "below 0.30" } ],
    "summary": "The answer moved from 4th to 1st. Only 4 passages passed the 0.30 cutoff, so the agent reads 4." }
  ```
  - `movedBy` is positive for up and negative for down. The UI shows the top 5 before and after,
    plus dropped items.
- **Attach step:** pick knowledge bases. Saving sets each KB's `retrieval.rerankerId`.
- CRUD lives at `/api/v1/projects/{projectId}/rerankers` and `/api/v1/rerankers/{id}`.

### 2.x As built (backend)
- **Field endpoints.**
  - `GET /api/v1/rerankers/catalog/{provider}/models` returns static model cards.
  - New: `GET /api/v1/rerankers/catalog/{provider}/fields` returns
    `[{key,label,type,required,placeholder,help,options?,default?}]`. The last entry has
    `type: "credential"` (key `credentialRef`) and says whether the provider needs a secret and what
    it is.
- **Provider fields go in `config: {…}`.** `extra: {…}` is accepted as an alias and merged into
  `config`, which wins on conflicts. Unknown keys get a 400.
  - Cohere, Voyage, Jina: `baseUrl`.
  - CUSTOM_HTTP: `url`.
  - WATSONX: `baseUrl`, `projectId`.
  - VERTEX_AI: `projectId`, `projectNumber`, `location`. Auth uses the backend's Google Application
    Default Credentials; no `credentialRef`.
  - ONNX_LOCAL: `modelPath`, `tokenizerPath`. Files on the backend host; no credential.
- **Payload extras.** `secretValue`, `secretEnvironmentIds`.
  - Defaults: `candidates` 50, `keepTop` 5, `model` = the provider's first model card.
  - Hash excludes `name`, `attachKnowledgeBaseIds`, `question`, `knowledgeBaseId`, `testRunId` and
    `extra`.
- **Draft test.**
  - The credential is resolved in the KB's environment, or the default environment when no
    `knowledgeBaseId` is given. Without a KB, two fixed passages are ranked instead.
  - Candidates come from the KB's real store with no vector cut-off. `minScore` / `keepTop` then
    decide.
  - Failure shape: `{passed:false, message:"401 Unauthorized — check the API key" | "no key in staging" | …}`.
  - The response also carries `keyHint`. `title` is the passage's first line, `source` is its
    `sourceUri`, and `chunkId` is the embedding id.
  - 10s timeout.
- **Custom endpoint wire contract.**
  - Request: `POST {url}` with `Authorization: Bearer <credential>` (only if one is set) and body
    `{"query": "...", "documents": ["..."], "model": "..."|null}`.
  - Success: `200 {"scores": [0.12, 0.94]}`, one score per document, higher means more relevant.
    Cohere/Jina `{"results": [{"index", "relevance_score"}]}` and Hugging Face TEI
    `[{"index", "score"}]` are accepted too. Optional field `requestFormat: tei` sends
    `{"query", "texts"}` instead (docs/retrieval.md).
  - Any non-2xx status becomes an `HTTP <code>` failure message.
- **CRUD.**
  - `GET|POST /api/v1/projects/{projectId}/rerankers`, `GET|PUT|DELETE /api/v1/rerankers/{id}`.
  - PUT takes the full payload and needs a fresh `testRunId`. `provider` is immutable.
  - The response includes `environments` (per-environment `EnvironmentAvailability`), `usedBy`
    (`type: KB|AGENT_KB_GRANT`), `lastTest` and `warnings` (an attach that failed).
- **Attach.** Saving sets each KB's `retrieval.rerankerId` through the normal git-backed KB change.
  The KB's other retrieval keys are kept.

## 3. Vector databases (wizard steps: Connection → Index → Test → Use in knowledge)
**Payload:**
```jsonc
{ "provider": "QDRANT", "name": "Qdrant",
  "connection": { "url": "https://acme-eu.qdrant.io", "region": "eu-west" /* provider fields */ },
  "credentialRef": "secrets.QDRANT_KEY",
  "index": { "mode": "CREATE" | "EXISTING", "collectionName": "support-help-center",
             "embeddingModelConfigId": "…", "dimensions": 3072 /* set by model */,
             "similarity": "COSINE" | "DOT_PRODUCT" | "EUCLIDEAN",
             "separatePerEnvironment": true,                 // → support-help-center__main, __staging, …
             "metadataFields": [ { "name": "source_url", "type": "TEXT"|"KEYWORD"|"DATE"|"NUMBER"|"BOOLEAN", "filterable": false } ] },
  "useInKnowledge": { "mode": "MOVE" | "START_FRESH", "knowledgeBaseIds": ["…"] },   // step 4
  "skippedEnvironments": ["staging"], "testRunId": "…" }
```
- `GET /api/v1/projects/{projectId}/vector-databases/catalog/{provider}/fields` returns the
  provider's connection fields: `[{key,label,type: text|url|select|number, required, placeholder, help, options?}]`.
  Examples: Pinecone takes an index host; Qdrant takes a URL and region; pgvector takes a JDBC URL
  plus a schema.
- **Draft test:** `POST /api/v1/projects/{projectId}/vector-databases/test` with
  `{…payload, environmentIds?}` (to retry a single environment).
  - For each environment, against that environment's collection name and credential, it runs:
    `REACH`, `CREATE_COLLECTION` (or `CHECK_COLLECTION` for EXISTING), `WRITE_SAMPLES` (3 fixed
    passages), `SEARCH` (the right passage comes first), `FILTER` (by the first filterable
    metadata field), then `DELETE_SAMPLES`.
  - A failed step makes the following steps `SKIPPED` for that environment.
  - Response:
  ```jsonc
  { "testRunId", "passed": false, "failedChecks": 1,
    "steps": [ { "key": "CREATE_COLLECTION", "label": "Create collection",
                 "results": { "<envId>": { "status": "OK"|"FAILED"|"SKIPPED", "latencyMs": 310, "code": "403" } } } ],
    "problems": [ { "environmentId", "envName": "staging", "title": "staging: the key can read but not create collections",
                    "detail": "Qdrant returned 403 Forbidden. Give the staging key write access, or create support-help-center__staging yourself and switch to \"Use existing\"." } ],
    "sampleSearch": { "environmentName": "main", "query": "How long do refunds take", "results": [ { "text": "…", "score": 0.91, "expected": true } ] } }
  ```
- **Use in knowledge:**
  - `MOVE` repoints the chosen KBs and marks them for reindex.
  - `START_FRESH` creates nothing extra; the connection is simply available in KB settings.
- CRUD lives at `/api/v1/projects/{projectId}/vector-databases` and `/api/v1/vector-databases/{id}`.
- The built-in pgvector store stays the default for KBs with no vector database.

### 3.x As built (backend)
- **Collection names.** `GET …/vector-databases/catalog/{provider}/collection-names?collection=&separatePerEnvironment=`
  returns `[{environmentId, envName, collectionName}]`: the names the test, save and runtime will
  use, after the provider's own normalization (Pinecone `support__main` → `support-main`). The
  wizard previews these instead of re-deriving them.
- **Fields.** `GET …/vector-databases/catalog/{provider}/fields` lists the connection fields, plus
  a final `type: "credential"` entry saying what the secret is (API key, password, connection string,
  token) and whether it's required.
  - Pinecone: `cloud`, `region`, `namespace`. The index is the collection, created serverless.
  - Qdrant: `url` (gRPC, port 6334), `region` (display only).
  - Weaviate: `url`.
  - pgvector: `jdbcUrl`, `schema`, `user`. The credential is the password.
  - Extras: see the endpoint.
- **Collection names.** Per environment: `collectionName__<branch>` when `separatePerEnvironment`.
  Then the provider's naming rules apply: Postgres/SQL tables are lower-cased with `_`, Weaviate
  classes are capitalised, Pinecone/Elasticsearch/Azure indexes are lower-dash. The draft-test
  response lists the real names in `environments: [{environmentId, envName, collectionName}]`.
- **Similarity.** Validated per provider.
  - Qdrant, Milvus, Cassandra/Astra, Infinispan, Tablestore, Cosmos NoSQL: all three.
  - MariaDB: COSINE, EUCLIDEAN.
  - Everything else: COSINE only.
- **Shared collections.** One collection per environment holds every KB that points at the
  connection. Every vector carries `knowledgeBaseId` metadata, and retrieval filters on it.
  - Stores whose LangChain4j implementation ignores filters (Weaviate 1.20.0-beta30, Vespa) are
    wrapped so the filter is applied client-side, over-fetching ×10.
- **Round-trip test.**
  - Samples are embedded with a deterministic built-in probe embedder at the index dimension. The
    test checks the database, not the embedding provider.
  - Step keys: `REACH`, `CREATE_COLLECTION` | `CHECK_COLLECTION`, `WRITE_SAMPLES`, `SEARCH`,
    `FILTER`, `DELETE_SAMPLES`.
  - Cell `code` on failure: `401`, `403`, `404`, `missing`, `timeout`, `unreachable`, `auth`,
    `no key`, `bad key`, `order`, `filter`, `unsupported`, `error`.
  - A `FILTER` cell can be `SKIPPED` with code `n/a` when the provider can't filter at all; it
    doesn't fail the run.
  - 10s per step. `problems[]` uses the design's copy, e.g. the 403-on-create text.
- **Payload hash.** Excludes `name`, `useInKnowledge`, `skippedEnvironments`, `environmentIds` and
  `testRunId`.
- **CRUD.**
  - `GET|POST /api/v1/projects/{projectId}/vector-databases`, `GET|PUT|DELETE /api/v1/vector-databases/{id}`.
  - Detail/list return `{id, projectId, provider, name, slug, builtIn:false, connection,
    credentialRef, index, environments:[{environmentId, envName, enabled, credentialStatus, problem,
    collectionName, lastTestStatus}], usedBy:[{type:"KB", knowledgeBaseId, environmentId, slug}],
    lastTest, createdAt, updatedAt, warnings}`.
  - Skipped environments are stored as `enabled: false`.
- **MOVE.** Uses the normal git-backed KB change: sets `vectorDatabaseId` and, when the index names
  one, the embedding model. The store change sets `needsReindex` and triggers the same best-effort
  reindex an embedding-model change already did. `needsReindex` clears when that reindex fully
  succeeds.
- **Dimension guard.** Ingestion refuses a KB whose embedding dimension differs from the index's
  `dimensions`, with a clear message.

## 4. Knowledge bases and agents (unchanged from v1, renamed)
- The KB gets `vectorDatabaseId` (null means built-in) and
  `retrieval: { topK, minScore, rerankerId, rerankCandidates, rerankKeepTop, rerankMinScore }`.
  This is persisted in git YAML and in Postgres.
- The agent KB-grant override is `retrievalOverride`. Resolution order is agent → KB → defaults.
- The runtime uses the matching LangChain4j `EmbeddingStore` and a `ReRankingContentAggregator`
  with the provider `ScoringModel`.

### 4.x As built (backend)
- **KB DTO.** List and detail add `vectorDatabaseId`, `vectorDatabaseName` ("Postgres pgvector
  (built-in)" when null), `needsReindex` and `retrieval`.
  - `retrieval` holds the effective values `{topK, minScore, rerankerId, rerankCandidates,
    rerankKeepTop, rerankMinScore}`.
  - Defaults: `topK` 5 (or the legacy `chunking.maxResults`); `minScore` 0.6, the pre-existing
    default (or `chunking.minScore`). The reranker values fall back to the reranker connection's
    `candidates`/`keepTop`/`minScore`.
- **Writes.**
  - `PUT /environments/{envId}/knowledge-bases/{kbId}/changes` accepts `vectorDatabaseId` and
    `retrieval`. An omitted field stays unchanged; JSON `null` means built-in, or default retrieval.
  - New: `PATCH /environments/{envId}/knowledge-bases/{kbId}` with the same fields plus optional
    `embeddingModelConfigId`/`chunkingConfig`. Omitted fields keep their values.
  - Both write `kb.yaml`.
- **Test query.** `POST /knowledge-bases/{kbId}/test-query` adds `rerankerId` (uuid | `"none"`) and
  `compare`.
  - The response adds `rerankerId`, `reranked`, `before`/`after` (with `compare`) and
    `rerankError`. Matches carry `rerankScore`.
- **kb.yaml.** snake_case, and only emitted when set, so existing files don't change:
  ```yaml
  vector_database: qdrant              # connection slug; absent = built-in pgvector
  retrieval:
    top_k: 6
    min_score: 0.5
    reranker: cohere-rerank            # reranker connection slug
    rerank_candidates: 30
    rerank_keep_top: 4
    rerank_min_score: 0.3
  ```
  Unknown slugs on sync are logged and treated as unset.
- **Agent KB grant override.**
  - `PUT /environments/{envId}/agents/{agentId}/knowledge-base-links` takes
    `links[].retrievalOverride: {topK?, rerankerId? (uuid | "none"), rerankKeepTop?}` and returns it.
  - It's stored in `agent_knowledge_base_links.retrieval_override` (Postgres). It is **not** in
    `agent.yaml`: KB links have always been Postgres-only rows with no git write path. Fork and
    gitless merge copy it.
- **Resolution.** Agent override → KB → reranker connection defaults → platform defaults.
- **Hybrid search, relevance floor, LLM re-ranker (2026-12).** `retrieval` also takes `mode`
  (`vector`|`hybrid`), `minRelevance`, `llmRerankModelConfigId`, `keywordLanguage` and
  `weakHitThreshold`; the override also takes `minRelevance` and `weakHitThreshold`. The KB DTO's `retrieval` adds those plus `hybridSupported` and `config`
  (the stored object). Full contract: [docs/retrieval.md](./retrieval.md).
- **Runtime.**
  - When reranking, `rerankCandidates` are fetched with no vector `minScore`, then reranked to
    `rerankKeepTop` above `rerankMinScore`.
  - A reranker or store failure at chat time degrades: vector order is used, or the KB is skipped
    for the turn.

## 5. Implementation priority (this pass)
| Area | GA in this pass |
|---|---|
| Language models | OpenAI, Anthropic, Azure OpenAI, Bedrock, OpenAI-compatible (the existing providers, now with connections). Vertex is `COMING_SOON` unless trivial |
| Rerankers | **As built:** Cohere, Voyage, Jina, Custom endpoint, IBM watsonx.ai, Vertex AI Ranking, Local ONNX cross-encoder are GA; Xinference `COMING_SOON` (no module) |
| Vector databases | **As built:** every design provider GA (Pinecone, Qdrant, Weaviate, Postgres pgvector + built-in) plus every vector-store module in the BOM (see §0.x); ClickHouse, DuckDB, Neo4j, Redis, Oracle Coherence `COMING_SOON`. Live-verified: Qdrant, Weaviate, Chroma, pgvector; the rest are verified to fail cleanly (unreachable / fake credential) |

## 6. Observability destinations (wizard; steps Destination → Credentials → Data → Test)
Project-scoped OTLP trace destinations (`observability_destinations`, V9_1 + V9_2). Not a
`connections` row and not in the Models & data catalog: the catalog lives on the project
Integrations page. Same "nothing is saved until the test passes" rule as §0, with the shared
`TestRunRegistry` (connection type `OBSERVABILITY_DESTINATION`).

**Credentials are stored on the destination, encrypted** (AES-GCM, as since V9_1), not as
`secrets.X` environment references: a destination is project-level and the span router resolves
it per project, so a per-environment secret reference would need a per-environment resolve on the
export path. Not worth it this pass.

### Presets: `GET /api/v1/observability/presets`
Per preset (V9_1 fields kept): `{id, label, tagline, defaultEndpoint, defaultProtocol,
supportedProtocols, headers (raw hints), docsUrl, regions, fields, freeHeaders}`.
- `regions: [{id, label, endpoint}]`: empty when the vendor has none. The first is the default.
  Picking one sets the endpoint, which stays editable. Honeycomb `us`/`eu`; Langfuse `eu`/`us`.
  Datadog has none: Datadog's docs don't publish the per-site agentless hostnames as text, so the
  endpoint is typed in.
- `fields: [{key, label, kind: "secret"|"text"|"select", required, placeholder, help, options:
  [{value, label}] | null, defaultValue | null}]`. These are the labelled credential fields; the
  server builds the vendor headers from them:

  | Preset | Fields | Headers / resource attributes built |
  |---|---|---|
  | braintrust | `apiKey`* (secret), `parentKind`* (select `project_name`/`project_id`), `parent`* | `Authorization: Bearer <apiKey>`, `x-bt-parent: <parentKind>:<parent>` |
  | phoenix | `apiKey` (secret, optional), `projectName` | `Authorization: Bearer <apiKey>` when set; `x-project-name` + resource `openinference.project.name` when `projectName` is set |
  | arize | `spaceId`*, `apiKey`* (secret), `projectName` | `space_id`, `api_key`; resource `openinference.project.name` = `projectName` (default: the platform project's name) |
  | langfuse | `publicKey`*, `secretKey`* (secret) | `Authorization: Basic base64(publicKey:secretKey)`, `x-langfuse-ingestion-version: 4` |
  | honeycomb | `apiKey`* (secret), `dataset` | `x-honeycomb-team`; `x-honeycomb-dataset` when set (Classic environments only) |
  | datadog | `apiKey` (secret; agentless only), `product` (select `llmobs`/`apm`, default `llmobs`) | `dd-api-key` when set; `llmobs` adds `dd-otlp-source: llmobs` and `DD-LLMObs-Enabled: true` |
  | otlp | none (`freeHeaders: true`) | the raw `headers` map |

### Summary (list / get)
V9_1 fields plus `region` (string or null), `fields` (`{key: value}`, the non-secret field values
only), `secretFieldsSet` (secret field keys whose header is stored), `environmentIds` (uuid[];
empty means every environment) and `lastTest: {status: PASSED|FAILED, at, httpStatus, message} |
null`. Header values and secret field values are never returned.

### Write body (create / update / draft test)
`{name, preset, endpoint, protocol, region, fields, headers, enabled, captureContent,
environmentIds, testRunId}`, plus `destinationId` on the draft test only.
- `fields`:
  - text/select: the value given is stored; blank clears it.
  - secret: a non-empty value sets it; absent, null or `""` keeps the stored one.
  - On create, or when the preset changes, every required field is needed (400 `fields.<key>`).
    A Langfuse `publicKey` change without a `secretKey` reuses the stored secret key.
- `headers`: the V9_1 raw patch, for `otlp` only (`freeHeaders`).
- `environmentIds`: each id must belong to the project (400 `environmentIds`); `[]`/null means
  every environment. The router then only exports spans whose `platform.environment_id` is in the
  list.
- **Test gate:** create always needs a passing `testRunId`. Update needs one only when the
  effective connection (preset, endpoint, protocol, built headers, resource attributes) changes. So
  the list's quick actions (enable/disable, capture content, rename, environments) don't need a
  test. Otherwise the response is 409 `{"errorCode":"test_required"}`.
  - The hash is SHA-256 over `{destinationId, preset, endpoint, protocol, headers (plaintext),
    resourceAttributes}`. Only the hash is kept, in memory.
  - A save that presents a passing run also records `lastTest = PASSED`.

### Tests
- **Draft test:** `POST /api/v1/projects/{projectId}/observability-destinations/test` (ADMIN).
  Body as above; `destinationId` (manage mode) fills in the stored secrets and headers the body
  doesn't replace. Validation problems are 400 `{field, message}`, as on save (including the SSRF
  policy on `endpoint`). Otherwise it is always 200:
  ```jsonc
  { "testRunId": "…", "ok": true, "httpStatus": 200, "latencyMs": 412, "message": "HTTP 200 OK",
    "details": { "kind": "ok|unauthorized|forbidden|not_found|connection_refused|tls|timeout|dns|blocked|http_error|error",
                 "hint": "friendly sentence", "endpoint": "…", "protocol": "http/protobuf",
                 "spanName": "platform.test_span", "traceId": "32 hex",
                 "lookIn": { "text": "Open Braintrust → project support-bot → Logs", "url": "https://www.braintrust.dev/app" } | null } }
  ```
- **Saved destination test:** `POST …/{id}/test` returns the same shape with `testRunId: null`,
  and records `lastTest` on the row.

### 6.x As built (backend)
Code: `platform-application` `com.platform.application.observability` (`ObservabilityPresetFields`,
`ObservabilityDestinationService`, `ObservabilityDestinationTester`). Deviations and details:
- `headers` (raw patch) is accepted for **every** preset, not only `otlp`; the built headers are
  applied after it and win. Built headers are only rebuilt when the body has `fields` (or on create
  / preset change), so a quick-action `PUT` never rewrites a V9_1 row's headers.
- Field values a V9_1 row only has as headers (e.g. `x-bt-parent`, Langfuse Basic) are recovered
  from them; unknown `fields` keys are ignored. `""` for a select field resets it to its default.
- `region` is only stored when one is sent (summary `region: null` otherwise, also for a custom
  endpoint). `region: ""` clears it. A region change without an `endpoint` moves the endpoint.
- Phoenix: `openinference.project.name` defaults to the platform project's name when `projectName`
  is empty (as before V9_2), like Arize.
- Datadog `llmobs` adds `dd-otlp-source`/`DD-LLMObs-Enabled` with or without `apiKey`.
- A save that presents a passing run sets `lastTest = {status: PASSED, httpStatus: null, message:
  "Test passed before saving."}` (the registry keeps only the hash and the verdict).
- gRPC tests: `httpStatus` is null; `kind` comes from the exporter failure's cause chain.
- `lookIn.url` for Datadog is set only for hosts under `datadoghq.com` (`us3`/`us5`/`ap1`/`ap2`
  sites, else `app.`), `datadoghq.eu` or `ddog-gov.com`.
