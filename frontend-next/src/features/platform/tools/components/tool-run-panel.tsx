'use client';

import { useTestRunTool } from '../api/mutations';
import { STATUS_COLORS } from '@/components/platform/status-colors';
import {
  Alert,
  Button,
  Empty,
  Input,
  InputNumber,
  Space,
  Switch,
  Tag,
  Tooltip,
  Typography
} from 'antd';
import * as React from 'react';
import { toast } from 'sonner';
import type {
  ToolConsoleLogEntry,
  ToolKind,
  ToolParamBinding,
  ToolTestRunResult
} from '@/types/platform';

const { Text, Paragraph } = Typography;

interface JsonSchemaProperty {
  type?: string;
  description?: string;
}

/** Best-effort read of a JSON Schema's top-level `properties` — anything else falls back to a text input. */
function readTopLevelProperties(
  schema: Record<string, unknown>
): Record<string, JsonSchemaProperty> {
  const props = schema.properties;
  if (!props || typeof props !== 'object') return {};
  return props as Record<string, JsonSchemaProperty>;
}

function coerceInputValue(raw: string | number | boolean | undefined, type: string | undefined) {
  if (type === 'number' || type === 'integer')
    return typeof raw === 'number' ? raw : Number(raw ?? 0);
  if (type === 'boolean') return typeof raw === 'boolean' ? raw : raw === 'true';
  return raw ?? '';
}

/** `Typography.Text`'s `type` prop values — `undefined` renders the default (unstyled) text color. */
const LOG_LEVEL_TEXT_TYPE: Record<ToolConsoleLogEntry['level'], 'warning' | 'danger' | undefined> =
  {
    log: undefined,
    warn: 'warning',
    error: 'danger'
  };

/**
 * "Run" panel content — calls `POST /api/v1/tools/test-run` (hand-typed, see `../api/service.ts`'s
 * `testRunTool` comment) against the *in-progress, possibly-unsaved* tool definition passed in from
 * the editor (`kind`/`jsonSchema`/`implementationBinding`), plus test `input` values derived from
 * the tool's own `jsonSchema` top-level properties (one simple input per property — no generic
 * JSON-Schema-driven form component exists elsewhere in this codebase to reuse, see
 * `tool-editor/params-builder.tsx`).
 *
 * `paramBindings` (the tool's own draft default bindings, same shape sent to the backend on save)
 * narrows which properties get a manual input at all: a `GLOBAL`/`SECRET`-bound parameter is always
 * resolved server-side from an environment variable, so letting a tester type a value for it here
 * would be misleading — the real call ignores it. `AGENT` (the default, no binding entry) and
 * `STATE` (useful to override for a test run — see its tooltip) still get manual inputs.
 *
 * No outer `Card`/heading of its own — rather than a permanently-visible sidebar panel taking up
 * space, the tool editor opens this inside a `Modal` on demand (a compact "Run" button) instead of always rendering a whole column; the modal
 * itself supplies the title/chrome.
 */
export function ToolRunPanel({
  envId,
  kind,
  jsonSchemaText,
  implementationBinding,
  paramBindings
}: {
  envId: string;
  kind: ToolKind;
  jsonSchemaText: string;
  implementationBinding: Record<string, unknown>;
  paramBindings?: Record<string, ToolParamBinding>;
}) {
  const testRun = useTestRunTool();
  const [result, setResult] = React.useState<ToolTestRunResult | null>(null);
  const [inputValues, setInputValues] = React.useState<Record<string, string | number | boolean>>(
    {}
  );

  let parsedSchema: Record<string, unknown> | null = null;
  let schemaError: string | null = null;
  try {
    parsedSchema = JSON.parse(jsonSchemaText) as Record<string, unknown>;
  } catch {
    schemaError = 'Fix the JSON Schema above before running — it must be valid JSON.';
  }
  const properties = parsedSchema ? readTopLevelProperties(parsedSchema) : {};
  const propertyNames = Object.keys(properties);
  const editablePropertyNames = propertyNames.filter((name) => {
    const source = paramBindings?.[name]?.source ?? 'AGENT';
    return source === 'AGENT' || source === 'STATE';
  });
  const nonEditablePropertyNames = propertyNames.filter(
    (name) => !editablePropertyNames.includes(name)
  );

  async function handleRun() {
    if (!parsedSchema) return;
    // Only send manually-entered values for the editable (AGENT/STATE) properties — a
    // GLOBAL/SECRET-bound one is never shown a manual input at all (see `editablePropertyNames`
    // above), so there's nothing meaningful to send for it; the backend resolves it from
    // `paramBindings` the same way a real call would.
    const input: Record<string, unknown> = {};
    for (const name of editablePropertyNames) {
      input[name] = coerceInputValue(inputValues[name], properties[name]?.type);
    }
    try {
      const runResult = await testRun.mutateAsync({
        kind,
        jsonSchema: parsedSchema,
        implementationBinding,
        paramBindings,
        input,
        environmentId: envId
      });
      setResult(runResult);
    } catch {
      toast.error(
        "Couldn't run this tool. Check the console log below, or the backend is unreachable."
      );
    }
  }

  function renderPropertyInput(name: string, prop: JsonSchemaProperty) {
    const value = inputValues[name];
    if (prop.type === 'boolean') {
      return (
        <Switch
          checked={typeof value === 'boolean' ? value : false}
          onChange={(checked) => setInputValues((v) => ({ ...v, [name]: checked }))}
        />
      );
    }
    if (prop.type === 'number' || prop.type === 'integer') {
      return (
        <InputNumber
          style={{ width: '100%' }}
          value={typeof value === 'number' ? value : undefined}
          onChange={(v) => setInputValues((cur) => ({ ...cur, [name]: v ?? 0 }))}
        />
      );
    }
    return (
      <Input
        value={typeof value === 'string' ? value : ''}
        onChange={(e) => setInputValues((cur) => ({ ...cur, [name]: e.target.value }))}
        placeholder={prop.description}
      />
    );
  }

  return (
    <>
      <Space orientation='vertical' style={{ width: '100%' }} size='middle'>
        {schemaError ? (
          <Alert type='warning' showIcon message={schemaError} />
        ) : propertyNames.length === 0 ? (
          <Empty
            description='No parameters declared in the JSON Schema — this tool takes no input.'
            image={Empty.PRESENTED_IMAGE_SIMPLE}
          />
        ) : (
          <Space orientation='vertical' style={{ width: '100%' }}>
            {editablePropertyNames.map((name) => (
              <div key={name}>
                <Space size={4}>
                  <Text className='font-mono text-xs'>{name}</Text>
                  {paramBindings?.[name]?.source === 'STATE' && (
                    <Tooltip title='Bound to a conversation-state key in real use — overriding it here only affects this test run, not the state value itself.'>
                      <Tag
                        color={STATUS_COLORS.primary}
                        style={{ fontSize: 'var(--font-size-2xs)', lineHeight: '14px', padding: '0 4px', margin: 0 }}
                      >
                        state override
                      </Tag>
                    </Tooltip>
                  )}
                </Space>
                {renderPropertyInput(name, properties[name])}
              </div>
            ))}
            {nonEditablePropertyNames.length > 0 && (
              <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
                {nonEditablePropertyNames
                  .map((name) => `${name} (${paramBindings?.[name]?.source.toLowerCase()})`)
                  .join(', ')}{' '}
                — resolved automatically from this environment&apos;s variables at call time, not
                entered here.
              </Text>
            )}
          </Space>
        )}

        <Button
          type='primary'
          onClick={handleRun}
          loading={testRun.isPending}
          disabled={!!schemaError}
        >
          Run
        </Button>

        {result && (
          <div style={{ borderTop: '1px solid var(--border)', paddingTop: 12 }}>
            <Space orientation='vertical' style={{ width: '100%' }} size='small'>
              <Space>
                <Tag color={result.success ? STATUS_COLORS.good : STATUS_COLORS.bad}>
                  {result.success ? 'Success' : 'Failed'}
                </Tag>
                <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
                  {result.durationMs}ms
                </Text>
              </Space>

              {result.error && <Alert type='error' showIcon message={result.error} />}

              <div>
                <Text strong style={{ fontSize: 'var(--font-size-xs)' }}>
                  Output
                </Text>
                <pre
                  style={{
                    background: 'var(--surface-sunken)',
                    padding: 8,
                    fontSize: 'var(--font-size-xs)',
                    maxHeight: 240,
                    overflow: 'auto',
                    margin: '4px 0 0'
                  }}
                >
                  {typeof result.output === 'string'
                    ? result.output
                    : JSON.stringify(result.output, null, 2)}
                </pre>
              </div>

              <div>
                <Text strong style={{ fontSize: 'var(--font-size-xs)' }}>
                  Console
                </Text>
                {result.consoleLogs.length === 0 ? (
                  <Paragraph type='secondary' style={{ fontSize: 'var(--font-size-xs)', margin: '4px 0 0' }}>
                    Nothing logged.
                  </Paragraph>
                ) : (
                  <div
                    style={{
                      background: 'var(--surface-sunken)',
                      padding: 8,
                      maxHeight: 200,
                      overflow: 'auto',
                      marginTop: 4
                    }}
                  >
                    {result.consoleLogs.map((entry, idx) => (
                      <div key={idx} className='font-mono text-xs'>
                        <Text type={LOG_LEVEL_TEXT_TYPE[entry.level]}>
                          [{entry.level}] {entry.message}
                        </Text>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </Space>
          </div>
        )}
      </Space>
    </>
  );
}
