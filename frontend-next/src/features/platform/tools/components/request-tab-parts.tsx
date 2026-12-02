'use client';

/**
 * Presentational pieces of the tool editor's Request / Access tabs (2026-11 redesign):
 * template chips, the chip overlay for single-line variable inputs, the Authorization-header ⇄
 * auth-scheme mapping, the "Resolved request" side rail and the Access list. No new backend — the
 * auth card is a view over the tool's existing `headers` map, and the resolved preview substitutes
 * client-side from sample values + this environment's (non-secret) variable values.
 */
import * as React from 'react';
import Link from 'next/link';
import { useQueries, useQuery } from '@tanstack/react-query';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { IconTile } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { agentsQueryOptions, agentToolGrantsQueryOptions } from '@/features/platform/agents/api/queries';
import type { EnvironmentVariable } from '@/types/platform';
import type { KeyValueRow } from '../schemas/tool';

// ---- template chips --------------------------------------------------------------------------

const TOKEN_RE = /(\{\{[^}]*\}\})/g;

/** `vars.*` primary, `input.*` brand, anything else (`state.*`, …) neutral chips. */
function chipTone(ref: string): string {
  if (ref.startsWith('vars.')) return 'bg-primary-soft text-primary-text border-primary-border';
  if (ref.startsWith('input.')) return 'bg-brand-soft text-brand-text border-brand-border';
  return 'bg-surface-sunken text-ink-2 border-border';
}

/** A template string with every `{{ref}}` drawn as the design's inline chip (braces dropped). */
export function TemplateChips({ text }: { text: string }) {
  return (
    <>
      {text.split(TOKEN_RE).map((part, i) => {
        if (!part) return null;
        if (part.startsWith('{{') && part.endsWith('}}')) {
          const ref = part.slice(2, -2).trim();
          return (
            <span key={i} className={cn('rounded-badge border px-1.5 py-px whitespace-nowrap', chipTone(ref))}>
              {ref}
            </span>
          );
        }
        return (
          <span key={i} className='whitespace-pre'>
            {part}
          </span>
        );
      })}
    </>
  );
}

/**
 * Wraps one single-line `{{`-autocomplete input: while it isn't focused the raw text is hidden and
 * the same value is drawn on top as chips; focusing reveals the editable raw text.
 * Purely visual — the wrapped input keeps all of its own behaviour.
 */
export function ChipOverlay({
  value,
  className,
  overlayClassName,
  children
}: {
  value: string;
  className?: string;
  overlayClassName?: string;
  children: React.ReactNode;
}) {
  const hasTokens = /\{\{[^}]*\}\}/.test(value);
  return (
    <div
      className={cn(
        'group/chips relative min-w-0',
        hasTokens && '[&:not(:focus-within)_input]:text-transparent',
        className
      )}
    >
      {children}
      {hasTokens && (
        <div
          aria-hidden
          className={cn(
            'pointer-events-none absolute inset-0 flex items-center gap-[3px] overflow-hidden group-focus-within/chips:hidden',
            overlayClassName
          )}
        >
          <TemplateChips text={value} />
        </div>
      )}
    </div>
  );
}

// ---- Authorization header ⇄ auth scheme ------------------------------------------------------

export type AuthScheme = 'NONE' | 'BEARER' | 'API_KEY' | 'BASIC';

export const AUTH_SCHEMES: { value: AuthScheme; label: string }[] = [
  { value: 'NONE', label: 'None' },
  { value: 'BEARER', label: 'Bearer' },
  { value: 'API_KEY', label: 'API key' },
  { value: 'BASIC', label: 'Basic' }
];

/** Which header (if any) carries the tool's credentials, read from the plain headers list. */
export function detectAuth(headers: KeyValueRow[]): { scheme: AuthScheme; index: number; token: string } {
  for (let i = 0; i < headers.length; i++) {
    const key = headers[i].key.trim().toLowerCase();
    const value = headers[i].value;
    if (key === 'authorization') {
      if (/^bearer\s/i.test(value)) return { scheme: 'BEARER', index: i, token: value.replace(/^bearer\s+/i, '') };
      if (/^basic\s/i.test(value)) return { scheme: 'BASIC', index: i, token: value.replace(/^basic\s+/i, '') };
    }
    if (key === 'x-api-key') return { scheme: 'API_KEY', index: i, token: value };
  }
  return { scheme: 'NONE', index: -1, token: '' };
}

function authHeader(scheme: AuthScheme, token: string): KeyValueRow | null {
  if (scheme === 'BEARER') return { key: 'Authorization', value: `Bearer ${token}` };
  if (scheme === 'BASIC') return { key: 'Authorization', value: `Basic ${token}` };
  if (scheme === 'API_KEY') return { key: 'X-API-Key', value: token };
  return null;
}

/** The headers list with the credentials header replaced (or removed for `NONE`). */
export function withAuth(headers: KeyValueRow[], scheme: AuthScheme, token: string): KeyValueRow[] {
  const current = detectAuth(headers);
  const rest = headers.filter((_, i) => i !== current.index);
  const next = authHeader(scheme, token);
  return next ? [next, ...rest] : rest;
}

// ---- resolved request ------------------------------------------------------------------------

type Segment = { text: string; tone: 'plain' | 'value' | 'token' };

function resolveTemplate(
  text: string,
  samples: Record<string, string>,
  vars: Map<string, EnvironmentVariable>
): Segment[] {
  return text
    .split(TOKEN_RE)
    .filter(Boolean)
    .map((part): Segment => {
      if (!(part.startsWith('{{') && part.endsWith('}}'))) return { text: part, tone: 'plain' };
      const ref = part.slice(2, -2).trim();
      if (ref.startsWith('input.')) {
        const sample = samples[ref.slice(6)];
        return sample ? { text: sample, tone: 'value' } : { text: part, tone: 'token' };
      }
      if (ref.startsWith('vars.')) {
        const v = vars.get(ref.slice(5));
        if (v?.isSecret) return { text: '••••••', tone: 'plain' };
        if (v?.value != null) return { text: v.value, tone: 'plain' };
      }
      return { text: part, tone: 'token' };
    });
}

function Segments({ segments }: { segments: Segment[] }) {
  return (
    <>
      {segments.map((s, i) =>
        s.tone === 'plain' ? (
          <React.Fragment key={i}>{s.text}</React.Fragment>
        ) : (
          <span key={i} className='text-brand-bright'>
            {s.text}
          </span>
        )
      )}
    </>
  );
}

/**
 * The Request tab's right rail: sample values for the tool's parameters, then the request as it would
 * be sent — `{{input.*}}` from the samples, `{{vars.*}}` from this environment's variables (secret
 * values are never readable here, so they show masked), `{{state.*}}` left as a reference (only
 * known per conversation). The footer checks every `vars.*` / `input.*` reference resolves here.
 */
export function ResolvedRequestPanel({
  method,
  url,
  headers,
  body,
  paramNames,
  variables,
  envName
}: {
  method: string;
  url: string;
  headers: KeyValueRow[];
  body: string | null;
  paramNames: string[];
  variables: EnvironmentVariable[] | undefined;
  envName: string;
}) {
  const [samples, setSamples] = React.useState<Record<string, string>>({});
  const vars = React.useMemo(() => new Map((variables ?? []).map((v) => [v.key, v] as const)), [variables]);
  const liveHeaders = headers.filter((h) => h.key.trim());

  const refs = new Set<string>();
  for (const text of [url, ...liveHeaders.map((h) => h.value), body ?? '']) {
    for (const m of text.matchAll(/\{\{([^}]*)\}\}/g)) refs.add(m[1].trim());
  }
  const checked = [...refs].filter((r) => r.startsWith('vars.') || r.startsWith('input.'));
  const missing = checked.filter((r) =>
    r.startsWith('vars.') ? !vars.has(r.slice(5)) : !paramNames.includes(r.slice(6))
  );

  return (
    <div className='bg-surface-subtle border-border flex min-w-0 flex-col gap-3.5 border-l p-[22px]'>
      <div className='flex items-center gap-2'>
        <Icons.eye size={19} className='text-primary shrink-0' />
        <span className='text-ink flex-1 text-title font-semibold'>Resolved request</span>
        <span className='text-ink-4 text-xs'>with sample values</span>
      </div>
      {paramNames.length > 0 && (
        <div className='flex flex-col gap-2 text-meta'>
          {paramNames.map((name) => (
            <label key={name} className='flex items-center gap-2'>
              <span className='text-brand-text w-[130px] shrink-0 truncate font-mono'>{name}</span>
              <input
                value={samples[name] ?? ''}
                onChange={(e) => setSamples((prev) => ({ ...prev, [name]: e.target.value }))}
                placeholder='sample value'
                className='border-border-strong bg-card text-ink placeholder:text-ink-5 focus-visible:border-primary h-[30px] min-w-0 flex-1 rounded-nav border px-2 outline-none'
              />
            </label>
          ))}
        </div>
      )}
      <pre className='bg-inverse text-inverse-foreground m-0 min-h-[260px] flex-1 overflow-auto rounded-tile p-4 font-mono text-xs leading-[1.8] whitespace-pre-wrap break-all'>
        <span className='text-code-method'>{method}</span>{' '}
        <Segments segments={resolveTemplate(url || '<url>', samples, vars)} />
        {liveHeaders.length > 0 && '\n'}
        {liveHeaders.map((h, i) => (
          <React.Fragment key={i}>
            {'\n'}
            <span className='text-code-key'>{h.key}</span>: <Segments segments={resolveTemplate(h.value, samples, vars)} />
          </React.Fragment>
        ))}
        {body ? (
          <>
            {'\n\n'}
            <Segments segments={resolveTemplate(body, samples, vars)} />
          </>
        ) : null}
      </pre>
      {checked.length > 0 &&
        (missing.length === 0 ? (
          <div className='text-success flex items-center gap-2 text-meta'>
            <Icons.circleCheck size={17} className='shrink-0' />
            All {checked.length} variables resolve on {envName}
          </div>
        ) : (
          <div className='text-warning flex items-start gap-2 text-meta'>
            <Icons.warning size={17} className='shrink-0' />
            <span>
              {missing.length} of {checked.length} don&apos;t resolve on {envName}:{' '}
              <span className='font-mono'>{missing.join(', ')}</span>
            </span>
          </div>
        ))}
    </div>
  );
}

// ---- access ----------------------------------------------------------------------------------

/** The env's agents that are granted this tool — the agents list + one tool-grants call per agent. */
export function useToolGrantees(envId: string, toolId: string | undefined) {
  const { data: agents = [], isLoading } = useQuery(agentsQueryOptions(envId));
  const grants = useQueries({
    queries: agents.map((a) => ({ ...agentToolGrantsQueryOptions(envId, a.id), staleTime: 30_000 }))
  });
  const loaded = !isLoading && grants.every((q) => q.isSuccess);
  const grantees = toolId ? agents.filter((a, i) => grants[i]?.data?.some((g) => g.id === toolId)) : [];
  return { grantees, loaded };
}

/** Access tab — which agents can call this tool, each linking to its editor's tool settings. */
export function ToolAccessPanel({
  envId,
  toolId,
  agentsBase
}: {
  envId: string;
  toolId: string;
  agentsBase: string;
}) {
  const { grantees, loaded } = useToolGrantees(envId, toolId);
  return (
    <section className='bg-card border-border flex max-w-[880px] flex-col rounded-card border'>
      <header className='border-surface-sunken flex items-center justify-between gap-3 border-b px-5 py-3.5'>
        <h3 className='text-ink text-sm font-semibold'>Granted to</h3>
        <span className='text-ink-4 text-xs'>Grant or remove it from each agent&apos;s Tools card</span>
      </header>
      {!loaded ? (
        <div className='p-5'>
          <Skeleton active paragraph={{ rows: 1 }} title={false} />
        </div>
      ) : grantees.length === 0 ? (
        <p className='text-ink-4 px-5 py-4 text-body'>No agent can call this tool yet.</p>
      ) : (
        <ul className='divide-surface-sunken divide-y'>
          {grantees.map((a) => (
            <li key={a.id} className='flex items-center gap-3 px-5 py-3.5 text-body'>
              <IconTile tone='primary' size={32}>
                <Icons.agents size={19} />
              </IconTile>
              <span className='flex min-w-0 flex-1 flex-col gap-0.5'>
                <span className='text-ink font-semibold'>{a.name}</span>
                <span className='text-ink-4 truncate font-mono text-xs'>{a.slug}</span>
              </span>
              <Link href={`${agentsBase}/${a.id}`} className='text-primary hover:text-primary-hover text-xs hover:underline'>
                Open
              </Link>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
