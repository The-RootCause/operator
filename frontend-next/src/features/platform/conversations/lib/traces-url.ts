/**
 * Deep links into an external trace viewer (Phoenix, Arize, Braintrust, Langfuse, Honeycomb, ...).
 * The backend exports OTLP/OpenInference spans to whatever is configured; the UI only knows a URL
 * template, `NEXT_PUBLIC_TRACES_URL_TEMPLATE` (inlined at build time), with optional placeholders:
 *   {traceId}        OTel trace id
 *   {conversationId} platform conversation id
 *   {sessionId}      alias of {conversationId} (the spans' OpenInference `session.id`)
 */
const PLACEHOLDER = /\{(traceId|conversationId|sessionId)\}/g;

export interface TracesUrlVars {
  traceId?: string | null;
  conversationId?: string | null;
}

/**
 * Fills the template. Returns null when no template is configured, or when a placeholder the
 * template uses has no value — so a link never points at a half-filled URL.
 */
export function tracesUrl(
  vars: TracesUrlVars,
  template: string | undefined = process.env.NEXT_PUBLIC_TRACES_URL_TEMPLATE
): string | null {
  const tpl = template?.trim();
  if (!tpl) return null;
  const values: Record<string, string | null | undefined> = {
    traceId: vars.traceId,
    conversationId: vars.conversationId,
    sessionId: vars.conversationId
  };
  let missing = false;
  const url = tpl.replace(PLACEHOLDER, (_, key: string) => {
    const v = values[key];
    if (!v) {
      missing = true;
      return '';
    }
    return encodeURIComponent(v);
  });
  return missing ? null : url;
}
