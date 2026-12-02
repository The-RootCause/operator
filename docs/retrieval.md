# Knowledge-base retrieval: hybrid search, relevance and re-ranking

Everything on this page is **opt-in**. A knowledge base (KB) with none of the new settings retrieves
exactly what it did before: the same chunks, in the same order, with the same scores. The only change
is extra metadata on each chunk (`relevance`, `retrievalSource`), which is never injected into the
prompt. The guarantee is pinned by `HybridRetrievalIT.vectorModeWithoutNewSettingsReturnsExactlyThePlainRetrieverResult`.

Related: `docs/integrations-contract.md` §2 (reranker connections) and §4 (KB `retrieval` settings).

## Pipeline (per KB, per query)

```
vector search ─ normalise + minRelevance ─┐
                                           ├─ RRF (hybrid only) ─ re-rank (optional) ─ stats / weak_hit
keyword search ─ normalise + minRelevance ─┘
```

The pipeline is built by `KnowledgeRetrieverFactoryImpl` in `platform-langchain4j`, from these classes
in `retrieval/`: `RelevanceScoringRetriever`, `HybridContentRetriever`, `ReciprocalRankFusion` and
`RetrievalStatsRetriever`. `integration/RerankingContentRetriever` handles re-ranking. The pipeline is
wired by `KnowledgeRetrievalService` in `platform-application`. The chat turn, the environment
test-query and the single-KB test-query all use the same wiring.

The query reaches the KBs already rewritten. By default `CompressingQueryTransformer` does this on the
turn's own model; an agent with `runtime.retrieval.queryTransform` uses the contextual rewrite instead
(see [Agent runtime options](#agent-runtime-options-runtimeretrieval)).

## Settings

The KB settings live in `retrieval` on the KB, in `PUT|PATCH .../knowledge-bases/{kbId}` and in the
`retrieval:` block of kb.yaml. They are stored in `knowledge_bases.retrieval_config`.

| API key | kb.yaml | Values | Default |
|---|---|---|---|
| `mode` | `mode` | `vector` \| `hybrid` | `vector` |
| `minRelevance` | `min_relevance` | 0..1, the normalised floor applied before fusion | none |
| `llmRerankModelConfigId` | `llm_rerank_model` | a chat model config of the project (raw id, like `agent.yaml`'s `model`) | none |
| `keywordLanguage` | `keyword_language` | a Postgres text-search configuration: `simple`, `english`, `german`, `french`, … | `simple` |
| `weakHitThreshold` | `weak_hit_threshold` | 0..1, the best relevance below which a retrieval is a weak hit | 0.5 |

Validation rules:
- The validation lives in `RetrievalSettingsResolver.normalizeKbRetrieval`.
- A KB can name a reranker connection (`rerankerId`) **or** an LLM re-ranker, not both. Naming both
  is a 400.
- Default values are not stored, so a KB you never touched keeps a byte-identical kb.yaml.

**Agent KB grant override** (`retrievalOverride` on `PUT .../agents/{agentId}/knowledge-base-links`,
Postgres-only):
- It now also takes `minRelevance` and `weakHitThreshold` (both 0..1), besides `topK`, `rerankerId`
  (uuid or `"none"`) and `rerankKeepTop`.
- Precedence is **override → KB → none** (for `weakHitThreshold`: override → KB → 0.5).
- `rerankerId: "none"` turns off every re-ranker, including the LLM one.
- A reranker-connection override replaces the KB's LLM re-ranker.

**Effective view.** `KnowledgeBaseDetail.retrieval` (KB list and detail) adds these fields:
- `mode`, `minRelevance`, `llmRerankModelConfigId`, `keywordLanguage` and `weakHitThreshold`.
- `hybridSupported`, which is false when the store is not Postgres.
- `config`, the stored object exactly as saved. Clients merge their edits into `config`, never into
  the effective values.

## Hybrid search (`mode: hybrid`)

Hybrid search combines BM25-style keyword search over Postgres full text with vector search, fused
with Reciprocal Rank Fusion.

- **Where it applies.** It works on the built-in pgvector store and on external **pgvector**
  connections: the KB's vectors live in a `PgVectorEmbeddingStore` table (`embedding_id`, `text`,
  `metadata`). Every other store (Qdrant, Pinecone, Weaviate, …) has no full-text index in the
  platform's reach and **stays vector-only**. The API says so (`hybridSupported: false`), the KB
  settings modal says so, and the RETRIEVER span records `retrieval.mode=hybrid` with
  `retrieval.mode_effective=vector`.
- **Keyword query** (`integration/PgFullTextSearch`):
  - Scoring is `ts_rank_cd(to_tsvector('<cfg>', coalesce(text, '')), q, 32)`. Normalisation flag 32
    gives `rank / (rank + 1)`, in 0..1.
  - `q` is the question's lexemes OR-ed together (`plainto_tsquery` with `&` → `|`), so a question
    matches chunks that share any of its terms. Cover density then rewards the chunks sharing most
    of them, close together.
  - This is Postgres core's term-frequency and proximity ranking, not literal Okapi BM25 (core
    Postgres has none).
  - Stopwords: a language configuration (`keywordLanguage: english`, `german`, …) drops its own. The
    default `simple` configuration keeps every word, so the question's common words are dropped first
    by a small multilingual list (`retrieval/KeywordStopwords`: English, French, German, Spanish,
    Italian, Portuguese, Dutch, single letters). A chunk then only matches on a real term, and a
    question made only of stopwords has no keyword hits. Set `keywordLanguage` for stemming.
  - In a collection shared by several KBs, the search is filtered on `metadata->>'knowledgeBaseId'`.
- **Index.**
  - The first hybrid search on a table creates, asynchronously,
    `CREATE INDEX IF NOT EXISTS "<table>_fts_<cfg>" … USING gin (to_tsvector('<cfg>', coalesce(text, '')))`.
    The expression is identical to the query's, so the planner uses it.
  - The tables are created per KB at runtime, so no migration can name them.
  - Without privileges (for example a read-only external role), it is logged once and the search
    scans the table.
- **Fusion** (`ReciprocalRankFusion`, k = 60, the constant from the original paper):
  - Each list adds `1 / (60 + rank)`.
  - A chunk found by both retrievers is merged into one, keyed by embedding id. Its relevance is the
    max of the two normalised relevances, and `retrievalSource` becomes `vector+keyword`.
  - The fused list is cut to the candidate count: `topK`, or `rerankCandidates` when re-ranking.
- **Fail-open.** If the keyword query fails, the turn uses the vector hits alone
  (`retrieval.keyword.error` on the span).
- **Vector `minScore`** still pre-filters the vector side only, as before (and not when
  re-ranking). Keyword-only hits are exactly what hybrid search adds.

## Normalised relevance and `minRelevance`

Each retriever's raw score is mapped to 0..1 **before** fusion, per retriever
(`RetrievalRelevance`). This makes one floor mean the same thing for both kinds of hit:

| Source | Raw | Normalised relevance |
|---|---|---|
| vector | LangChain4j relevance `(1 + cos) / 2` (≈0.5 for unrelated text) | cosine: `clamp(2·score − 1)` |
| keyword | `ts_rank_cd(…, 32)` | the value itself, clamped |
| re-ranker | provider score | kept when already in 0..1; otherwise sigmoid (cross-encoder logits, TEI raw scores) |

- `minRelevance` drops each retriever's hits below the floor before fusion and re-ranking.
- It is independent of `minScore`, which stays a raw store cut-off, and of `rerankMinScore`, which
  stays a raw re-ranker cut-off.
- Each chunk carries its values in its segment metadata under `retrieval_relevance`,
  `retrieval_source`, `retrieval_keyword_score`, `retrieval_rrf_score` and
  `retrieval_rerank_relevance`. LangChain4j's `ContentMetadata` is a closed enum, so they can't go
  there. The default content injector does not put metadata into the prompt.
- The timeline lifts these values out of `metadata` into top-level fields.

## Observability: score distribution and `weak_hit`

On every KB's `RETRIEVER` span, `RetrievalStatsRetriever` records:
- `retrieval.mode` and `retrieval.mode_effective`;
- `retrieval.min_relevance`;
- `retrieval.results`;
- `retrieval.relevance.max`, `.min`, `.mean` and `.median`;
- `retrieval.weak_hit`;
- per retriever, `retrieval.vector.candidates`, `retrieval.keyword.candidates` and
  `retrieval.<source>.dropped_below_min_relevance`.

The relevance used for these stats is the re-rank relevance when the chunk was re-ranked, else the
pre-fusion relevance.

**`weak_hit`** is true when nothing came back, or when the best relevance is below the KB's
**`weakHitThreshold`** (default 0.5, agent-grant override wins). The span also records
`retrieval.weak_hit_threshold`. A non-default threshold is stamped on each returned chunk
(`retrieval_weak_hit_threshold`), so the turn-level flag on fused multi-KB results judges each chunk
by its own KB's threshold: the turn is weak only when no chunk reaches its KB's threshold. It
appears:
- on the span;
- on the turn's `RETRIEVAL` trace row (`output.weakHit`);
- on the timeline's `kb_retrieval` event (`weakHit`, null on older rows). The transcript shows it
  as a "weak match" pill.

Each timeline source adds `relevance`, `retrievalSource` and `rrfScore`.

**Test retrieval.** Both test-query endpoints run the chat turn's pipeline:
- `POST /environments/{envId}/knowledge-bases/test-query` adds `relevance`, `retrievalSource` and
  `rrfScore` to each match, and `weakHit` and `llmRerankModelConfigId` to each KB group. The KB page's
  "Test retrieval" panel shows them, with a weak-match banner naming the weak KBs.
- `POST /knowledge-bases/{kbId}/test-query` applies the KB's LLM re-ranker too, when no reranker
  connection is in play: `reranked`, `before`/`after`, plus `llmRerankModelConfigId` and `weakHit`.
  `rerankerId: "none"` still forces plain retrieval.

## Re-rankers (SPI)

The re-ranker SPI is LangChain4j's `ScoringModel`. Every implementation plugs into the same
`ReRankingContentAggregator` path (`RerankingContentRetriever`), which re-ranks
`rerankCandidates` → `rerankKeepTop`. If the re-ranker fails at runtime, the turn falls back to
retrieval order.

- **Reranker connections**: Cohere, Jina, Voyage, Vertex AI, watsonx, local ONNX and the custom
  endpoint. Unchanged.
- **Custom endpoint response shapes** (`RerankResponseParser`). All of these are accepted:
  - the platform's `{"scores": [...]}`;
  - Cohere and Jina `{"results": [{"index", "relevance_score"}]}`, which may be truncated by
    `top_n`. Missing documents sort last.
  - Hugging Face TEI's top-level `[{"index", "score"}]`.

  The new optional connection field `requestFormat: tei` sends TEI's `{"query", "texts"}` body
  instead of `{"query", "documents", "model"}`.
- **LLM listwise re-ranker** (`retrieval.llmRerankModelConfigId`, class `LlmListwiseScoringModel`):
  - One chat call sees the question and the numbered candidates (each truncated to 1200 chars) and
    answers `{"ranking": [3, 1, 2]}`.
  - Position becomes the score: `1 − rank/n`. Omitted passages score 0.
  - The default candidate pool is 20 instead of 50.
  - The model is resolved in the KB's environment exactly like a chat turn
    (`UtilityChatModelService.chatModel`). It may be any chat model, a reasoning one included: it is
    named explicitly.
  - **Fails open.** A model error or an unreadable answer keeps the retrieval order. A model that
    isn't usable in the environment means no re-ranking.

## Agent runtime options (`runtime.retrieval`)

An agent can set retrieval options for every knowledge base it uses, in agent.yaml's `runtime:` block,
the API's `runtime` field and the agent page's Runtime card (`AgentRuntimeOptions` → `RetrievalRuntimeOptions`):

```yaml
runtime:
  retrieval:
    queryTransform:
      enabled: true
      modelConfig: small-chat     # optional chat model config slug or id; omitted = the project's utility model
      historyTurns: 3             # optional, 1..20 (default 3)
    minRelevance: 0.3             # 0..1
    weakHitThreshold: 0.5         # 0..1
    llmRerankModelConfigId: reranker-chat   # chat model config slug or id
```

Validation errors are 400 `field: runtime.retrieval.<path>` (unknown key, a score outside 0..1, a
model that isn't a chat model config of the agent's project, `historyTurns` outside 1..20). `retrieval: {}`
is dropped. Model references (`queryTransform.modelConfig`, `llmRerankModelConfigId`) accept a slug or an
id on save and are stored as ids; agent.yaml carries slugs, mapped back to ids on sync
(`RuntimeOptionsInput.MODEL_REF_PATHS`).

**Precedence** for `minRelevance`, `weakHitThreshold` and the re-ranker: **agent KB grant override >
agent runtime > KB** (`RetrievalSettingsResolver.withAgentRuntime` lays the runtime values over the KB
config, then the usual grant-override resolution runs). The agent's `llmRerankModelConfigId` replaces
the KB's re-ranker, connection or LLM (with the LLM candidate pool default); a grant `rerankerId`
(`"none"` or a connection) still wins over it.

**`queryTransform`** plugs `ContextualQueryTransformer` (via `QueryTransformService`) into the turn's
retrieval augmentor in place of `CompressingQueryTransformer`, so the turn's own (possibly large) model
is not used for the rewrite:
- only when the agent has usable knowledge bases and is not a direct-tool agent;
- model: `modelConfig` when usable in the environment, else the project's utility model; none usable
  (or any error resolving it) → the default compressing transformer;
- fails open at query time: a model error, blank or over-long answer, or any exception keeps the
  original query;
- traced: a `CHAIN` span `retrieval.query_transform` (parented on the turn's AGENT span) with
  `input.value` = the user's query, `output.value` = the search query,
  `retrieval.query_transform.rewritten` and `retrieval.query_transform.failed`; the rewrite model's
  LLM span nests under it (`TracingQueryTransformer`).

## Query transformation (building block)

`ContextualQueryTransformer` (`platform-langchain4j`) and `QueryTransformService`
(`platform-application`) rewrite a follow-up message into a standalone search query.

- **Input.** They use the last N turns (default 3).
- **Model.** The named model config, else the project's utility model (explicit project setting, else
  the cheapest non-reasoning chat model; see docs/transcript-translation.md "Utility model").
- **Fail-open.** With no history there is no model call. An error, a blank answer or an answer over
  500 chars returns the original query.
- **Wiring.** The agent-level `runtime.retrieval.queryTransform` option plugs this transformer into
  the retrieval augmentor (above).

## The environment's knowledge base

An environment has at most one KB. `GET /api/v1/environments/{envId}/knowledge-base` returns it, or
200 with the JSON body `null` when there is none yet (a normal state, so pages log no 404; an unknown
environment is still 404 `NOT_FOUND`). That read never creates a KB: like every definition, a KB only
comes from a write, here the explicit `POST /api/v1/environments/{envId}/knowledge-bases` (a kb.yaml
commit, a pull request on a protected branch, or the virtual repository of a gitless project). The UI
shows an empty state with a "Create knowledge base" button for an environment without one.

## Sources in kb.yaml, and uploaded files

A KB's sources are part of its definition: kb.yaml `sources:` is a list of
`{type: url, uri}`, `{type: git_file, uri}` and `{type: upload, name, sha256}`. A KB with no sources is
written `sources: {}` (declared empty: a sync removes every source row). An absent key, a legacy
`sources: []` or a legacy list of strings is "undeclared" and leaves the rows alone. The sources API
(`/api/v1/knowledge-bases/{kbId}/sources[...]`, `KbSourceService`) writes through the same change path
as every other definition edit (`KnowledgeBaseSourcesWriter.proposeKnowledgeBaseSourcesChange`):

- **Gitless project:** kb.yaml is committed to the project's virtual repository (docs/gitless.md), then
  the row changes; the version token is the file's blob sha, as in git.
- **Git, unprotected branch:** kb.yaml is committed first (base = the KB's anchored blob sha); the row
  changes after the commit (201 / 200 / 204).
- **Git, protected branch:** a pull request (202, `Location` / `X-Pending-Pr-Url`, no body). No row
  changes and the KB shows `pendingPrUrl`; the merge sync reconciles the rows (`KbSourceReconciler`).
- **kb.yaml changed underneath:** 409 `STALE_BASE`, nothing changes.
- A source already listed (same type + uri / file name) is a 400 on `uri`.

**Uploaded files.** git never holds an upload's bytes, only its stored file name and the sha256 of its
bytes. The bytes live in the platform's upload store (`kb.uploads.dir`): the KB's own copy at
`<dir>/<kbId>/<stored name>`, plus a content-addressed blob at `<dir>/blobs/<projectId>/<sha256>`,
written on upload (and backfilled on reindex for older uploads). An upload's `kb_sources.checksum` is
that byte hash (URL / git-file sources keep the hash of their extracted text). When a fork, a gitless
merge or a git sync lists an upload whose file isn't in the target KB's directory, it is restored from
the blob (re-hashed first), so a declared upload isn't silently dropped. The stored name is
`<uuid>-<file name>`; the API's `KbSourceView.displayName` (and the UI) shows the name it was uploaded
under, without that prefix (with characters outside `A-Za-z0-9._-` replaced by `_`). Limits:

- Blobs are per project: environments of one project share them; another project can't pull a file
  in by naming its hash. A repository copied to another platform instance or project has no blobs, so
  its uploads are reported as skipped by the sync (re-upload them).
- An upload made before blobs existed has no checksum and no blob until its next reindex or fork copy.
- Blobs are never deleted with a KB (a later merge may still need them). A daily garbage collector
  (`kb.uploads.blob-gc.*`: `enabled`, `cron` default `0 30 3 * * *`, `grace-period` default `P7D`)
  deletes a blob only when no `kb_sources.checksum` in any environment of the project, no gitless
  fork snapshot and no `kb.yaml` on any environment branch (repo-backed projects) references it, and
  it is older than the grace period. A project is skipped entirely when a branch or kb.yaml can't be
  read or a knowledge base change is pending in a pull request. Dry run (ADMIN):
  `GET /api/v1/projects/{projectId}/upload-blobs/gc-report`.
- An upload proposed as a pull request keeps its file in the KB's directory, so the merge sync finds
  it; a stale or failed proposal deletes that file again (the blob stays).

## Tests

- `RetrievalFusionAndRelevanceTest`: normalisation, `minRelevance`, RRF, the hybrid fail-open and
  `weak_hit`.
- `LlmRerankAndQueryTransformTest`: ranking parsing and fail-open, and the query-rewrite fail-open.
- `RerankResponseParserTest`: the platform, Cohere, Jina and TEI response shapes.
- `HybridRetrievalIT`: a real pgvector database, covering keyword search, filter, stemming, the
  unchanged vector mode, a keyword-only hit and a store without keyword search.
- `HybridRetrievalSettingsTest`: precedence, validation and the kb.yaml round trip.
- `QueryTransformServiceTest` and `RetrievalSourcePayloadTest`.
- `AgentRetrievalRuntimeTest`: runtime-option parsing, grant > runtime > KB precedence, the query
  rewrite plugged in (utility model default) and its fail-open cases.
- `AgentQueryTransformAugmentorTest` (langchain4j): the agent transformer replaces the compressing one,
  and a throwing rewrite searches with the original query.
