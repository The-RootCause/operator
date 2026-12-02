/**
 * Connection-field schemas for the Credentials / Connection wizard steps, rendered GENERICALLY
 * (`components/platform/connection-wizard/provider-fields-form.tsx`) so any provider the backend
 * catalog adds (LangChain4j has dozens) works without a UI change.
 *
 * Source of truth, in order:
 *  1. Vector databases: `GET /projects/{id}/vector-databases/catalog/{provider}/fields` (contract §3).
 *  2. Language models / rerankers: the contract has no fields endpoint yet. `fields` on the catalog
 *     entry is used when the backend sends it (requested in the frontend report); otherwise the
 *     fallback below. The API key itself is NOT a field here — every wizard's credential picker
 *     (existing secret / paste) handles it; `needsKey: false` hides that picker.
 */
import type { ConnectionType, VectorDbField } from './types';

export interface ProviderFieldSchema {
  needsKey: boolean;
  /** The key field exists but may be optional (OpenAI-compatible, Qdrant self-hosted). Default = needsKey. */
  keyRequired?: boolean;
  /** Backend label for the key ("API key", "Bearer token"). */
  keyLabel?: string | null;
  keyHelp?: string | null;
  /** Env-var name suggested when pasting a key (`OPENAI_KEY`). */
  suggestedSecretName: string;
  fields: VectorDbField[];
}

const BASE_URL: VectorDbField = {
  key: 'baseUrl',
  label: 'Base URL',
  type: 'url',
  required: true,
  placeholder: 'https://llm.internal.example.com/v1',
  help: 'Any endpoint that speaks the OpenAI chat-completions API.'
};

const LM: Record<string, Partial<ProviderFieldSchema>> = {
  OPENAI: {},
  ANTHROPIC: {},
  AZURE_OPENAI: {
    fields: [
      { key: 'endpoint', label: 'Endpoint', type: 'url', required: true, placeholder: 'https://acme.openai.azure.com' },
      { key: 'apiVersion', label: 'API version', type: 'text', required: false, placeholder: '2024-10-21' }
    ]
  },
  BEDROCK: {
    suggestedSecretName: 'AWS_SECRET_ACCESS_KEY',
    fields: [
      { key: 'accessKeyId', label: 'Access key ID', type: 'text', required: true, placeholder: 'AKIA…' },
      {
        key: 'region',
        label: 'Region',
        type: 'select',
        required: true,
        options: ['us-east-1', 'us-west-2', 'eu-central-1', 'eu-west-1', 'ap-northeast-1'].map((r) => ({ value: r, label: r }))
      }
    ]
  },
  VERTEX_AI: {
    suggestedSecretName: 'GCP_SERVICE_ACCOUNT_JSON',
    fields: [
      { key: 'projectId', label: 'GCP project', type: 'text', required: true, placeholder: 'acme-prod' },
      { key: 'location', label: 'Location', type: 'text', required: true, placeholder: 'us-central1' }
    ]
  },
  OPENAI_COMPATIBLE: { fields: [BASE_URL], needsKey: true },
  OLLAMA: { needsKey: false, fields: [{ ...BASE_URL, placeholder: 'http://ollama:11434', help: 'Where your Ollama server listens.' }] }
};

const RR: Record<string, Partial<ProviderFieldSchema>> = {
  CUSTOM_HTTP: {
    fields: [
      {
        key: 'baseUrl',
        label: 'Scoring endpoint',
        type: 'url',
        required: true,
        placeholder: 'https://rerank.internal.example.com/score',
        help: 'POST {query, documents[]} and return {scores[]}.'
      }
    ]
  },
  XINFERENCE: { needsKey: false, fields: [{ ...BASE_URL, placeholder: 'http://xinference:9997', help: undefined }] },
  ONNX_LOCAL: { needsKey: false, fields: [{ key: 'modelPath', label: 'Model path', type: 'text', required: true, placeholder: '/models/bge-reranker.onnx' }] }
};

export function secretNameFor(provider: string) {
  return `${provider.replace(/_(AI|RERANK)$/, '')}_KEY`;
}

export function fallbackProviderFields(type: ConnectionType, provider: string): ProviderFieldSchema {
  const spec = (type === 'LANGUAGE_MODEL' ? LM : type === 'RERANKER' ? RR : {})[provider] ?? {};
  return {
    needsKey: spec.needsKey ?? true,
    keyRequired: spec.needsKey ?? true,
    suggestedSecretName: spec.suggestedSecretName ?? secretNameFor(provider),
    fields: spec.fields ?? []
  };
}
