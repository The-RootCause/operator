import { describe, expect, test } from 'bun:test';
import { BRAND_KEYS, MONOGRAM_PROVIDERS, hasBrandLogo } from './brands';
import { LETTER_ONLY_PROVIDERS, PROVIDER_TILE_KEYS } from './provider-tile';
import { FAMILY_ICONS } from './model-icon';
import { MODEL_FAMILIES } from './model-family';

/**
 * Backend provider enums, copied from the Java sources (update when they change):
 *   platform-domain Provider + LanguageModelProviders presets, RerankerProvider,
 *   VectorDatabaseProvider, ObservabilityPreset (ids upper-cased), GitProvider, SSO presets.
 */
const BACKEND = {
  languageModel: [
    'OPENAI',
    'ANTHROPIC',
    'AZURE_OPENAI',
    'BEDROCK',
    'OLLAMA',
    'OPENAI_COMPATIBLE',
    'VERTEX_AI',
    'GOOGLE_AI_GEMINI',
    'MISTRAL_AI',
    'HUGGING_FACE',
    'WATSONX',
    'GROQ',
    'DEEPSEEK',
    'TOGETHER',
    'OPENROUTER',
    'FIREWORKS',
    'GITHUB_MODELS'
  ],
  reranker: [
    'COHERE',
    'VOYAGE',
    'JINA',
    'CUSTOM_HTTP',
    'ONNX_LOCAL',
    'VERTEX_AI',
    'WATSONX',
    'XINFERENCE'
  ],
  vectorDatabase: [
    'PGVECTOR_BUILTIN',
    'PINECONE',
    'QDRANT',
    'WEAVIATE',
    'PGVECTOR',
    'ASTRA_DB',
    'AZURE_AI_SEARCH',
    'AZURE_COSMOS_MONGO_VCORE',
    'AZURE_COSMOS_NOSQL',
    'CASSANDRA',
    'CHROMA',
    'CLICKHOUSE',
    'COHERENCE',
    'COUCHBASE',
    'DUCKDB',
    'ELASTICSEARCH',
    'INFINISPAN',
    'MARIADB',
    'MILVUS',
    'MONGODB_ATLAS',
    'NEO4J',
    'OPENSEARCH',
    'ORACLE',
    'REDIS',
    'TABLESTORE',
    'VESPA'
  ],
  observability: ['BRAINTRUST', 'PHOENIX', 'ARIZE', 'LANGFUSE', 'HONEYCOMB', 'DATADOG', 'OTLP'],
  git: ['GITHUB', 'GITLAB', 'GITEA'],
  sso: ['OKTA', 'ENTRA_ID', 'GOOGLE_WORKSPACE', 'AUTH0', 'KEYCLOAK', 'AUTHENTIK', 'OIDC', 'SAML']
};

/**
 * Providers allowed to render as a monogram / letters: none. Marks missing from @lobehub/icons and
 * Simple Icons come from the vendors' official GitHub orgs (`brands.vendor.ts`); SAML (a protocol)
 * uses a neutral glyph.
 */
const NO_LICENSED_MARK = new Set<string>([]);

describe('BrandIcon coverage', () => {
  for (const [group, providers] of Object.entries(BACKEND)) {
    test(`${group}: every provider has a spec and a real logo unless allowlisted`, () => {
      for (const p of providers) {
        expect(BRAND_KEYS).toContain(p);
        expect(`${p}:${hasBrandLogo(p)}`).toBe(`${p}:${!NO_LICENSED_MARK.has(p)}`);
      }
    });
  }

  test('monogram list is exactly the allowlist', () => {
    expect([...MONOGRAM_PROVIDERS].toSorted()).toEqual([...NO_LICENSED_MARK].toSorted());
  });
});

describe('ProviderTile coverage (Models & data / observability tiles)', () => {
  const tiled = [
    ...BACKEND.languageModel,
    ...BACKEND.reranker,
    ...BACKEND.vectorDatabase,
    ...BACKEND.observability
  ];
  test('every connection / observability provider has a tile spec', () => {
    for (const p of tiled) expect(PROVIDER_TILE_KEYS).toContain(p);
  });
  test('letters-only tiles are exactly the no-licensed-mark allowlist', () => {
    expect([...LETTER_ONLY_PROVIDERS].toSorted()).toEqual([...NO_LICENSED_MARK].toSorted());
  });
});

describe('ModelIcon families', () => {
  test('every model family has a logo', () => {
    for (const f of MODEL_FAMILIES) {
      const spec = FAMILY_ICONS[f];
      expect('vendor' in spec ? spec.vendor : spec.Icon).toBeDefined();
    }
  });
});
