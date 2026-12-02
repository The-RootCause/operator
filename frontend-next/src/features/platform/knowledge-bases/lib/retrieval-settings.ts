// KB retrieval settings edited in the Settings modal (docs/retrieval.md): search mode (vector |
// hybrid), the minimum normalised relevance, the LLM re-ranker and the keyword language. The
// backend's `PUT .../changes` replaces the whole stored `retrieval` object, so edits are merged into
// the STORED object (`retrieval.config`, no defaults filled in) — never into the effective view,
// which would pin today's defaults (topK 5, minScore 0.6, a reranker's candidate pool) as explicit
// values. Pure, framework-free.

export type RetrievalMode = 'vector' | 'hybrid';

/** `KnowledgeBaseDetail.retrieval` as the backend now returns it (the OpenAPI snapshot predates the new fields). */
export interface KbRetrievalView {
  topK?: number;
  minScore?: number;
  rerankerId?: string | null;
  rerankCandidates?: number;
  rerankKeepTop?: number;
  rerankMinScore?: number | null;
  mode?: RetrievalMode;
  minRelevance?: number | null;
  llmRerankModelConfigId?: string | null;
  keywordLanguage?: string;
  /** Weak-match threshold (default 0.5). */
  weakHitThreshold?: number;
  /** False when the KB's vector store isn't Postgres: hybrid then runs vector-only. */
  hybridSupported?: boolean;
  /** The stored `retrieval` object exactly as saved. */
  config?: Record<string, unknown> | null;
}

export interface RetrievalEdits {
  mode: RetrievalMode;
  minRelevance: number | null;
  llmRerankModelConfigId: string | null;
  keywordLanguage: string;
  /** null = the default (0.5). */
  weakHitThreshold: number | null;
}

export const DEFAULT_WEAK_HIT_THRESHOLD = 0.5;

/** Postgres text-search configurations the backend accepts (`KeywordSearch.LANGUAGES`), most useful first. */
export const KEYWORD_LANGUAGES: { value: string; label: string }[] = [
  { value: 'simple', label: 'Any language (no stemming)' },
  ...[
    'arabic', 'armenian', 'basque', 'catalan', 'danish', 'dutch', 'english', 'finnish', 'french', 'german', 'greek',
    'hindi', 'hungarian', 'indonesian', 'irish', 'italian', 'lithuanian', 'nepali', 'norwegian', 'portuguese',
    'romanian', 'russian', 'serbian', 'spanish', 'swedish', 'tamil', 'turkish', 'yiddish'
  ].map((value) => ({ value, label: value[0].toUpperCase() + value.slice(1) }))
];

export function editsFromView(view: KbRetrievalView | null | undefined): RetrievalEdits {
  return {
    mode: view?.mode === 'hybrid' ? 'hybrid' : 'vector',
    minRelevance: typeof view?.minRelevance === 'number' ? view.minRelevance : null,
    llmRerankModelConfigId: view?.llmRerankModelConfigId ?? null,
    keywordLanguage: view?.keywordLanguage || 'simple',
    weakHitThreshold:
      typeof view?.weakHitThreshold === 'number' && view.weakHitThreshold !== DEFAULT_WEAK_HIT_THRESHOLD ? view.weakHitThreshold : null
  };
}

export function retrievalEditsEqual(a: RetrievalEdits, b: RetrievalEdits): boolean {
  return (
    a.mode === b.mode &&
    a.minRelevance === b.minRelevance &&
    a.llmRerankModelConfigId === b.llmRerankModelConfigId &&
    a.keywordLanguage === b.keywordLanguage &&
    a.weakHitThreshold === b.weakHitThreshold
  );
}

/**
 * The full `retrieval` object to PUT: the stored object with the edited keys set — or removed
 * when back at their default (vector, no floor, no LLM re-ranker, `simple`, weak-match 0.5), so an untouched KB
 * keeps an identical kb.yaml. Every other stored key (topK, rerankerId, …) is kept as is.
 */
export function buildRetrievalPayload(stored: Record<string, unknown> | null | undefined, edits: RetrievalEdits): Record<string, unknown> {
  const out: Record<string, unknown> = { ...stored };
  const set = (key: string, value: unknown, isDefault: boolean) => {
    if (isDefault) delete out[key];
    else out[key] = value;
  };
  set('mode', edits.mode, edits.mode === 'vector');
  set('minRelevance', edits.minRelevance, edits.minRelevance == null);
  set('llmRerankModelConfigId', edits.llmRerankModelConfigId, !edits.llmRerankModelConfigId);
  set('keywordLanguage', edits.keywordLanguage, !edits.keywordLanguage || edits.keywordLanguage === 'simple');
  set(
    'weakHitThreshold',
    edits.weakHitThreshold,
    edits.weakHitThreshold == null || edits.weakHitThreshold === DEFAULT_WEAK_HIT_THRESHOLD
  );
  return out;
}
