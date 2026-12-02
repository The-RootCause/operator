import { describe, expect, test } from 'bun:test';
import { modelFamily } from './model-family';

describe('modelFamily', () => {
  const cases: Array<[string, string | null]> = [
    // OpenAI
    ['gpt-4o', 'OPENAI'],
    ['gpt-4.1-mini', 'OPENAI'],
    ['o3-mini', 'OPENAI'],
    ['o1', 'OPENAI'],
    ['text-embedding-3-small', 'OPENAI'],
    ['text-embedding-ada-002', 'OPENAI'],
    ['openai/gpt-oss-20b', 'OPENAI'],
    ['gpt-oss:20b', 'OPENAI'],
    // Google
    ['text-embedding-004', 'GOOGLE'],
    ['text-multilingual-embedding-002', 'GOOGLE'],
    ['gemini-2.5-flash', 'GEMINI'],
    ['models/gemini-embedding-001', 'GEMINI'],
    ['gemma2', 'GEMMA'],
    ['gemma3:4b', 'GEMMA'],
    // Anthropic
    ['claude-sonnet-4-5-20250929', 'CLAUDE'],
    ['anthropic.claude-3-5-sonnet-20240620-v1:0', 'CLAUDE'],
    ['us.anthropic.claude-3-7-sonnet-20250219-v1:0', 'CLAUDE'],
    ['anthropic/claude-3.5-sonnet', 'CLAUDE'],
    // Meta / Ollama tags / HF orgs / Workers AI
    ['llama3.1:8b', 'META'],
    ['llama3.2', 'META'],
    ['codellama:7b', 'META'],
    ['meta-llama/Llama-3.1-8B-Instruct', 'META'],
    ['meta.llama3-1-70b-instruct-v1:0', 'META'],
    ['@cf/meta/llama-3-8b-instruct', 'META'],
    ['accounts/fireworks/models/llama-v3p1-8b-instruct', 'META'],
    ['llava:7b', 'LLAVA'],
    // Qwen / Mistral / DeepSeek / Microsoft
    ['qwen2.5:3b', 'QWEN'],
    ['Qwen/Qwen2.5-72B-Instruct-Turbo', 'QWEN'],
    ['qwq', 'QWEN'],
    ['mistral-large-latest', 'MISTRAL'],
    ['mistral-embed', 'MISTRAL'],
    ['mixtral-8x7b-32768', 'MISTRAL'],
    ['codestral-latest', 'MISTRAL'],
    ['mistral.mistral-large-2402-v1:0', 'MISTRAL'],
    ['deepseek-r1', 'DEEPSEEK'],
    ['deepseek-r1:7b', 'DEEPSEEK'],
    ['deepseek-chat', 'DEEPSEEK'],
    ['phi3', 'MICROSOFT'],
    ['phi4-mini', 'MICROSOFT'],
    ['microsoft/Phi-3.5-mini-instruct', 'MICROSOFT'],
    // Embedding families
    ['bge-m3', 'BAAI'],
    ['BAAI/bge-large-en-v1.5', 'BAAI'],
    ['snowflake-arctic-embed', 'SNOWFLAKE'],
    ['snowflake-arctic-embed:335m', 'SNOWFLAKE'],
    ['jina-embeddings-v3', 'JINA'],
    ['jina-reranker-v2-base-multilingual', 'JINA'],
    ['voyage-3', 'VOYAGE'],
    ['voyage-3-lite', 'VOYAGE'],
    ['amazon.titan-embed-text-v2:0', 'AWS'],
    ['amazon.nova-pro-v1:0', 'NOVA'],
    ['granite-embedding', 'IBM'],
    ['ibm/granite-3-8b-instruct', 'IBM'],
    ['cohere.embed-english-v3', 'COHERE'],
    ['embed-multilingual-v3.0', 'COHERE'],
    // Cohere / xAI / Perplexity / Chinese labs
    ['command-r', 'COHERE'],
    ['command-r-plus-08-2024', 'COHERE'],
    ['aya-expanse', 'AYA'],
    ['grok-4', 'GROK'],
    ['x-ai/grok-3-mini', 'GROK'],
    ['sonar-pro', 'PERPLEXITY'],
    ['yi-large', 'YI'],
    ['kimi-k2-instruct', 'KIMI'],
    ['moonshotai/Kimi-K2-Instruct', 'KIMI'],
    ['moonshot-v1-8k', 'MOONSHOT'],
    ['glm-4.6', 'ZAI'],
    ['glm4:9b', 'CHATGLM'],
    ['minimax-m2', 'MINIMAX'],
    ['hunyuan-turbos', 'HUNYUAN'],
    ['doubao-seed-1.6', 'DOUBAO'],
    ['nvidia/llama-3.1-nemotron-70b-instruct', 'NVIDIA'],
    ['NousResearch/Hermes-3-Llama-3.1-8B', 'NOUS'],
    ['cognitivecomputations/dolphin-2.9-llama3-8b', 'DOLPHIN'],
    ['google/gemma-2-9b-it', 'GEMMA'],
    ['google/gemini-2.5-pro', 'GEMINI'],
    ['moonshotai/moonshot-v1-8k', 'MOONSHOT'],
    ['unknown-org/llama-3-finetune', 'META'],
    ['nemotron-mini', 'NVIDIA'],
    ['falcon3', 'TII'],
    ['exaone3.5', 'LG'],
    ['olmo2', 'AI2'],
    ['hermes3', 'NOUS'],
    ['dolphin-mixtral', 'MISTRAL'],
    ['dolphin3', 'DOLPHIN'],
    ['starcoder2:3b', 'HUGGINGFACE'],
    ['ai21.jamba-1-5-large-v1:0', 'AI21'],
    // Embedding families with vendor marks / Hugging Face
    ['nomic-embed-text', 'NOMIC'],
    ['nomic-ai/nomic-embed-text-v1.5', 'NOMIC'],
    ['mxbai-embed-large', 'MIXEDBREAD'],
    ['mixedbread-ai/mxbai-rerank-large-v1', 'MIXEDBREAD'],
    ['all-minilm', 'HUGGINGFACE'],
    ['all-minilm:l6-v2', 'HUGGINGFACE'],
    ['sentence-transformers/all-MiniLM-L6-v2', 'HUGGINGFACE'],
    ['paraphrase-multilingual', 'HUGGINGFACE'],
    // Generic ids → provider fallback
    ['rerank-v3.5', null],
    ['rerank-2', null],
    // Azure deployment names fall back to the provider
    ['prod-chat', null],
    ['my-deployment-eu', null],
    ['', null]
  ];
  for (const [id, expected] of cases) {
    test(`${id || '(empty)'} → ${expected}`, () => {
      expect(modelFamily(id)).toBe(expected as never);
    });
  }

  test('null / undefined', () => {
    expect(modelFamily(null)).toBeNull();
    expect(modelFamily(undefined)).toBeNull();
  });

  test('unknown Bedrock model still resolves via its vendor prefix', () => {
    expect(modelFamily('anthropic.some-future-model-v1:0')).toBe('CLAUDE');
    expect(modelFamily('us.meta.something-new-v1:0')).toBe('META');
  });

  test('an Azure deployment named after its model still gets the family', () => {
    expect(modelFamily('gpt-4o-prod')).toBe('OPENAI');
  });
});
