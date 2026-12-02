'use client';

/** "This connection" side panel. Hidden on the Test step. */

import { credentialRefOf, type CredentialState } from '@/components/platform/connection-wizard/credentials';
import { SummaryDivider, SummaryNote, SummaryPanel, SummaryRow, SummaryRows } from '@/components/platform/connection-wizard/primitives';
import type { Environment } from '@/types/platform';
import type { KnowledgeBaseOption } from '../../api/service';
import type { VectorDbField, VectorDbIndex, VectorDbPayload } from '../../types';
import { primaryHost, SIMILARITY_LABELS } from './util';

export function VectorDbSidePanel({
  step,
  fields,
  cred,
  needsKey,
  keyLabel,
  keyRef,
  index,
  environments,
  useInKnowledge,
  knowledgeBases,
  skippedNames
}: {
  step: number;
  fields: VectorDbField[];
  cred: CredentialState;
  needsKey: boolean;
  keyLabel: string;
  /** What will be sent (null = no key). */
  keyRef: string | null;
  index: VectorDbIndex;
  environments: Environment[];
  useInKnowledge: VectorDbPayload['useInKnowledge'];
  knowledgeBases: KnowledgeBaseOption[];
  skippedNames: string[];
}) {
  const host = primaryHost(fields, cred.fields);
  const ref = keyRef ?? (cred.mode === 'existing' ? credentialRefOf(cred) : null);
  const n = environments.length;
  const moving = knowledgeBases.filter((kb) => useInKnowledge.knowledgeBaseIds.includes(kb.id));
  return (
    <SummaryPanel>
      <SummaryRows>
        <SummaryRow label='Cluster' mono tone={host ? undefined : 'muted'}>
          {host ?? 'Not set'}
        </SummaryRow>
        {needsKey && (
          <SummaryRow label={keyLabel} tone={ref ? 'secret' : 'muted'}>
            {ref ?? 'None'}
          </SummaryRow>
        )}
        {step >= 1 && (
          <>
            <SummaryRow label='Collections'>
              {index.separatePerEnvironment ? `${n}, one per env` : '1, shared'}
            </SummaryRow>
            <SummaryRow label='Vector size' mono tone={index.dimensions ? undefined : 'muted'}>
              {index.dimensions ? `${index.dimensions} · ${SIMILARITY_LABELS[index.similarity].toLowerCase()}` : '—'}
            </SummaryRow>
          </>
        )}
        {step >= 3 && (
          <SummaryRow label='Knowledge'>
            {useInKnowledge.mode === 'MOVE' ? (moving.length ? moving.map((k) => k.name).join(', ') : 'None picked') : 'Start fresh'}
          </SummaryRow>
        )}
      </SummaryRows>
      {step >= 1 && (
        <>
          <SummaryDivider />
          {step >= 3 && skippedNames.length > 0 && (
            <SummaryNote icon='warning' tone='danger'>
              Not tested on {skippedNames.join(', ')}. Knowledge there won’t use this database until a test passes for{' '}
              {skippedNames.length === 1 ? 'it' : 'them'}.
            </SummaryNote>
          )}
          {step >= 3 && useInKnowledge.mode === 'MOVE' && moving.length > 0 && (
            <SummaryNote icon='info'>Re-indexing starts after you save. Search keeps using the old store until it’s done.</SummaryNote>
          )}
          {step < 3 && (
            <SummaryNote>Dimensions can’t change after creation. Switching embedding models later needs a new collection.</SummaryNote>
          )}
        </>
      )}
      {step === 0 && (
        <SummaryNote icon='info' tone='muted'>
          There’s no separate key check here. The test step reaches the cluster in every environment.
        </SummaryNote>
      )}
    </SummaryPanel>
  );
}
