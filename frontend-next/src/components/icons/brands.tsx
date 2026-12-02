/**
 * Brand logos for integration providers — THE one module for third-party marks
 * (`<BrandIcon provider='QDRANT' size={24} />`), keyed by the backend's provider enum values
 * (`docs/integrations-contract.md`: LANGUAGE_MODEL / VECTOR_DATABASE / RERANKER providers, plus the
 * language-model presets GROQ/DEEPSEEK/TOGETHER/OPENROUTER/FIREWORKS/GITHUB_MODELS), the
 * observability presets (upper-cased ids: BRAINTRUST, PHOENIX, ARIZE, LANGFUSE, …), the git
 * providers (GITHUB, GITLAB, GITEA) and the SSO presets' ids (OKTA, ENTRA_ID, GOOGLE_WORKSPACE,
 * AUTH0, KEYCLOAK, AUTHENTIK, OIDC, SAML), third-party services matched from URLs / key names
 * (`./service-brand.ts`: STRIPE, SLACK, JIRA, ...) and type marks (MCP, JAVASCRIPT, JAVA, SOCKET_IO,
 * FILE_MARKDOWN/JSON/YAML/HTML, rendered by `./type-icons.tsx`). Model ids get their model-family logo from
 * `./model-icon.tsx` (`<ModelIcon model='llama3.1:8b' provider='OLLAMA' />`), which falls back to
 * this module. The coloured design tiles of the Models & data pages live in `./provider-tile.tsx`.
 *
 * Sources, all bundled offline (no CDN, no runtime fetch, no image files in the repo):
 *   - `@lobehub/icons` 5.16.0 (MIT, © LobeHub) — AI-provider and model-family marks. Deep-imported
 *     per component (`es/<Brand>/components/{Mono,Color}`), which are plain SVG React components;
 *     never the package barrel.
 *   - Simple Icons (CC0-1.0) — databases / IdPs / observability / git hosts. Only the needed paths
 *     are extracted into `./brands.generated.ts` by `bun run icons:brands`; the package itself is a
 *     devDependency.
 *   - Vendor marks neither package carries (Pinecone, Weaviate, Chroma, Oracle, Infinispan, Arize,
 *     Phoenix, Honeycomb, Nomic, Mixedbread, Slack, Twilio, Salesforce): path data extracted from the SVG each vendor
 *     publishes in its own official GitHub org, kept in `./brands.vendor.ts` (source URL per
 *     entry). Hand-maintained: to refresh one, download the vendor SVG outside the repo and copy
 *     only its path data / viewBox; never commit the downloaded file.
 *   - Monogram tile (initials on a tokenized surface) for unknown providers only —
 *     `MONOGRAM_PROVIDERS` is pinned empty in `brands.test.ts`.
 *
 * Logos and brand names are trademarks of their respective owners; they're used only to identify
 * the integration and imply no endorsement.
 *
 * COLOUR EXCEPTION: brand hex colours are the only colour literals allowed outside
 * `src/styles/theme.css`. They live here and in `./brands.generated.ts` / `./brands.vendor.ts` / `./provider-tile.tsx`
 * (and inside the LobeHub Color components) and nowhere else. Dark mode: monochrome-black marks
 * (OpenAI, Anthropic, Ollama, Jina, Voyage, GitHub, …) render in `currentColor` (ink token), and
 * Simple Icons marks whose brand hex is too dark to read on a dark surface switch to the ink token
 * under `.dark` (see `isDarkHex`).
 */
import * as React from 'react';
import AnthropicMono from '@lobehub/icons/es/Anthropic/components/Mono';
import AwsColor from '@lobehub/icons/es/Aws/components/Color';
import CloudflareColor from '@lobehub/icons/es/Cloudflare/components/Color';
import FigmaColor from '@lobehub/icons/es/Figma/components/Color';
import MakeColor from '@lobehub/icons/es/Make/components/Color';
import MCPMono from '@lobehub/icons/es/MCP/components/Mono';
import N8nColor from '@lobehub/icons/es/N8n/components/Color';
import NotionMono from '@lobehub/icons/es/Notion/components/Mono';
import VercelMono from '@lobehub/icons/es/Vercel/components/Mono';
import ZapierColor from '@lobehub/icons/es/Zapier/components/Color';
import AzureColor from '@lobehub/icons/es/Azure/components/Color';
import AzureAIColor from '@lobehub/icons/es/AzureAI/components/Color';
import BedrockColor from '@lobehub/icons/es/Bedrock/components/Color';
import CohereColor from '@lobehub/icons/es/Cohere/components/Color';
import DeepSeekColor from '@lobehub/icons/es/DeepSeek/components/Color';
import FireworksColor from '@lobehub/icons/es/Fireworks/components/Color';
import GeminiColor from '@lobehub/icons/es/Gemini/components/Color';
import GithubMono from '@lobehub/icons/es/Github/components/Mono';
import GoogleColor from '@lobehub/icons/es/Google/components/Color';
import GroqMono from '@lobehub/icons/es/Groq/components/Mono';
import HuggingFaceColor from '@lobehub/icons/es/HuggingFace/components/Color';
import IBMMono from '@lobehub/icons/es/IBM/components/Mono';
import JinaMono from '@lobehub/icons/es/Jina/components/Mono';
import LangfuseColor from '@lobehub/icons/es/Langfuse/components/Color';
import MicrosoftColor from '@lobehub/icons/es/Microsoft/components/Color';
import MistralColor from '@lobehub/icons/es/Mistral/components/Color';
import OllamaMono from '@lobehub/icons/es/Ollama/components/Mono';
import OpenAIMono from '@lobehub/icons/es/OpenAI/components/Mono';
import OpenRouterMono from '@lobehub/icons/es/OpenRouter/components/Mono';
import TogetherColor from '@lobehub/icons/es/Together/components/Color';
import VertexAIColor from '@lobehub/icons/es/VertexAI/components/Color';
import VoyageMono from '@lobehub/icons/es/Voyage/components/Mono';
import XinferenceColor from '@lobehub/icons/es/Xinference/components/Color';
import { cn } from '@/lib/utils';
import { Icons } from '@/components/icons';
import { SIMPLE_BRAND_GLYPHS, type SimpleBrandSlug } from './brands.generated';
import { VENDOR_MARKS, type VendorMarkSlug } from './brands.vendor';

export type LobeIcon = React.ComponentType<{
  size?: number | string;
  className?: string;
  style?: React.CSSProperties;
  'aria-hidden'?: boolean;
}>;

type BrandSpec =
  | { kind: 'lobe'; Icon: LobeIcon; title: string; mono?: boolean }
  | { kind: 'simple'; slug: SimpleBrandSlug; title?: string }
  | { kind: 'vendor'; slug: VendorMarkSlug; title?: string }
  | { kind: 'glyph'; glyph: React.ReactNode; title: string }
  | { kind: 'monogram'; text: string; title: string };

const BRANDS: Record<string, BrandSpec> = {
  // ---- LANGUAGE_MODEL ------------------------------------------------------------------------
  OPENAI: { kind: 'lobe', Icon: OpenAIMono, title: 'OpenAI', mono: true },
  ANTHROPIC: { kind: 'lobe', Icon: AnthropicMono, title: 'Anthropic', mono: true },
  AZURE_OPENAI: { kind: 'lobe', Icon: AzureColor, title: 'Azure OpenAI' },
  BEDROCK: { kind: 'lobe', Icon: BedrockColor, title: 'Amazon Bedrock' },
  OLLAMA: { kind: 'lobe', Icon: OllamaMono, title: 'Ollama', mono: true },
  OPENAI_COMPATIBLE: { kind: 'glyph', glyph: <Icons.api />, title: 'OpenAI-compatible' },
  VERTEX_AI: { kind: 'lobe', Icon: VertexAIColor, title: 'Google Vertex AI' },
  GOOGLE_AI_GEMINI: { kind: 'lobe', Icon: GeminiColor, title: 'Google AI Gemini' },
  MISTRAL_AI: { kind: 'lobe', Icon: MistralColor, title: 'Mistral AI' },
  MISTRAL: { kind: 'lobe', Icon: MistralColor, title: 'Mistral AI' },
  HUGGING_FACE: { kind: 'lobe', Icon: HuggingFaceColor, title: 'Hugging Face' },
  WATSONX: { kind: 'lobe', Icon: IBMMono, title: 'IBM watsonx', mono: true },
  // OpenAI-compatible presets (backend LanguageModelProviders.preset)
  GROQ: { kind: 'lobe', Icon: GroqMono, title: 'Groq', mono: true },
  DEEPSEEK: { kind: 'lobe', Icon: DeepSeekColor, title: 'DeepSeek' },
  TOGETHER: { kind: 'lobe', Icon: TogetherColor, title: 'Together AI' },
  OPENROUTER: { kind: 'lobe', Icon: OpenRouterMono, title: 'OpenRouter', mono: true },
  FIREWORKS: { kind: 'lobe', Icon: FireworksColor, title: 'Fireworks AI' },
  GITHUB_MODELS: { kind: 'lobe', Icon: GithubMono, title: 'GitHub Models', mono: true },
  // ---- VECTOR_DATABASE -----------------------------------------------------------------------
  PGVECTOR_BUILTIN: { kind: 'simple', slug: 'postgresql', title: 'Built-in pgvector' },
  PGVECTOR: { kind: 'simple', slug: 'postgresql', title: 'Postgres pgvector' },
  QDRANT: { kind: 'simple', slug: 'qdrant' },
  PINECONE: { kind: 'vendor', slug: 'pinecone' },
  WEAVIATE: { kind: 'vendor', slug: 'weaviate' },
  MILVUS: { kind: 'simple', slug: 'milvus' },
  CHROMA: { kind: 'vendor', slug: 'chroma' },
  ELASTICSEARCH: { kind: 'simple', slug: 'elasticsearch' },
  OPENSEARCH: { kind: 'simple', slug: 'opensearch' },
  REDIS: { kind: 'simple', slug: 'redis' },
  MONGODB_ATLAS: { kind: 'simple', slug: 'mongodb', title: 'MongoDB Atlas' },
  AZURE_AI_SEARCH: { kind: 'lobe', Icon: AzureAIColor, title: 'Azure AI Search' },
  AZURE_COSMOS_MONGO_VCORE: {
    kind: 'lobe',
    Icon: AzureColor,
    title: 'Azure Cosmos DB for MongoDB'
  },
  AZURE_COSMOS_NOSQL: { kind: 'lobe', Icon: AzureColor, title: 'Azure Cosmos DB for NoSQL' },
  ASTRA_DB: { kind: 'simple', slug: 'datastax', title: 'Astra DB' },
  CASSANDRA: { kind: 'simple', slug: 'apachecassandra' },
  CLICKHOUSE: { kind: 'simple', slug: 'clickhouse' },
  COHERENCE: { kind: 'vendor', slug: 'oracle', title: 'Oracle Coherence' },
  COUCHBASE: { kind: 'simple', slug: 'couchbase' },
  DUCKDB: { kind: 'simple', slug: 'duckdb' },
  INFINISPAN: { kind: 'vendor', slug: 'infinispan' },
  MARIADB: { kind: 'simple', slug: 'mariadb' },
  NEO4J: { kind: 'simple', slug: 'neo4j' },
  ORACLE: { kind: 'vendor', slug: 'oracle', title: 'Oracle Database' },
  TABLESTORE: { kind: 'simple', slug: 'alibabacloud', title: 'Tablestore' },
  VESPA: { kind: 'simple', slug: 'vespa' },
  // ---- RERANKER ------------------------------------------------------------------------------
  COHERE: { kind: 'lobe', Icon: CohereColor, title: 'Cohere' },
  JINA: { kind: 'lobe', Icon: JinaMono, title: 'Jina AI', mono: true },
  VOYAGE: { kind: 'lobe', Icon: VoyageMono, title: 'Voyage AI', mono: true },
  CUSTOM_HTTP: { kind: 'glyph', glyph: <Icons.http />, title: 'Custom endpoint' },
  ONNX_LOCAL: { kind: 'simple', slug: 'onnx', title: 'Local cross-encoder (ONNX)' },
  XINFERENCE: { kind: 'lobe', Icon: XinferenceColor, title: 'Xinference' },
  // ---- OBSERVABILITY presets (ObservabilityPreset ids, upper-cased) --------------------------
  BRAINTRUST: { kind: 'simple', slug: 'braintrust' },
  PHOENIX: { kind: 'vendor', slug: 'phoenix' },
  ARIZE: { kind: 'vendor', slug: 'arize', title: 'Arize AX' },
  LANGFUSE: { kind: 'lobe', Icon: LangfuseColor, title: 'Langfuse' },
  HONEYCOMB: { kind: 'vendor', slug: 'honeycomb' },
  DATADOG: { kind: 'simple', slug: 'datadog' },
  OTLP: { kind: 'simple', slug: 'opentelemetry', title: 'OpenTelemetry (OTLP)' },
  // ---- Git providers (GitProvider) -----------------------------------------------------------
  GITHUB: { kind: 'lobe', Icon: GithubMono, title: 'GitHub', mono: true },
  GITLAB: { kind: 'simple', slug: 'gitlab' },
  GITEA: { kind: 'simple', slug: 'gitea' },
  // ---- Third-party services (host / key name -> brand: ./service-brand.ts) -------------------
  STRIPE: { kind: 'simple', slug: 'stripe' },
  JIRA: { kind: 'simple', slug: 'jira' },
  ATLASSIAN: { kind: 'simple', slug: 'atlassian' },
  CONFLUENCE: { kind: 'simple', slug: 'confluence' },
  BITBUCKET: { kind: 'simple', slug: 'bitbucket' },
  TRELLO: { kind: 'simple', slug: 'trello' },
  LINEAR: { kind: 'simple', slug: 'linear' },
  HUBSPOT: { kind: 'simple', slug: 'hubspot' },
  ZENDESK: { kind: 'simple', slug: 'zendesk' },
  INTERCOM: { kind: 'simple', slug: 'intercom' },
  HELPSCOUT: { kind: 'simple', slug: 'helpscout' },
  SHOPIFY: { kind: 'simple', slug: 'shopify' },
  PAYPAL: { kind: 'simple', slug: 'paypal' },
  SQUARE: { kind: 'simple', slug: 'square' },
  QUICKBOOKS: { kind: 'simple', slug: 'quickbooks' },
  XERO: { kind: 'simple', slug: 'xero' },
  DISCORD: { kind: 'simple', slug: 'discord' },
  TELEGRAM: { kind: 'simple', slug: 'telegram' },
  WHATSAPP: { kind: 'simple', slug: 'whatsapp' },
  MAILCHIMP: { kind: 'simple', slug: 'mailchimp' },
  MAILGUN: { kind: 'simple', slug: 'mailgun' },
  BREVO: { kind: 'simple', slug: 'brevo' },
  RESEND: { kind: 'simple', slug: 'resend' },
  ZOOM: { kind: 'simple', slug: 'zoom' },
  CALENDLY: { kind: 'simple', slug: 'calendly' },
  ASANA: { kind: 'simple', slug: 'asana' },
  CLICKUP: { kind: 'simple', slug: 'clickup' },
  AIRTABLE: { kind: 'simple', slug: 'airtable' },
  TYPEFORM: { kind: 'simple', slug: 'typeform' },
  DROPBOX: { kind: 'simple', slug: 'dropbox' },
  BOX: { kind: 'simple', slug: 'box' },
  SENTRY: { kind: 'simple', slug: 'sentry' },
  PAGERDUTY: { kind: 'simple', slug: 'pagerduty' },
  NETLIFY: { kind: 'simple', slug: 'netlify' },
  SUPABASE: { kind: 'simple', slug: 'supabase' },
  FIREBASE: { kind: 'simple', slug: 'firebase' },
  POSTMAN: { kind: 'simple', slug: 'postman' },
  MIXPANEL: { kind: 'simple', slug: 'mixpanel' },
  POSTHOG: { kind: 'simple', slug: 'posthog' },
  ALGOLIA: { kind: 'simple', slug: 'algolia' },
  YOUTUBE: { kind: 'simple', slug: 'youtube' },
  X: { kind: 'simple', slug: 'x' },
  FACEBOOK: { kind: 'simple', slug: 'facebook' },
  INSTAGRAM: { kind: 'simple', slug: 'instagram' },
  REDDIT: { kind: 'simple', slug: 'reddit' },
  SPOTIFY: { kind: 'simple', slug: 'spotify' },
  WIKIPEDIA: { kind: 'simple', slug: 'wikipedia' },
  GOOGLE_SHEETS: { kind: 'simple', slug: 'googlesheets' },
  GOOGLE_DOCS: { kind: 'simple', slug: 'googledocs' },
  GMAIL: { kind: 'simple', slug: 'gmail' },
  GOOGLE_CALENDAR: { kind: 'simple', slug: 'googlecalendar' },
  GOOGLE_DRIVE: { kind: 'simple', slug: 'googledrive' },
  GOOGLE: { kind: 'lobe', Icon: GoogleColor, title: 'Google' },
  MICROSOFT: { kind: 'lobe', Icon: MicrosoftColor, title: 'Microsoft' },
  AWS: { kind: 'lobe', Icon: AwsColor, title: 'AWS' },
  CLOUDFLARE: { kind: 'lobe', Icon: CloudflareColor, title: 'Cloudflare' },
  NOTION: { kind: 'lobe', Icon: NotionMono, title: 'Notion', mono: true },
  FIGMA: { kind: 'lobe', Icon: FigmaColor, title: 'Figma' },
  VERCEL: { kind: 'lobe', Icon: VercelMono, title: 'Vercel', mono: true },
  ZAPIER: { kind: 'lobe', Icon: ZapierColor, title: 'Zapier' },
  MAKE: { kind: 'lobe', Icon: MakeColor, title: 'Make' },
  N8N: { kind: 'lobe', Icon: N8nColor, title: 'n8n' },
  SLACK: { kind: 'vendor', slug: 'slack' },
  TWILIO: { kind: 'vendor', slug: 'twilio' },
  SALESFORCE: { kind: 'vendor', slug: 'salesforce' },
  // ---- Types: tool kinds, runtime protocols, file formats (see ./type-icons.tsx) ---------------
  MCP: { kind: 'lobe', Icon: MCPMono, title: 'Model Context Protocol', mono: true },
  JAVASCRIPT: { kind: 'simple', slug: 'javascript' },
  JAVA: { kind: 'simple', slug: 'openjdk', title: 'Java' },
  SOCKET_IO: { kind: 'simple', slug: 'socketdotio' },
  FILE_MARKDOWN: { kind: 'simple', slug: 'markdown' },
  FILE_JSON: { kind: 'simple', slug: 'json' },
  FILE_YAML: { kind: 'simple', slug: 'yaml' },
  FILE_HTML: { kind: 'simple', slug: 'html5', title: 'HTML' },
  // ---- SSO presets ---------------------------------------------------------------------------
  OKTA: { kind: 'simple', slug: 'okta' },
  ENTRA_ID: { kind: 'lobe', Icon: MicrosoftColor, title: 'Microsoft Entra ID' },
  GOOGLE_WORKSPACE: { kind: 'lobe', Icon: GoogleColor, title: 'Google Workspace' },
  AUTH0: { kind: 'simple', slug: 'auth0' },
  KEYCLOAK: { kind: 'simple', slug: 'keycloak' },
  AUTHENTIK: { kind: 'simple', slug: 'authentik' },
  OIDC: { kind: 'simple', slug: 'openid', title: 'OpenID Connect' },
  // SAML is a protocol, not a vendor: neutral glyph (like OpenAI-compatible)
  SAML: { kind: 'glyph', glyph: <Icons.sso />, title: 'SAML 2.0' }
};

/** Every provider key this module has a spec for (coverage tests). */
export const BRAND_KEYS = Object.keys(BRANDS);

/** Providers rendered as a monogram tile (no logo in either bundled set) — for docs/reporting. */
export const MONOGRAM_PROVIDERS = Object.entries(BRANDS)
  .filter(([, s]) => s.kind === 'monogram')
  .map(([k]) => k);

/** True when a brand hex is too dark to read on the dark-mode card surface. */
function isDarkHex(hex: string) {
  const n = Number.parseInt(hex.slice(1), 16);
  const r = (n >> 16) & 255;
  const g = (n >> 8) & 255;
  const b = n & 255;
  return 0.2126 * r + 0.7152 * g + 0.0722 * b < 90;
}

function initials(provider: string) {
  const parts = provider.split(/[_\s-]+/).filter(Boolean);
  return (parts.length > 1 ? parts[0][0] + parts[1][0] : provider.slice(0, 2)).toUpperCase();
}

/** Square-tile radius by size (same scale as `components/platform/ds.tsx`'s IconTile). */
export function tileRadius(size: number) {
  if (size <= 22) return 'rounded-badge';
  if (size <= 28) return 'rounded-nav';
  if (size <= 36) return 'rounded-input';
  if (size <= 40) return 'rounded-tile';
  return 'rounded-avatar';
}

export function brandTitle(provider: string) {
  const spec = BRANDS[provider];
  if (!spec) return provider;
  if (spec.kind === 'simple') return spec.title ?? SIMPLE_BRAND_GLYPHS[spec.slug].title;
  if (spec.kind === 'vendor') return spec.title ?? VENDOR_MARKS[spec.slug].title;
  return spec.title;
}

/** True when `provider` renders a real logo (or a neutral glyph), not a monogram. */
export function hasBrandLogo(provider: string) {
  const spec = BRANDS[provider];
  return !!spec && spec.kind !== 'monogram';
}

/**
 * A vendor mark from `./brands.vendor.ts`. `mono` (or a mono mark) draws every path in
 * `currentColor`; otherwise each path keeps its brand fill (colour exception, see header).
 */
export function VendorGlyph({
  slug,
  size,
  mono,
  className
}: {
  slug: VendorMarkSlug;
  size: number;
  mono?: boolean;
  className?: string;
}) {
  const mark = VENDOR_MARKS[slug];
  const allCurrent = mono || 'mono' in mark;
  return (
    <svg
      viewBox={mark.viewBox}
      width={size}
      height={size}
      aria-hidden
      focusable='false'
      className={className}
    >
      {mark.paths.map((p, i) => (
        <path
          key={i}
          d={p.d}
          fill={allCurrent || !('fill' in p) ? 'currentColor' : p.fill}
          fillRule={'fillRule' in p ? p.fillRule : undefined}
        />
      ))}
    </svg>
  );
}

/** Card-surface tile (or bare wrapper) around a mark; shared by `BrandIcon` and `ModelIcon`. */
export function MarkFrame({
  title,
  size,
  variant,
  className,
  decorative,
  children
}: {
  title: string;
  size: number;
  variant: 'tile' | 'bare';
  className?: string;
  /** Hide from assistive tech (the name is already in adjacent text). */
  decorative?: boolean;
  children: React.ReactNode;
}) {
  const a11y = decorative ? { 'aria-hidden': true } : { role: 'img', 'aria-label': title };
  if (variant === 'bare') {
    return (
      <span {...a11y} title={title} className={cn('inline-flex shrink-0', className)}>
        {children}
      </span>
    );
  }
  return (
    <span
      {...a11y}
      title={title}
      className={cn(
        'bg-card border-border inline-flex shrink-0 items-center justify-center border',
        tileRadius(size),
        className
      )}
      style={{ width: size, height: size }}
    >
      {children}
    </span>
  );
}

export interface BrandIconProps {
  /** Backend provider enum value (`QDRANT`, `OPENAI`, …), preset id (`OKTA`, `LANGFUSE`) or git provider. */
  provider: string;
  /** Tile size in px (logo is drawn at ~64% of it). */
  size?: number;
  /** `tile` (default): bordered card-surface tile. `bare`: logo only, no tile. */
  variant?: 'tile' | 'bare';
  /** `aria-hidden` instead of `role=img` — use when the provider name is in adjacent text. */
  decorative?: boolean;
  className?: string;
}

export function BrandIcon({
  provider,
  size = 24,
  variant = 'tile',
  decorative,
  className
}: BrandIconProps) {
  const spec =
    BRANDS[provider] ?? ({ kind: 'monogram', text: initials(provider), title: provider } as const);
  const glyphSize = variant === 'bare' ? size : Math.round(size * 0.64);
  const title = brandTitle(provider);

  let mark: React.ReactNode;
  if (spec.kind === 'lobe') {
    const { Icon } = spec;
    // Mono marks: ink on the card tile; `bare` inherits the surrounding text colour (e.g. inverse tiles).
    mark = (
      <Icon
        size={glyphSize}
        className={spec.mono && variant === 'tile' ? 'text-ink' : undefined}
        aria-hidden
      />
    );
  } else if (spec.kind === 'simple') {
    const glyph = SIMPLE_BRAND_GLYPHS[spec.slug];
    mark = (
      <svg
        viewBox='0 0 24 24'
        width={glyphSize}
        height={glyphSize}
        aria-hidden
        focusable='false'
        className={cn('fill-(--brand-fg)', isDarkHex(glyph.hex) && 'dark:fill-ink-2')}
        style={{ '--brand-fg': glyph.hex } as React.CSSProperties}
      >
        <path d={glyph.path} />
      </svg>
    );
  } else if (spec.kind === 'vendor') {
    const isMono = 'mono' in VENDOR_MARKS[spec.slug];
    mark = (
      <VendorGlyph
        slug={spec.slug}
        size={glyphSize}
        className={isMono && variant === 'tile' ? 'text-ink' : undefined}
      />
    );
  } else if (spec.kind === 'glyph') {
    mark = (
      <span className='text-ink-2 inline-flex' style={{ fontSize: glyphSize }}>
        {React.isValidElement<{ size?: number }>(spec.glyph)
          ? React.cloneElement(spec.glyph, { size: glyphSize })
          : spec.glyph}
      </span>
    );
  } else {
    return (
      <span
        {...(decorative ? { 'aria-hidden': true } : { role: 'img', 'aria-label': title })}
        title={title}
        className={cn(
          'bg-surface-sunken text-ink-2 inline-flex shrink-0 items-center justify-center font-semibold tracking-tight',
          tileRadius(size),
          size >= 32 ? 'text-body' : size >= 24 ? 'text-caption' : 'text-2xs',
          className
        )}
        style={{ width: size, height: size }}
      >
        {spec.text}
      </span>
    );
  }

  return (
    <MarkFrame
      title={title}
      size={size}
      variant={variant}
      decorative={decorative}
      className={className}
    >
      {mark}
    </MarkFrame>
  );
}
