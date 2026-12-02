/**
 * Model id → model *family* (the lab whose logo identifies the model), e.g. `llama3.1:8b` → META,
 * `anthropic.claude-3-5-sonnet-20240620-v1:0` → CLAUDE, `BAAI/bge-m3` → BAAI. Pure (no React) so
 * it's unit-tested on its own (`model-family.test.ts`); `model-icon.tsx` maps the family to a logo.
 *
 * Returns `null` when nothing matches — an Azure deployment name ("prod-chat"), a fine-tune with a
 * custom name, or a generic id (`rerank-2` is both Cohere and Voyage). Callers then fall back to
 * the serving provider's logo, then a monogram.
 *
 * Normalisation, in order:
 *   1. lower-case, trim;
 *   2. Bedrock ids: an optional cross-region prefix (`us.` `eu.` `apac.` `global.` …) then a vendor
 *      prefix (`anthropic.` `meta.` `amazon.` `cohere.` `mistral.` `ai21.` …) is stripped; the
 *      vendor alone still decides when the rest of the id doesn't match;
 *   3. `org/model` (Hugging Face, OpenRouter, Together, Fireworks `accounts/x/models/y`, Workers AI
 *      `@cf/meta/…`): a known org's family wins (fine-tunes are identified by who published them)
 *      unless the model is one of that org's own families (`ORG_OWN_FAMILIES`); otherwise the
 *      model segment, then any org segment matching a rule;
 *   4. `model:tag` (Ollama `qwen2.5:3b`, Bedrock `…-v1:0`): the tag is dropped.
 */

export const MODEL_FAMILIES = [
  'OPENAI',
  'CLAUDE',
  'GEMINI',
  'GEMMA',
  'GOOGLE',
  'META',
  'LLAVA',
  'QWEN',
  'ALIBABA',
  'MISTRAL',
  'DEEPSEEK',
  'MICROSOFT',
  'GROK',
  'YI',
  'INTERNLM',
  'KIMI',
  'MOONSHOT',
  'ZAI',
  'CHATGLM',
  'MINIMAX',
  'HUNYUAN',
  'DOUBAO',
  'NVIDIA',
  'IBM',
  'PERPLEXITY',
  'COHERE',
  'AYA',
  'JINA',
  'VOYAGE',
  'BAAI',
  'SNOWFLAKE',
  'AWS',
  'NOVA',
  'STABILITY',
  'AI21',
  'UPSTAGE',
  'TII',
  'LG',
  'AI2',
  'LIQUID',
  'DBRX',
  'NOUS',
  'DOLPHIN',
  'OPENCHAT',
  'BAICHUAN',
  'WENXIN',
  'STEPFUN',
  'RWKV',
  'DEEPCOGITO',
  'NOMIC',
  'MIXEDBREAD',
  'HUGGINGFACE'
] as const;

export type ModelFamily = (typeof MODEL_FAMILIES)[number];

/** Ordered: the first matching rule wins, so more specific patterns come before broader ones. */
const RULES: ReadonlyArray<readonly [ModelFamily, RegExp]> = [
  // Google before OpenAI: `text-embedding-004/005` and `text-multilingual-embedding-002` are Vertex.
  [
    'GOOGLE',
    /^(text-embedding-00\d|text-multilingual-embedding|textembedding-gecko|palm|chat-bison|text-bison|learnlm)/
  ],
  [
    'OPENAI',
    /^(gpt-|chatgpt|o\d(-|$)|text-embedding-(3|ada)|text-moderation|omni-moderation|davinci|babbage|whisper|tts-|dall-?e|codex|computer-use)/
  ],
  ['CLAUDE', /claude/],
  ['GEMINI', /gemini/],
  ['GEMMA', /gemma/],
  ['LLAVA', /llava/],
  ['META', /llama|^l3[.-]/],
  ['QWEN', /qwen|^qwq|^qvq|tongyi/],
  ['ALIBABA', /^gte-/],
  ['MISTRAL', /mistral|mixtral|codestral|ministral|magistral|devstral|pixtral|mathstral|voxtral/],
  ['DEEPSEEK', /deepseek/],
  ['MICROSOFT', /^phi\d?([.-]|$)|wizardlm|^orca/],
  ['GROK', /^grok/],
  ['YI', /^yi-/],
  ['INTERNLM', /internlm|internvl/],
  ['KIMI', /kimi/],
  ['MOONSHOT', /moonshot/],
  ['ZAI', /^glm-(4\.[5-9]|[5-9])/],
  ['CHATGLM', /^(chat)?glm|codegeex/],
  ['MINIMAX', /minimax|^abab/],
  ['HUNYUAN', /hunyuan/],
  ['DOUBAO', /doubao/],
  ['NVIDIA', /nemotron|^nv-|nemoretriever|^nvidia/],
  ['IBM', /granite/],
  ['PERPLEXITY', /^sonar|^pplx/],
  ['AYA', /^aya/],
  ['COHERE', /^(c4ai-)?command|^embed-(english|multilingual|v\d)/],
  ['JINA', /^jina/],
  ['VOYAGE', /^voyage/],
  ['BAAI', /^bge|^baai/],
  ['SNOWFLAKE', /snowflake|^arctic/],
  ['NOVA', /^nova-/],
  ['AWS', /^titan/],
  ['STABILITY', /stablelm|^stable-(code|diffusion)|^sd(xl|3)/],
  ['AI21', /^jamba|^j2-/],
  ['UPSTAGE', /^solar/],
  ['TII', /falcon/],
  ['LG', /exaone/],
  ['AI2', /^olmo|^tulu/],
  ['LIQUID', /^lfm/],
  ['DBRX', /dbrx/],
  ['NOUS', /hermes/],
  ['DOLPHIN', /dolphin/],
  ['OPENCHAT', /^openchat/],
  ['BAICHUAN', /baichuan/],
  ['WENXIN', /^ernie/],
  ['STEPFUN', /^step-/],
  ['RWKV', /rwkv/],
  ['DEEPCOGITO', /cogito/],
  ['NOMIC', /^nomic/],
  ['MIXEDBREAD', /^mxbai|^mixedbread/],
  // sentence-transformers (Hugging Face) embedding models
  [
    'HUGGINGFACE',
    /starcoder|smollm|zephyr|^all-minilm|^all-mpnet|^paraphrase-|^multi-qa-|^sentence-t5/
  ]
];

/** Hugging Face / OpenRouter / Workers AI org segments → family (only when the model segment didn't match). */
const ORGS: Record<string, ModelFamily> = {
  openai: 'OPENAI',
  anthropic: 'CLAUDE',
  google: 'GOOGLE',
  'meta-llama': 'META',
  meta: 'META',
  facebook: 'META',
  qwen: 'QWEN',
  'alibaba-nlp': 'ALIBABA',
  mistralai: 'MISTRAL',
  mistral: 'MISTRAL',
  'deepseek-ai': 'DEEPSEEK',
  deepseek: 'DEEPSEEK',
  microsoft: 'MICROSOFT',
  'x-ai': 'GROK',
  xai: 'GROK',
  '01-ai': 'YI',
  internlm: 'INTERNLM',
  moonshotai: 'KIMI',
  thudm: 'CHATGLM',
  'zai-org': 'ZAI',
  'z-ai': 'ZAI',
  minimaxai: 'MINIMAX',
  minimax: 'MINIMAX',
  tencent: 'HUNYUAN',
  nvidia: 'NVIDIA',
  'ibm-granite': 'IBM',
  ibm: 'IBM',
  'perplexity-ai': 'PERPLEXITY',
  perplexity: 'PERPLEXITY',
  cohere: 'COHERE',
  cohereforai: 'COHERE',
  coherelabs: 'COHERE',
  jinaai: 'JINA',
  voyageai: 'VOYAGE',
  baai: 'BAAI',
  snowflake: 'SNOWFLAKE',
  amazon: 'AWS',
  stabilityai: 'STABILITY',
  ai21labs: 'AI21',
  upstage: 'UPSTAGE',
  tiiuae: 'TII',
  lgai: 'LG',
  'lgai-exaone': 'LG',
  allenai: 'AI2',
  liquid: 'LIQUID',
  liquidai: 'LIQUID',
  databricks: 'DBRX',
  nousresearch: 'NOUS',
  cognitivecomputations: 'DOLPHIN',
  openchat: 'OPENCHAT',
  'baichuan-inc': 'BAICHUAN',
  baidu: 'WENXIN',
  'stepfun-ai': 'STEPFUN',
  stepfun: 'STEPFUN',
  rwkv: 'RWKV',
  deepcogito: 'DEEPCOGITO',
  huggingfaceh4: 'HUGGINGFACE',
  huggingfacetb: 'HUGGINGFACE',
  bigcode: 'HUGGINGFACE',
  'sentence-transformers': 'HUGGINGFACE',
  'nomic-ai': 'NOMIC',
  'mixedbread-ai': 'MIXEDBREAD'
};

/**
 * Families an org publishes under its own name: for `org/model`, the model's family wins over the
 * org's only when it's one of these (`google/gemma-2-9b` → GEMMA); any other match means a
 * fine-tune of someone else's base model, which is identified by its org
 * (`nvidia/llama-3.1-nemotron-70b` → NVIDIA, `NousResearch/Hermes-3-Llama-3.1-8B` → NOUS).
 */
const ORG_OWN_FAMILIES: Partial<Record<ModelFamily, readonly ModelFamily[]>> = {
  GOOGLE: ['GEMINI', 'GEMMA'],
  KIMI: ['MOONSHOT'],
  MOONSHOT: ['KIMI'],
  ZAI: ['CHATGLM'],
  CHATGLM: ['ZAI'],
  COHERE: ['AYA'],
  AWS: ['NOVA'],
  ALIBABA: ['QWEN'],
  QWEN: ['ALIBABA']
};

/** Bedrock model-id vendor prefixes (`anthropic.claude-…`, `us.meta.llama3-…`). */
const BEDROCK_VENDORS: Record<string, ModelFamily> = {
  anthropic: 'CLAUDE',
  meta: 'META',
  amazon: 'AWS',
  cohere: 'COHERE',
  mistral: 'MISTRAL',
  ai21: 'AI21',
  deepseek: 'DEEPSEEK',
  qwen: 'QWEN',
  openai: 'OPENAI',
  stability: 'STABILITY',
  twelvelabs: 'AWS'
};

const BEDROCK_ID = /^(?:(?:us|eu|apac|us-gov|ca|jp|au|global)\.)?([a-z0-9]+)\.(.+)$/;

function matchSegment(segment: string): ModelFamily | null {
  for (const [family, re] of RULES) if (re.test(segment)) return family;
  return null;
}

/** The model family for a model id, or `null` (→ fall back to the provider's logo). */
export function modelFamily(modelId: string | null | undefined): ModelFamily | null {
  if (!modelId) return null;
  let id = modelId.trim().toLowerCase();
  if (!id) return null;

  let vendor: ModelFamily | null = null;
  if (!id.includes('/')) {
    const bedrock = BEDROCK_ID.exec(id);
    if (bedrock && BEDROCK_VENDORS[bedrock[1]]) {
      vendor = BEDROCK_VENDORS[bedrock[1]];
      id = bedrock[2];
    }
  }

  const segments = id.split('/').filter(Boolean);
  const last = (segments.pop() ?? '').replace(/:.*$/, '');
  const found = matchSegment(last);
  // An explicit org with a family mark wins over the model name (fine-tunes), nearest org first
  // (`@cf/meta/x` → meta; `accounts/fireworks/models/x` → no org family → the model name decides).
  for (const org of segments.toReversed()) {
    const orgFam = ORGS[org.replace(/^@/, '')];
    if (!orgFam) continue;
    if (found && (found === orgFam || ORG_OWN_FAMILIES[orgFam]?.includes(found))) return found;
    return orgFam;
  }
  if (found) return found;
  for (const org of segments.toReversed()) {
    const fam = matchSegment(org);
    if (fam) return fam;
  }
  return vendor;
}
