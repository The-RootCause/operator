/**
 * `<ProviderTile provider='QDRANT' size={32} />` — the coloured provider square used on the Models &
 * data pages: a brand-coloured rounded square with the
 * provider's real logo in white when a clean monochrome mark exists, otherwise
 * letters (fixed per provider rather than invented: Pinecone "P", Weaviate "W").
 *
 * Sizes / radii / letter sizes are fixed values: 32px tile → 8px radius, 14px/600
 * letters (catalog cards, Connected table); 30px → 7px, 13px (wizard header); 20px → 5px, 11px
 * (fallback / embedding selects). Other sizes interpolate on the same semantic radius scale.
 *
 * `variant='letters'` forces the letters even when a logo exists, so both options can be shown
 * side by side.
 *
 * Logo sources (bundled, no runtime fetch): `@lobehub/icons` Mono components (MIT, © LobeHub) and
 * Simple Icons path data in `./brands.generated.ts` (CC0-1.0), plus vendor marks from each vendor's
 * official GitHub org in `./brands.vendor.ts` (Pinecone, Weaviate, Chroma, Oracle, Infinispan, Arize,
 * Phoenix, Honeycomb). Logos are trademarks of their owners, used only to identify the integration.
 *
 * COLOUR EXCEPTION (documented in frontend-next/CLAUDE.md's theme rule): the brand background hex
 * values below are third-party/design brand colours, the only colour literals allowed outside
 * `src/styles/theme.css` besides `./brands.tsx` / `./brands.generated.ts`. Design providers use the
 * exact hex read from the design bundle; the extra (non-design) providers use the brand's own
 * primary colour (LobeHub `COLOR_PRIMARY` / Simple Icons hex), falling back to ink for white/near-
 * white brands. Neutral tiles (OpenAI-compatible, Custom endpoint) use theme tokens.
 */
import * as React from 'react';
import AnthropicMono from '@lobehub/icons/es/Anthropic/components/Mono';
import AzureMono from '@lobehub/icons/es/Azure/components/Mono';
import AzureAIMono from '@lobehub/icons/es/AzureAI/components/Mono';
import BedrockMono from '@lobehub/icons/es/Bedrock/components/Mono';
import CohereMono from '@lobehub/icons/es/Cohere/components/Mono';
import FireworksMono from '@lobehub/icons/es/Fireworks/components/Mono';
import DeepSeekMono from '@lobehub/icons/es/DeepSeek/components/Mono';
import GeminiMono from '@lobehub/icons/es/Gemini/components/Mono';
import GithubMono from '@lobehub/icons/es/Github/components/Mono';
import GroqMono from '@lobehub/icons/es/Groq/components/Mono';
import HuggingFaceMono from '@lobehub/icons/es/HuggingFace/components/Mono';
import IBMMono from '@lobehub/icons/es/IBM/components/Mono';
import JinaMono from '@lobehub/icons/es/Jina/components/Mono';
import LangfuseMono from '@lobehub/icons/es/Langfuse/components/Mono';
import MistralMono from '@lobehub/icons/es/Mistral/components/Mono';
import OllamaMono from '@lobehub/icons/es/Ollama/components/Mono';
import OpenAIMono from '@lobehub/icons/es/OpenAI/components/Mono';
import OpenRouterMono from '@lobehub/icons/es/OpenRouter/components/Mono';
import TogetherMono from '@lobehub/icons/es/Together/components/Mono';
import VertexAIMono from '@lobehub/icons/es/VertexAI/components/Mono';
import VoyageMono from '@lobehub/icons/es/Voyage/components/Mono';
import XinferenceMono from '@lobehub/icons/es/Xinference/components/Mono';
import { cn } from '@/lib/utils';
import { Icon, type GlyphName } from '@/components/icons';
import { SIMPLE_BRAND_GLYPHS, type SimpleBrandSlug } from './brands.generated';
import { VendorGlyph } from './brands';
import type { VendorMarkSlug } from './brands.vendor';

type MonoIcon = React.ComponentType<{ size?: number | string; className?: string; style?: React.CSSProperties }>;

interface TileSpec {
  name: string;
  /** Design letters (also the fallback when there is no logo). */
  letters: string;
  /** Brand background (hex — see COLOUR EXCEPTION). Absent → neutral token tile. */
  bg?: string;
  /** `vendor`: a mark from `./brands.vendor.ts`, white like the others unless `colour` (brand fills on a neutral tile). */
  logo?: { lobe: MonoIcon } | { simple: SimpleBrandSlug } | { vendor: VendorMarkSlug; colour?: boolean };
  /** Neutral tiles: an `@/components/icons` glyph instead of letters (design: dns / http). */
  glyph?: GlyphName;
  /** Letter size multiplier (design: "pg" is 13px at 32px, everything else 14px). */
  letterScale?: number;
  /** Logo size relative to the tile (some marks have more built-in padding than others). */
  logoScale?: number;
}

// Design colours (exact, from the design's computed styles).
const INK = '#0E1A2B';
const TILES: Record<string, TileSpec> = {
  // ---- language models (design) ----
  OPENAI: { name: 'OpenAI', letters: 'O', bg: INK, logo: { lobe: OpenAIMono } },
  ANTHROPIC: { name: 'Anthropic', letters: 'A', bg: '#C9643B', logo: { lobe: AnthropicMono } },
  AZURE_OPENAI: { name: 'Azure OpenAI', letters: 'Az', bg: '#1D5FD6', logo: { lobe: AzureMono } },
  BEDROCK: { name: 'Amazon Bedrock', letters: 'B', bg: '#E8590C', logo: { lobe: BedrockMono } },
  VERTEX_AI: { name: 'Google Vertex AI', letters: 'V', bg: '#3F7D5A', logo: { lobe: VertexAIMono } },
  OPENAI_COMPATIBLE: { name: 'OpenAI-compatible', letters: 'OC', glyph: 'dns' },
  // ---- rerankers (design) ----
  COHERE: { name: 'Cohere', letters: 'C', bg: '#5B4BC4', logo: { lobe: CohereMono } },
  VOYAGE: { name: 'Voyage AI', letters: 'Vo', bg: INK, logo: { lobe: VoyageMono } },
  JINA: { name: 'Jina', letters: 'J', bg: '#B4410A', logo: { lobe: JinaMono } },
  CUSTOM_HTTP: { name: 'Custom endpoint', letters: 'H', glyph: 'http' },
  // ---- vector databases (design) ----
  PINECONE: { name: 'Pinecone', letters: 'P', bg: INK, logo: { vendor: 'pinecone' }, logoScale: 0.6 },
  QDRANT: { name: 'Qdrant', letters: 'Q', bg: '#B3372B', logo: { simple: 'qdrant' } },
  WEAVIATE: { name: 'Weaviate', letters: 'W', bg: '#3F7D5A', logo: { vendor: 'weaviate' }, logoScale: 0.66 },
  PGVECTOR: { name: 'Postgres pgvector', letters: 'pg', bg: '#1D5FD6', logo: { simple: 'postgresql' }, letterScale: 13 / 14 },
  PGVECTOR_BUILTIN: { name: 'Built-in pgvector', letters: 'pg', bg: '#1D5FD6', logo: { simple: 'postgresql' }, letterScale: 13 / 14 },
  // ---- extras the backend catalog adds (not in the design; brand primaries) ----
  OLLAMA: { name: 'Ollama', letters: 'Ol', bg: INK, logo: { lobe: OllamaMono } },
  GOOGLE_AI_GEMINI: { name: 'Google AI Gemini', letters: 'G', bg: '#1A73E8', logo: { lobe: GeminiMono } },
  MISTRAL: { name: 'Mistral', letters: 'M', bg: '#FA520F', logo: { lobe: MistralMono } },
  MISTRAL_AI: { name: 'Mistral AI', letters: 'M', bg: '#FA520F', logo: { lobe: MistralMono } },
  FIREWORKS: { name: 'Fireworks AI', letters: 'Fw', bg: '#5019C5', logo: { lobe: FireworksMono } },
  TOGETHER: { name: 'Together AI', letters: 'To', bg: '#0F6FFF', logo: { lobe: TogetherMono } },
  HUGGING_FACE: { name: 'Hugging Face', letters: 'HF', bg: '#FF9D00', logo: { lobe: HuggingFaceMono } },
  WATSONX: { name: 'IBM watsonx', letters: 'wx', bg: '#0F62FE', logo: { lobe: IBMMono } },
  GITHUB_MODELS: { name: 'GitHub Models', letters: 'GH', bg: INK, logo: { lobe: GithubMono } },
  GROQ: { name: 'Groq', letters: 'Gq', bg: '#F55036', logo: { lobe: GroqMono } },
  DEEPSEEK: { name: 'DeepSeek', letters: 'DS', bg: '#4D6BFE', logo: { lobe: DeepSeekMono } },
  OPENROUTER: { name: 'OpenRouter', letters: 'OR', bg: '#6467F2', logo: { lobe: OpenRouterMono } },
  XINFERENCE: { name: 'Xinference', letters: 'X', bg: '#781FF5', logo: { lobe: XinferenceMono } },
  ONNX_LOCAL: { name: 'ONNX local', letters: 'On', bg: '#5A5A5A', logo: { simple: 'onnx' } },
  MILVUS: { name: 'Milvus', letters: 'Mv', bg: '#00A1EA', logo: { simple: 'milvus' } },
  // Chroma's mark is three overlapping colours: kept in colour on a neutral tile.
  CHROMA: { name: 'Chroma', letters: 'Ch', logo: { vendor: 'chroma', colour: true }, logoScale: 0.7 },
  ELASTICSEARCH: { name: 'Elasticsearch', letters: 'E', bg: '#005571', logo: { simple: 'elasticsearch' } },
  OPENSEARCH: { name: 'OpenSearch', letters: 'OS', bg: '#005EB8', logo: { simple: 'opensearch' } },
  REDIS: { name: 'Redis', letters: 'R', bg: '#D82C20', logo: { simple: 'redis' } },
  MONGODB_ATLAS: { name: 'MongoDB Atlas', letters: 'Mo', bg: '#47A248', logo: { simple: 'mongodb' } },
  AZURE_AI_SEARCH: { name: 'Azure AI Search', letters: 'Az', bg: '#0078D4', logo: { lobe: AzureAIMono } },
  AZURE_COSMOS_MONGO_VCORE: { name: 'Azure Cosmos DB for MongoDB', letters: 'Cm', bg: '#0078D4', logo: { lobe: AzureMono } },
  AZURE_COSMOS_NOSQL: { name: 'Azure Cosmos DB for NoSQL', letters: 'Cn', bg: '#0078D4', logo: { lobe: AzureMono } },
  CASSANDRA: { name: 'Apache Cassandra', letters: 'Ca', bg: '#1287B1', logo: { simple: 'apachecassandra' } },
  ASTRA_DB: { name: 'Astra DB', letters: 'As', bg: INK, logo: { simple: 'datastax' } },
  CLICKHOUSE: { name: 'ClickHouse', letters: 'CH', bg: '#151515', logo: { simple: 'clickhouse' } },
  COUCHBASE: { name: 'Couchbase', letters: 'Cb', bg: '#EA2328', logo: { simple: 'couchbase' } },
  DUCKDB: { name: 'DuckDB', letters: 'Dk', bg: '#000000', logo: { simple: 'duckdb' } },
  INFINISPAN: { name: 'Infinispan', letters: 'If', bg: '#FF6500', logo: { vendor: 'infinispan' } },
  MARIADB: { name: 'MariaDB', letters: 'Mb', bg: '#003545', logo: { simple: 'mariadb' } },
  NEO4J: { name: 'Neo4j', letters: 'N4', bg: '#4581C3', logo: { simple: 'neo4j' } },
  COHERENCE: { name: 'Oracle Coherence', letters: 'Co', bg: '#C74634', logo: { vendor: 'oracle' }, logoScale: 0.66 },
  ORACLE: { name: 'Oracle Database', letters: 'Or', bg: '#C74634', logo: { vendor: 'oracle' }, logoScale: 0.66 },
  TABLESTORE: { name: 'Tablestore', letters: 'Ts', bg: '#FF6A00', logo: { simple: 'alibabacloud' } },
  VESPA: { name: 'Vespa', letters: 'Ve', bg: '#61D790', logo: { simple: 'vespa' } },
  // ---- observability destinations (project Integrations; keyed by the upper-cased preset id) ----
  BRAINTRUST: { name: 'Braintrust', letters: 'Bt', bg: INK, logo: { simple: 'braintrust' } },
  // Arize / Phoenix / Honeycomb: vendor marks from their official GitHub orgs (./brands.vendor.ts).
  PHOENIX: { name: 'Arize Phoenix', letters: 'Px', bg: '#6B4EFF', logo: { vendor: 'phoenix' }, logoScale: 0.66 },
  ARIZE: { name: 'Arize AX', letters: 'Ax', bg: '#6B4EFF', logo: { vendor: 'arize' } },
  LANGFUSE: { name: 'Langfuse', letters: 'Lf', bg: '#1B1917', logo: { lobe: LangfuseMono }, logoScale: 0.62 },
  HONEYCOMB: { name: 'Honeycomb', letters: 'Hc', bg: '#01487B', logo: { vendor: 'honeycomb' } },
  DATADOG: { name: 'Datadog', letters: 'Dd', bg: '#632CA6', logo: { simple: 'datadog' }, logoScale: 0.62 },
  OTLP: { name: 'OpenTelemetry (OTLP)', letters: 'OT', bg: '#425CC7', logo: { simple: 'opentelemetry' } }
};

/** Providers rendered with letters even in `logo` mode (no mark bundled) — pinned empty by `brands.test.ts`. */
export const LETTER_ONLY_PROVIDERS = Object.entries(TILES)
  .filter(([, t]) => !t.logo && !t.glyph)
  .map(([k]) => k);

export const PROVIDER_TILE_KEYS = Object.keys(TILES);

function initials(provider: string) {
  const parts = provider.split(/[_\s-]+/).filter(Boolean);
  if (parts.length > 1) return parts[0][0] + parts[1][0].toLowerCase();
  return provider.charAt(0) + provider.charAt(1).toLowerCase();
}

/** Display name for a provider enum (`QDRANT` → "Qdrant"). */
export function providerName(provider: string) {
  return TILES[provider]?.name ?? provider.charAt(0) + provider.slice(1).toLowerCase().replace(/_/g, ' ');
}

function radiusFor(size: number) {
  if (size <= 22) return 'rounded-badge'; // 20 → 5
  if (size <= 28) return 'rounded-nav'; // 26–28 → 6
  if (size <= 30) return 'rounded-button'; // 30 → 7
  if (size <= 36) return 'rounded-input'; // 32 → 8
  if (size <= 40) return 'rounded-tile'; // 40 → 10
  return 'rounded-avatar';
}

/** Design letter px by tile size: 20→11, 30→13, 32→14. */
function letterPx(size: number) {
  if (size <= 20) return 11;
  if (size <= 30) return 13;
  return Math.round((size * 14) / 32);
}

export interface ProviderTileProps {
  /** Backend provider enum (`OPENAI`, `QDRANT`, …). Unknown providers get a neutral 2-letter tile. */
  provider: string;
  /** Tile px (design: 32 catalog/table, 30 wizard header, 20 inside selects). */
  size?: number;
  /** `logo` (default): real white logo when available. `letters`: always the design's letters. */
  variant?: 'logo' | 'letters';
  className?: string;
}

export function ProviderTile({ provider, size = 32, variant = 'logo', className }: ProviderTileProps) {
  const spec: TileSpec = TILES[provider] ?? { name: providerName(provider), letters: initials(provider) };
  const neutral = !spec.bg;
  const fontPx = Math.round(letterPx(size) * (spec.letterScale ?? 1));
  const FONT_TOKENS: Record<number, string> = { 11: 'var(--font-size-caption)', 13: 'var(--font-size-body)', 14: 'var(--font-size-sm)' };

  let content: React.ReactNode;
  if (spec.glyph) {
    content = <Icon name={spec.glyph} size={Math.round((size * 19) / 32)} />;
  } else if (variant === 'logo' && spec.logo) {
    const px = Math.round(size * (spec.logoScale ?? 0.56));
    if ('vendor' in spec.logo) {
      content = <VendorGlyph slug={spec.logo.vendor} size={px} mono={!spec.logo.colour} />;
    } else if ('lobe' in spec.logo) {
      const Mono = spec.logo.lobe;
      content = <Mono size={px} />;
    } else {
      const g = SIMPLE_BRAND_GLYPHS[spec.logo.simple];
      content = (
        <svg viewBox='0 0 24 24' width={px} height={px} aria-hidden focusable='false' fill='currentColor'>
          <path d={g.path} />
        </svg>
      );
    }
  } else {
    content = spec.letters;
  }

  return (
    <span
      role='img'
      aria-label={spec.name}
      title={spec.name}
      data-provider={provider}
      className={cn(
        'inline-flex shrink-0 items-center justify-center leading-none font-semibold',
        radiusFor(size),
        neutral
          ? 'bg-segmented-track text-ink-2'
          : // brand tiles: white mark; a hairline ring in dark mode keeps ink tiles visible on dark cards
            'text-primary-foreground dark:ring-border-strong dark:ring-1 dark:ring-inset',
        className
      )}
      style={{ width: size, height: size, fontSize: FONT_TOKENS[fontPx] ?? fontPx, ...(neutral ? null : { backgroundColor: spec.bg }) }}
    >
      {content}
    </span>
  );
}
