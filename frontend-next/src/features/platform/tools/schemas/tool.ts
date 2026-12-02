import { z } from 'zod';
import type { HttpBodyType, HttpMethod, ToolKind, ToolParamBinding } from '@/types/platform';

// `toolFormSchema`/`TOOL_KINDS`. `JAVASCRIPT` added alongside a concurrent backend pass — see `types/platform.ts`'s `ToolKind`
// comment for the codegen-pending caveat. Extended for the structured Params builder, HTTP body
// type/form-body, and the Triggers section — see `tool-editor-view.tsx`'s header comment.
export const TOOL_KINDS = [
  'HTTP',
  'MCP_SERVER',
  'JAVA_BEAN',
  'LANGCHAIN4J_BUILTIN',
  'JAVASCRIPT'
] as const satisfies readonly ToolKind[];

export const TOOL_KIND_OPTIONS: { value: ToolKind; label: string }[] = TOOL_KINDS.map((kind) => ({
  value: kind,
  label: kind
}));

export const HTTP_METHODS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'] as const satisfies readonly HttpMethod[];

export const HTTP_METHOD_OPTIONS: { value: HttpMethod; label: string }[] = HTTP_METHODS.map((m) => ({
  value: m,
  label: m
}));

export const BODY_TYPES = ['JSON', 'FORM_URLENCODED', 'RAW', 'NONE'] as const satisfies readonly HttpBodyType[];

export const BODY_TYPE_OPTIONS: { value: HttpBodyType; label: string }[] = [
  { value: 'JSON', label: 'JSON' },
  { value: 'FORM_URLENCODED', label: 'Form URL-encoded' },
  { value: 'RAW', label: 'Raw text' },
  { value: 'NONE', label: 'None' }
];

/** A plain key/value row — reused for HTTP headers and the form-urlencoded body editor. */
const keyValueRowSchema = z.object({
  key: z.string(),
  value: z.string()
});
export type KeyValueRow = z.infer<typeof keyValueRowSchema>;

/** One "extract this out of the response into state" row — see `HttpImplementationBinding.responseMapping`. `fallback` is a raw text field here, coerced on submit (`coerceResponseMappingFallback`) since a response value's real type isn't known ahead of time the way a declared parameter's is. */
const toolResponseMappingRowSchema = z.object({
  responsePath: z.string(),
  stateKey: z.string(),
  fallback: z.string()
});
export type ToolResponseMappingRow = z.infer<typeof toolResponseMappingRowSchema>;

export const PARAM_TYPES = ['string', 'number', 'boolean', 'object', 'array'] as const;
export type ParamType = (typeof PARAM_TYPES)[number];

export const PARAM_TYPE_OPTIONS: { value: ParamType; label: string }[] = PARAM_TYPES.map((t) => ({
  value: t,
  label: t
}));

export const PARAM_SOURCES = ['AGENT', 'STATE', 'GLOBAL', 'SECRET', 'SYSTEM'] as const satisfies readonly ToolParamBinding['source'][];
export type ParamSource = (typeof PARAM_SOURCES)[number];

export const PARAM_SOURCE_OPTIONS: { value: ParamSource; label: string }[] = [
  { value: 'AGENT', label: 'Agent-provided' },
  { value: 'STATE', label: 'State-provided' },
  { value: 'GLOBAL', label: 'Global variable' },
  { value: 'SECRET', label: 'Secret variable' },
  { value: 'SYSTEM', label: 'System variable' }
];

/** One row of the structured Params builder — shape only (name/type/description/required); binding source lives separately, see `toolParamBindingSchema` below. */
const toolParamRowSchema = z.object({
  name: z.string(),
  type: z.enum(PARAM_TYPES),
  description: z.string(),
  required: z.boolean()
});
export type ToolParamRow = z.infer<typeof toolParamRowSchema>;

/**
 * Form-side representation of one property's `ToolParamBinding` — kept name-keyed and independent
 * of the structured `params` rows (rather than embedded on each row) so binding data survives
 * switching between the structured builder and the raw-JSON-Schema advanced escape hatch (see
 * `tool-editor/use-tool-editor-form.ts`'s `useAdvancedSchema` handling). `fallback` is a raw text field here —
 * coerced toward the property's declared type on submit (`buildToolParamBindings`).
 */
const toolParamBindingSchema = z.object({
  source: z.enum(PARAM_SOURCES),
  stateKey: z.string(),
  fallback: z.string(),
  varKey: z.string(),
  /** `SYSTEM` only — the `system.*` name. */
  systemKey: z.string()
});
export type ToolParamBindingFormValue = z.infer<typeof toolParamBindingSchema>;

export const EMPTY_PARAM_BINDING: ToolParamBindingFormValue = {
  source: 'AGENT',
  stateKey: '',
  fallback: '',
  varKey: '',
  systemKey: ''
};

export const toolFormSchema = z
  .object({
    // Deliberately unconstrained here (not `.min(1)`) — `name` is only ever rendered/editable on
    // the CREATE form (it's immutable once a tool exists, used only to derive the slug); the EDIT
    // form never mounts a `name` field at all. A single object schema shared by both `onSubmit`
    // validators can't itself tell create/edit apart, so the create-only "name is required" check
    // lives in `tool-editor/use-tool-editor-form.ts`'s `onSubmit` instead (a plain guard before calling
    // `createTool.mutateAsync`) rather than here.
    name: z.string(),
    description: z.string().min(1, 'Description is required'),
    kind: z.enum(TOOL_KINDS),
    jsonSchemaText: z.string().refine((value) => {
      try {
        JSON.parse(value);
        return true;
      } catch {
        return false;
      }
    }, 'Must be valid JSON'),
    // Structured Params builder — the default source of truth for `jsonSchemaText` (regenerated
    // from this array) unless `useAdvancedSchema` is on, in which case `jsonSchemaText` is edited
    // directly and this array is left stale until the user switches back (see `tool-editor/use-tool-editor-form.ts`).
    params: z.array(toolParamRowSchema),
    /** Name-keyed — see `toolParamBindingSchema` above. Applies in both structured and advanced mode. */
    paramBindings: z.record(z.string(), toolParamBindingSchema),
    /** Reveals the raw JSON Schema textarea in place of the structured Params builder. */
    useAdvancedSchema: z.boolean(),
    // HTTP-kind implementation binding fields — only validated/sent when kind === 'HTTP'.
    httpMethod: z.enum(HTTP_METHODS),
    httpUrl: z.string(),
    httpHeaders: z.array(keyValueRowSchema),
    httpBodyType: z.enum(BODY_TYPES),
    /** `RAW` body type only — sets the request's `Content-Type` header default. */
    httpBodyContentType: z.string(),
    /** `JSON`/`RAW` body types — a templated string. */
    httpBody: z.string(),
    /** `FORM_URLENCODED` body type — field name -> templated value. */
    httpFormBody: z.array(keyValueRowSchema),
    /** Response → state extraction rows — see `HttpImplementationBinding.responseMapping`. */
    httpResponseMapping: z.array(toolResponseMappingRowSchema),
    // JAVASCRIPT-kind implementation binding field.
    jsCode: z.string(),
    // Natural-language guidance for when the LLM should call this tool.
    triggerGuidance: z.string()
  })
  .superRefine((values, ctx) => {
    if (values.kind === 'HTTP' && !values.httpUrl.trim()) {
      ctx.addIssue({ code: 'custom', path: ['httpUrl'], message: 'URL is required for HTTP tools' });
    }
    if (values.kind === 'JAVASCRIPT' && !values.jsCode.trim()) {
      ctx.addIssue({ code: 'custom', path: ['jsCode'], message: 'Code is required for JavaScript tools' });
    }
  });

export type ToolFormValues = z.infer<typeof toolFormSchema>;

export const EMPTY_TOOL_FORM_VALUES: ToolFormValues = {
  name: '',
  description: '',
  kind: 'HTTP',
  jsonSchemaText: '{}',
  params: [],
  paramBindings: {},
  useAdvancedSchema: false,
  httpMethod: 'GET',
  httpUrl: '',
  httpHeaders: [],
  httpBodyType: 'JSON',
  httpBodyContentType: '',
  httpBody: '',
  httpFormBody: [],
  httpResponseMapping: [],
  jsCode: '',
  triggerGuidance: ''
};
