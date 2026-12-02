// The `field.SelectField`'s underlying Select (Base UI, `@/components/ui/select`) treats an empty
// string value as "nothing selected" (shows the placeholder) rather than as a real, re-selectable
// item — so an explicit "No fallback" choice needs its own sentinel value to be selectable at all
// once some other option has been picked. Converted back to `null` at submit time; never sent to
// the backend.
export const NO_FALLBACK = '__none__';

export type NumberFieldName =
  | 'temperature'
  | 'maxTokens'
  | 'maxRetries'
  | 'retryInitialDelayMs'
  | 'retryBackoffMultiplier';

/** Short tile labels ("Compatible", "Azure", "Bedrock"); full label on hover. */
export const PROVIDER_SHORT_LABEL: Record<string, string> = {
  OPENAI: 'OpenAI',
  ANTHROPIC: 'Anthropic',
  OLLAMA: 'Ollama',
  OPENAI_COMPATIBLE: 'Compatible',
  AZURE_OPENAI: 'Azure',
  BEDROCK: 'Bedrock'
};
