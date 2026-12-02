'use client';

/** Step 2 — Index ("Where should embeddings live?"). */

import { Icon } from '@/components/icons';
import { Checkbox, Field, FieldLabel, MonoChip, Segmented, SelectBox, StepHeading, TextInput, Toggle } from '@/components/platform/connection-wizard/primitives';
import { useDebounce } from '@/hooks/use-debounce';
import { cn } from '@/lib/utils';
import { useQuery } from '@tanstack/react-query';
import type { Environment } from '@/types/platform';
import { vectorDbCollectionNamesQueryOptions } from '../../api/queries';
import type { ModelConfigOption } from '../../api/service';
import type { MetadataFieldType, Similarity, VectorDbIndex } from '../../types';
import { METADATA_TYPES, SIMILARITY_LABELS, collectionFor, collectionNameValid, isFeatureEnv, shortCollection, shortName } from './util';

const fieldHead = 'bg-surface-subtle text-ink-5 text-caption tracking-eyebrow py-[9px] font-medium uppercase';
const rowCell = 'border-surface-sunken border-t';

export function IndexStep({
  projectId,
  provider,
  value,
  onChange,
  embeddingModels,
  environments
}: {
  projectId: string;
  provider: string;
  value: VectorDbIndex;
  onChange: (patch: Partial<VectorDbIndex>) => void;
  embeddingModels: ModelConfigOption[];
  environments: Environment[];
}) {
  const creating = value.mode === 'CREATE';
  // The names the store will really get (the backend applies the provider's rules, e.g. Pinecone
  // allows only a-z, 0-9 and -): previewed from the backend, never re-derived here.
  const typed = useDebounce(value.collectionName.trim(), 300);
  const namesQ = useQuery({
    ...vectorDbCollectionNamesQueryOptions(projectId, provider, typed, value.separatePerEnvironment),
    enabled: collectionNameValid(typed)
  });
  const realName = (envId: string) => namesQ.data?.find((n) => n.environmentId === envId)?.collectionName;
  const fields = value.metadataFields;
  const setField = (i: number, patch: Partial<(typeof fields)[number]>) =>
    onChange({ metadataFields: fields.map((f, j) => (j === i ? { ...f, ...patch } : f)) });

  return (
    // shell main panel is 28px/22px; this step is 24px top and 16px gaps
    <div className='-mt-1 flex max-w-[566px] flex-col gap-4'>
      <StepHeading
        title='Where should embeddings live?'
        description={
          creating
            ? 'We’ll create the collection for you, sized for your embedding model.'
            : 'Point us at a collection you already have. Its size must match your embedding model.'
        }
      />
      <Segmented
        value={value.mode}
        onChange={(mode) => onChange({ mode })}
        options={[
          { value: 'CREATE', label: 'Create new collection' },
          { value: 'EXISTING', label: 'Use existing' }
        ]}
      />
      <div className='grid grid-cols-1 gap-x-5 gap-y-4 @md:grid-cols-[1.4fr_1fr]'>
        <Field
          label='Collection name'
          htmlFor='vdb-collection'
          className='@md:col-span-2'
          error={collectionNameValid(value.collectionName) ? undefined : 'Name the collection to continue (letters, digits, - or _).'}
        >
          <TextInput
            id='vdb-collection'
            value={value.collectionName}
            onChange={(e) => onChange({ collectionName: e.target.value.replace(/\s+/g, '-') })}
            placeholder='support-help-center'
            mono
            spellCheck={false}
          />
        </Field>
        <Field label='Embedding model' htmlFor='vdb-embedding'>
          <SelectBox
            id='vdb-embedding'
            value={value.embeddingModelConfigId}
            onChange={(id) => {
              const m = embeddingModels.find((x) => x.modelConfigId === id);
              onChange({ embeddingModelConfigId: id, dimensions: m?.dimensions ?? null });
            }}
            options={embeddingModels.map((m) => ({
              value: m.modelConfigId,
              provider: m.provider,
              model: m.modelId,
              text: `${m.modelId} (${m.connectionName})`,
              label: <span className='text-meta font-mono'>{m.modelId}</span>
            }))}
            placeholder={embeddingModels.length ? 'Choose an embedding model' : 'Connect an embedding model first'}
            disabled={embeddingModels.length === 0}
          />
        </Field>
        <Field label='Dimensions'>
          <div className='bg-background border-border text-body flex h-10 items-center justify-between rounded-input border px-3 font-mono'>
            <span className={cn(!value.dimensions && 'text-ink-5')}>{value.dimensions ?? '—'}</span>
            {value.dimensions ? (
              // design rgb(30,123,79) — closest token success-text
              <span className='text-success-text flex items-center gap-1 font-sans text-xs'>
                <Icon name='check' size={15} />
                Set by model
              </span>
            ) : null}
          </div>
        </Field>
        <Field label='Similarity' className='@md:col-span-2'>
          <Segmented<Similarity>
            fill
            value={value.similarity}
            onChange={(similarity) => onChange({ similarity })}
            options={(Object.keys(SIMILARITY_LABELS) as Similarity[]).map((s) => ({ value: s, label: SIMILARITY_LABELS[s] }))}
          />
        </Field>
      </div>

      <div className='bg-card border-border flex items-start gap-3 rounded-tile border px-4 py-3.5'>
        <div className='mt-px'>
          <Toggle
            checked={value.separatePerEnvironment}
            onChange={(separatePerEnvironment) => onChange({ separatePerEnvironment })}
            label='Keep each environment’s data separate'
          />
        </div>
        <div className='flex min-w-0 flex-1 flex-col gap-2'>
          <div className='text-body font-medium'>Keep each environment’s data separate</div>
          <div className='flex flex-wrap gap-1.5'>
            {value.separatePerEnvironment ? (
              environments.map((e) => {
                const real = realName(e.id);
                return (
                  <span key={e.id} title={real ?? collectionFor(value.collectionName || 'collection', e)}>
                    <MonoChip tone={isFeatureEnv(e) ? 'brand' : 'neutral'}>
                      {real ? shortName(real) : shortCollection(value.collectionName || 'collection', e)}
                    </MonoChip>
                  </span>
                );
              })
            ) : (
              <>
                <MonoChip>{(environments[0] && realName(environments[0].id)) || value.collectionName || 'collection'}</MonoChip>
                <span className='text-xs text-ink-4 self-center'>shared by every environment</span>
              </>
            )}
          </div>
        </div>
      </div>

      <div className='flex flex-col gap-2'>
        <div className='flex flex-wrap items-baseline gap-x-2.5 gap-y-0.5'>
          <FieldLabel>Metadata fields</FieldLabel>
          <span className='text-ink-4 text-xs'>Filterable fields let agents narrow a search, like by language.</span>
        </div>
        <div className='bg-card border-border overflow-hidden rounded-tile border'>
          {/* < @md (main panel width) Type / Filterable narrow so the field name keeps the room */}
          <div className='text-body grid grid-cols-[minmax(0,1fr)_96px_56px_36px] items-center @md:grid-cols-[minmax(0,1fr)_180px_110px_40px]'>
            <div className={cn(fieldHead, 'px-4')}>Field</div>
            <div className={cn(fieldHead, 'px-3')}>Type</div>
            <div className={cn(fieldHead, 'px-3')}>
              <span className='@md:hidden'>Filter</span>
              <span className='hidden @md:inline'>Filterable</span>
            </div>
            <div className={cn(fieldHead, 'self-stretch')} />
            {fields.map((f, i) => (
              <MetadataRow
                key={i}
                name={f.name}
                type={f.type}
                filterable={f.filterable}
                onName={(name) => setField(i, { name: name.replace(/[^A-Za-z0-9_]/g, '_') })}
                onType={(type) => setField(i, { type })}
                onFilterable={(filterable) => setField(i, { filterable })}
                onRemove={() => onChange({ metadataFields: fields.filter((_, j) => j !== i) })}
              />
            ))}
          </div>
          <button
            type='button'
            onClick={() => onChange({ metadataFields: [...fields, { name: '', type: 'KEYWORD', filterable: true }] })}
            className={cn(
              rowCell,
              'text-meta text-primary hover:bg-hover-wash flex w-full items-center gap-1.5 px-4 py-[9px] font-medium transition-colors',
              fields.length === 0 && 'border-t-0'
            )}
          >
            <Icon name='add' size={17} />
            Add field
          </button>
        </div>
      </div>
    </div>
  );
}

function MetadataRow({
  name,
  type,
  filterable,
  onName,
  onType,
  onFilterable,
  onRemove
}: {
  name: string;
  type: MetadataFieldType;
  filterable: boolean;
  onName: (v: string) => void;
  onType: (v: MetadataFieldType) => void;
  onFilterable: (v: boolean) => void;
  onRemove: () => void;
}) {
  return (
    <>
      <div className={cn(rowCell, 'px-4 py-2.5')}>
        <input
          value={name}
          onChange={(e) => onName(e.target.value)}
          placeholder='field_name'
          aria-label='Field name'
          spellCheck={false}
          className='text-meta placeholder:text-ink-5 block w-full bg-transparent font-mono outline-none'
        />
      </div>
      <div className={cn(rowCell, 'text-ink-2 relative flex items-center gap-1 px-3 py-2.5')}>
        <span className='min-w-0 flex-1'>{type.toLowerCase()}</span>
        <select
          aria-label='Field type'
          value={type}
          onChange={(e) => onType(e.target.value as MetadataFieldType)}
          className='absolute inset-0 cursor-pointer opacity-0'
        >
          {METADATA_TYPES.map((t) => (
            <option key={t} value={t}>
              {t.toLowerCase()}
            </option>
          ))}
        </select>
      </div>
      <div className={cn(rowCell, 'flex h-full items-center px-3 py-2.5')}>
        <Checkbox checked={filterable} onChange={onFilterable} label='Filterable' />
      </div>
      <div className={cn(rowCell, 'flex h-[41px] items-center px-3')}>
        <button type='button' onClick={onRemove} aria-label='Remove field' className='text-ink-5 hover:text-ink inline-flex transition-colors'>
          <Icon name='close' size={17} />
        </button>
      </div>
    </>
  );
}
