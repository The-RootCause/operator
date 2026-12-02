'use client';

import type { VariableSuggestion } from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import type { EnvironmentVariable } from '@/types/platform';
import type { ToolFormValues } from '../../schemas/tool';
import { detectAuth, ResolvedRequestPanel } from '../request-tab-parts';
import { HttpAuthCard, HttpEndpointCard } from './http-endpoint-auth-cards';
import { HttpRequestSectionCard, type RequestSection } from './http-request-section-card';
import { parseQueryPairs } from './tool-editor-utils';
import type { ToolEditorForm } from './use-tool-editor-form';

/**
 * Request tab for an HTTP tool: Endpoint, Authentication, Headers/Query/Body, plus the
 * resolved-request side rail. `requestSection` is owned by the view so it survives tab switches.
 */
export function HttpRequestTab({
  form,
  values,
  requestSection,
  onRequestSectionChange,
  onFormatJsonBody,
  variableSuggestions,
  inputNames,
  environmentVariables,
  envName
}: {
  form: ToolEditorForm;
  values: ToolFormValues;
  requestSection: RequestSection;
  onRequestSectionChange: (section: RequestSection) => void;
  onFormatJsonBody: () => void;
  variableSuggestions: VariableSuggestion[];
  inputNames: string[];
  environmentVariables: EnvironmentVariable[] | undefined;
  envName: string;
}) {
  const { httpMethod, httpUrl, httpHeaders, httpBodyType, httpBody } = values;

  // Request tab derived state: the credentials header the Authentication card edits, the
  // remaining plain headers, and the URL's query pairs (shown read-only under "Query").
  const auth = detectAuth(httpHeaders);
  const authUsesSecret = (environmentVariables ?? []).some(
    (v) => v.isSecret && auth.token.includes(`vars.${v.key}`)
  );
  const plainHeaderCount = httpHeaders.filter((h, i) => i !== auth.index && h.key.trim()).length;
  const queryPairs = parseQueryPairs(httpUrl);

  return (
    // Bleeds to the page edges: left column padded 24px 32px, the resolved-request
    // panel a full-height 400px side rail with its own border and subtle background.
    <div className='-mx-4 -mt-6 -mb-8 grid min-h-[calc(100vh-170px)] grid-cols-1 md:-mx-8 xl:grid-cols-[minmax(0,1fr)_400px]'>
      <div className='flex min-w-0 flex-col gap-4 px-4 py-6 md:px-8'>
        <HttpEndpointCard form={form} variableSuggestions={variableSuggestions} />
        <HttpAuthCard
          form={form}
          httpHeaders={httpHeaders}
          auth={auth}
          authUsesSecret={authUsesSecret}
          variableSuggestions={variableSuggestions}
        />
        <HttpRequestSectionCard
          form={form}
          requestSection={requestSection}
          onRequestSectionChange={onRequestSectionChange}
          httpBodyType={httpBodyType}
          authIndex={auth.index}
          plainHeaderCount={plainHeaderCount}
          queryPairs={queryPairs}
          onFormatJsonBody={onFormatJsonBody}
          variableSuggestions={variableSuggestions}
        />
      </div>

      <ResolvedRequestPanel
        method={httpMethod}
        url={httpUrl}
        headers={httpHeaders}
        body={
          httpBodyType === 'JSON' || httpBodyType === 'RAW'
            ? httpBody.trim() || null
            : httpBodyType === 'FORM_URLENCODED'
              ? values.httpFormBody
                  .filter((f) => f.key.trim())
                  .map((f) => `${f.key}=${f.value}`)
                  .join('&') || null
              : null
        }
        paramNames={inputNames}
        variables={environmentVariables}
        envName={envName}
      />
    </div>
  );
}
