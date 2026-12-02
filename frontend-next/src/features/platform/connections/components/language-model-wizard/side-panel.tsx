'use client';

/** "This connection" side panel — computed client-side from the draft (contract §1). */

import {
  SummaryDivider,
  SummaryNote,
  SummaryPanel,
  SummaryRow,
  SummaryRows
} from '@/components/platform/connection-wizard/primitives';
import type { DiscoveredModel } from '@/features/platform/connections/types';
import type { Environment } from '@/types/platform';
import { formatInt, testPassed, type Draft } from './state';

export interface SidePanelContext {
  draft: Draft;
  step: number;
  credentialRef: string | null;
  needsKey: boolean;
  list: DiscoveredModel[];
  total: number;
  fallbackName: string | null;
  environments: Environment[];
  /** Enabled environments whose key is missing. */
  missingKeyEnvs: Environment[];
  secretName: string | null;
}

export function LanguageModelSidePanel(ctx: SidePanelContext) {
  const { draft, step } = ctx;
  const on = draft.models.filter((m) => m.enabled);
  const defChat = on.find((m) => m.role === 'DEFAULT_CHAT')?.id ?? null;
  const defEmb = on.find((m) => m.role === 'DEFAULT_EMBEDDING')?.id ?? null;

  const keyRow = ctx.needsKey ? (
    <SummaryRow label='Key' tone={ctx.credentialRef ? 'secret' : 'muted'}>
      {ctx.credentialRef ?? 'Not set'}
    </SummaryRow>
  ) : (
    <SummaryRow label='Key' tone='muted'>
      None
    </SummaryRow>
  );

  if (step === 0)
    return (
      <SummaryPanel>
        <SummaryRows>
          {keyRow}
          {draft.verify?.ok && draft.verify.keyHint && (
            <SummaryRow label='Verified key' mono>
              {draft.verify.keyHint}
            </SummaryRow>
          )}
          {ctx.draft.cred.fields.baseUrl && (
            <SummaryRow label='Endpoint' mono>
              {ctx.draft.cred.fields.baseUrl}
            </SummaryRow>
          )}
        </SummaryRows>
        <SummaryDivider />
        {ctx.needsKey ? (
          <SummaryNote>
            The key stays in your environments’ secrets. This connection only stores a reference to
            it, so each environment can use its own key.
          </SummaryNote>
        ) : (
          <SummaryNote>
            No key is used: requests go straight to this endpoint. Add a key only if it asks for
            one.
          </SummaryNote>
        )}
      </SummaryPanel>
    );

  const modelRows = (
    <>
      <SummaryRow label='Models on'>
        {on.length} of {ctx.total}
      </SummaryRow>
      <SummaryRow label='Default chat' mono={!!defChat} tone={defChat ? undefined : 'muted'}>
        {defChat ?? 'None'}
      </SummaryRow>
    </>
  );
  const fallbackRow = (
    <SummaryRow label='Fallback' tone={ctx.fallbackName ? undefined : 'muted'}>
      {ctx.fallbackName ?? 'None'}
    </SummaryRow>
  );
  const embeddingNote = defEmb && (
    <SummaryNote>
      Changing the default embedding model later means re-indexing knowledge. Pick it carefully.
    </SummaryNote>
  );

  if (step === 1)
    return (
      <SummaryPanel>
        <SummaryRows>
          {keyRow}
          {modelRows}
          {fallbackRow}
        </SummaryRows>
        {embeddingNote && (
          <>
            <SummaryDivider />
            {embeddingNote}
          </>
        )}
      </SummaryPanel>
    );

  // step 3 — everything
  const envOn = ctx.environments.filter((e) => draft.envs[e.id]);
  const passed = testPassed(draft);
  return (
    <SummaryPanel>
      <SummaryRows>
        {keyRow}
        {modelRows}
        {defEmb && (
          <SummaryRow label='Default embedding' mono>
            {defEmb}
          </SummaryRow>
        )}
        {fallbackRow}
        <SummaryRow label='Limits'>
          {formatInt(draft.limits.maxOutputTokens)} tok · {draft.limits.timeoutSeconds ?? '—'} s
        </SummaryRow>
        <SummaryRow label='Retries'>{draft.limits.retries ?? '—'}</SummaryRow>
        {draft.limits.promptCache?.enabled && (
          <SummaryRow label='Prompt cache'>On · {draft.limits.promptCache.ttl === '1h' ? '1 hour' : '5 min'}</SummaryRow>
        )}
        <SummaryRow label='Test' tone={passed ? undefined : 'muted'}>
          {passed && draft.test
            ? `${draft.test.checksPassed} of ${draft.test.checksTotal} passed`
            : 'Not run yet'}
        </SummaryRow>
        <SummaryRow label='Environments'>
          {envOn.length} of {ctx.environments.length}
        </SummaryRow>
      </SummaryRows>
      <SummaryDivider />
      {ctx.missingKeyEnvs.length > 0 ? (
        <SummaryNote icon='error' tone='danger'>
          {ctx.missingKeyEnvs.map((e) => e.name).join(', ')}{' '}
          {ctx.missingKeyEnvs.length === 1 ? 'has' : 'have'} no{' '}
          <span className='font-mono text-xs'>{ctx.secretName}</span> yet. Agents there can’t use
          these models until you add it.
        </SummaryNote>
      ) : ctx.needsKey ? (
        <SummaryNote icon='check_circle' tone='success'>
          Every environment you turned on has the key.
        </SummaryNote>
      ) : (
        <SummaryNote>No key needed: every environment you turned on uses this endpoint as is.</SummaryNote>
      )}
      {embeddingNote}
    </SummaryPanel>
  );
}
