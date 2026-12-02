/**
 * `<ModelIcon model='llama3.1:8b' provider='OLLAMA' />` — the logo of a model's *family* (Meta for
 * Llama, Alibaba Qwen for qwen2.5, BAAI for bge-m3, …), falling back to the serving provider's logo
 * (`BrandIcon`), then a monogram. The id → family rules are the pure, unit-tested
 * `modelFamily()` in `./model-family.ts`.
 *
 * Marks: `@lobehub/icons` 5.16.0 (MIT, © LobeHub), deep-imported per component (no barrel import,
 * no CDN). Logos are trademarks of their respective owners, used only to identify the model.
 * Colour handling follows `./brands.tsx`: Color components carry their own brand colours (the
 * documented brand-colour exception); Mono marks render in `currentColor` = the ink token, so
 * they stay readable in dark mode. Nomic and Mixedbread use vendor marks from `./brands.vendor.ts`
 * (from their official GitHub orgs); sentence-transformers models (all-minilm, …) use the Hugging
 * Face mark. Ids with no rule (e5, generic `rerank-*`) fall back to the provider.
 */
import * as React from 'react';
import Ai21Mono from '@lobehub/icons/es/Ai21/components/Mono';
import Ai2Color from '@lobehub/icons/es/Ai2/components/Color';
import AlibabaColor from '@lobehub/icons/es/Alibaba/components/Color';
import AwsMono from '@lobehub/icons/es/Aws/components/Mono';
import AyaColor from '@lobehub/icons/es/Aya/components/Color';
import BAAIMono from '@lobehub/icons/es/BAAI/components/Mono';
import BaichuanColor from '@lobehub/icons/es/Baichuan/components/Color';
import ChatGLMColor from '@lobehub/icons/es/ChatGLM/components/Color';
import ClaudeColor from '@lobehub/icons/es/Claude/components/Color';
import CohereColor from '@lobehub/icons/es/Cohere/components/Color';
import DbrxColor from '@lobehub/icons/es/Dbrx/components/Color';
import DeepCogitoColor from '@lobehub/icons/es/DeepCogito/components/Color';
import DeepSeekColor from '@lobehub/icons/es/DeepSeek/components/Color';
import DolphinMono from '@lobehub/icons/es/Dolphin/components/Mono';
import DoubaoColor from '@lobehub/icons/es/Doubao/components/Color';
import GeminiColor from '@lobehub/icons/es/Gemini/components/Color';
import GemmaColor from '@lobehub/icons/es/Gemma/components/Color';
import GoogleColor from '@lobehub/icons/es/Google/components/Color';
import GrokMono from '@lobehub/icons/es/Grok/components/Mono';
import HuggingFaceColor from '@lobehub/icons/es/HuggingFace/components/Color';
import HunyuanColor from '@lobehub/icons/es/Hunyuan/components/Color';
import IBMMono from '@lobehub/icons/es/IBM/components/Mono';
import InternLMColor from '@lobehub/icons/es/InternLM/components/Color';
import JinaMono from '@lobehub/icons/es/Jina/components/Mono';
import KimiColor from '@lobehub/icons/es/Kimi/components/Color';
import LGColor from '@lobehub/icons/es/LG/components/Color';
import LiquidMono from '@lobehub/icons/es/Liquid/components/Mono';
import LLaVAColor from '@lobehub/icons/es/LLaVA/components/Color';
import MetaColor from '@lobehub/icons/es/Meta/components/Color';
import MicrosoftColor from '@lobehub/icons/es/Microsoft/components/Color';
import MinimaxColor from '@lobehub/icons/es/Minimax/components/Color';
import MistralColor from '@lobehub/icons/es/Mistral/components/Color';
import MoonshotMono from '@lobehub/icons/es/Moonshot/components/Mono';
import NousResearchMono from '@lobehub/icons/es/NousResearch/components/Mono';
import NovaColor from '@lobehub/icons/es/Nova/components/Color';
import NvidiaColor from '@lobehub/icons/es/Nvidia/components/Color';
import OpenAIMono from '@lobehub/icons/es/OpenAI/components/Mono';
import OpenChatColor from '@lobehub/icons/es/OpenChat/components/Color';
import PerplexityColor from '@lobehub/icons/es/Perplexity/components/Color';
import QwenColor from '@lobehub/icons/es/Qwen/components/Color';
import RwkvColor from '@lobehub/icons/es/Rwkv/components/Color';
import SnowflakeColor from '@lobehub/icons/es/Snowflake/components/Color';
import StabilityColor from '@lobehub/icons/es/Stability/components/Color';
import StepfunMono from '@lobehub/icons/es/Stepfun/components/Mono';
import TIIColor from '@lobehub/icons/es/TII/components/Color';
import UpstageColor from '@lobehub/icons/es/Upstage/components/Color';
import VoyageMono from '@lobehub/icons/es/Voyage/components/Mono';
import WenxinColor from '@lobehub/icons/es/Wenxin/components/Color';
import YiColor from '@lobehub/icons/es/Yi/components/Color';
import ZAIMono from '@lobehub/icons/es/ZAI/components/Mono';
import { BrandIcon, MarkFrame, VendorGlyph, type LobeIcon } from './brands';
import type { VendorMarkSlug } from './brands.vendor';
import { modelFamily, type ModelFamily } from './model-family';

type FamilySpec =
  | {
      Icon: LobeIcon;
      title: string;
      /** Monochrome mark → drawn in the ink token (dark-mode safe). */
      mono?: boolean;
    }
  | { vendor: VendorMarkSlug; title: string };

export const FAMILY_ICONS: Record<ModelFamily, FamilySpec> = {
  OPENAI: { Icon: OpenAIMono, title: 'OpenAI', mono: true },
  CLAUDE: { Icon: ClaudeColor, title: 'Claude' },
  GEMINI: { Icon: GeminiColor, title: 'Gemini' },
  GEMMA: { Icon: GemmaColor, title: 'Gemma' },
  GOOGLE: { Icon: GoogleColor, title: 'Google' },
  META: { Icon: MetaColor, title: 'Meta Llama' },
  LLAVA: { Icon: LLaVAColor, title: 'LLaVA' },
  QWEN: { Icon: QwenColor, title: 'Qwen' },
  ALIBABA: { Icon: AlibabaColor, title: 'Alibaba' },
  MISTRAL: { Icon: MistralColor, title: 'Mistral' },
  DEEPSEEK: { Icon: DeepSeekColor, title: 'DeepSeek' },
  MICROSOFT: { Icon: MicrosoftColor, title: 'Microsoft' },
  GROK: { Icon: GrokMono, title: 'Grok', mono: true },
  YI: { Icon: YiColor, title: 'Yi' },
  INTERNLM: { Icon: InternLMColor, title: 'InternLM' },
  KIMI: { Icon: KimiColor, title: 'Kimi' },
  MOONSHOT: { Icon: MoonshotMono, title: 'Moonshot AI', mono: true },
  ZAI: { Icon: ZAIMono, title: 'Z.ai GLM', mono: true },
  CHATGLM: { Icon: ChatGLMColor, title: 'ChatGLM' },
  MINIMAX: { Icon: MinimaxColor, title: 'MiniMax' },
  HUNYUAN: { Icon: HunyuanColor, title: 'Hunyuan' },
  DOUBAO: { Icon: DoubaoColor, title: 'Doubao' },
  NVIDIA: { Icon: NvidiaColor, title: 'NVIDIA' },
  IBM: { Icon: IBMMono, title: 'IBM Granite', mono: true },
  PERPLEXITY: { Icon: PerplexityColor, title: 'Perplexity' },
  COHERE: { Icon: CohereColor, title: 'Cohere' },
  AYA: { Icon: AyaColor, title: 'Aya' },
  JINA: { Icon: JinaMono, title: 'Jina AI', mono: true },
  VOYAGE: { Icon: VoyageMono, title: 'Voyage AI', mono: true },
  BAAI: { Icon: BAAIMono, title: 'BAAI', mono: true },
  SNOWFLAKE: { Icon: SnowflakeColor, title: 'Snowflake Arctic' },
  AWS: { Icon: AwsMono, title: 'Amazon Titan', mono: true },
  NOVA: { Icon: NovaColor, title: 'Amazon Nova' },
  STABILITY: { Icon: StabilityColor, title: 'Stability AI' },
  AI21: { Icon: Ai21Mono, title: 'AI21 Jamba', mono: true },
  UPSTAGE: { Icon: UpstageColor, title: 'Upstage Solar' },
  TII: { Icon: TIIColor, title: 'TII Falcon' },
  LG: { Icon: LGColor, title: 'LG EXAONE' },
  AI2: { Icon: Ai2Color, title: 'Ai2 OLMo' },
  LIQUID: { Icon: LiquidMono, title: 'Liquid AI', mono: true },
  DBRX: { Icon: DbrxColor, title: 'DBRX' },
  NOUS: { Icon: NousResearchMono, title: 'Nous Hermes', mono: true },
  DOLPHIN: { Icon: DolphinMono, title: 'Dolphin', mono: true },
  OPENCHAT: { Icon: OpenChatColor, title: 'OpenChat' },
  BAICHUAN: { Icon: BaichuanColor, title: 'Baichuan' },
  WENXIN: { Icon: WenxinColor, title: 'ERNIE' },
  STEPFUN: { Icon: StepfunMono, title: 'StepFun', mono: true },
  RWKV: { Icon: RwkvColor, title: 'RWKV' },
  DEEPCOGITO: { Icon: DeepCogitoColor, title: 'Deep Cogito' },
  NOMIC: { vendor: 'nomic', title: 'Nomic' },
  MIXEDBREAD: { vendor: 'mixedbread', title: 'Mixedbread' },
  HUGGINGFACE: { Icon: HuggingFaceColor, title: 'Hugging Face' }
};

export interface ModelIconProps {
  /** Model id as the provider names it (`gpt-4o`, `qwen2.5:3b`, `anthropic.claude-…`, `BAAI/bge-m3`). */
  model: string | null | undefined;
  /** Serving provider enum (`OLLAMA`, `AZURE_OPENAI`, …) — the fallback logo when no family matches. */
  provider?: string | null;
  size?: number;
  /** `tile` (default): bordered card-surface tile. `bare`: logo only. */
  variant?: 'tile' | 'bare';
  /** Decorative by default: the model id is always in adjacent text. Pass `false` for icon-only use. */
  decorative?: boolean;
  className?: string;
}

export function ModelIcon({
  model,
  provider,
  size = 24,
  variant = 'tile',
  decorative = true,
  className
}: ModelIconProps) {
  const family = modelFamily(model);
  if (!family) {
    return (
      <BrandIcon
        provider={provider ?? model ?? '?'}
        size={size}
        variant={variant}
        decorative={decorative}
        className={className}
      />
    );
  }
  const spec = FAMILY_ICONS[family];
  const glyphSize = variant === 'bare' ? size : Math.round(size * 0.64);
  const ink = variant === 'tile' ? 'text-ink' : undefined;
  return (
    <MarkFrame
      title={spec.title}
      size={size}
      variant={variant}
      decorative={decorative}
      className={className}
    >
      {'vendor' in spec ? (
        <VendorGlyph slug={spec.vendor} size={glyphSize} className={ink} />
      ) : (
        <spec.Icon size={glyphSize} className={spec.mono ? ink : undefined} aria-hidden />
      )}
    </MarkFrame>
  );
}
