'use client';

import * as React from 'react';
import { Button } from 'antd';
import { AlertModal } from '@/components/modal/alert-modal';
import { Icons } from '@/components/icons';
import { MEDIA, useMatchesMedia } from '@/hooks/use-matches-media';
import { useDeleteVariable } from '../hooks/use-delete-variable';
import { useHorizontalOverflow } from '../hooks/use-horizontal-overflow';
import { useVariableMatrix } from '../hooks/use-variable-matrix';
import { filterRows, type TypeFilter } from '../lib/matrix';
import { DeclarationHint } from './variable-badges';
import { VariableDetailPanel } from './variable-detail-panel';
import { GapCallout } from './variable-gap-callout';
import { MatrixHeaderRow, MatrixRow } from './variable-matrix-row';
import { VariablesToolbar } from './variables-toolbar';

/**
 * The "Environment" tab of the Variables page (compare values across environments).
 *
 * Thin client-side composition (`hooks/use-variable-matrix.ts`): `GET /projects/{id}/environments`
 * for the column set, then `GET /environments/{envId}/variables` once per environment to build a
 * key × environment matrix (`lib/matrix.ts`). With "Compare environments" off, only the current
 * environment's column is shown.
 *
 * Honest about what the API returns:
 * - a secret's `value` is withheld (`null`) on every read, so a secret cell renders masked and is
 *   never compared across environments;
 * - the key's declaration (type, secret flag, description) is versioned in `variables.yaml`; a key
 *   declared there without a value on this environment is flagged "needs value";
 * - no per-variable change history/actor — the panel's History lists the row's own timestamps;
 * - values are per-environment — "Apply to" can only be this environment.
 *
 * Pieces: `variables-toolbar.tsx` (search/filter/compare), `variable-matrix-row.tsx` (rows),
 * `variable-value-cell.tsx` (cell semantics), `variable-gap-callout.tsx`, `variable-detail-panel.tsx`
 * (inline edit). Create stays in `environment-variable-drawer.tsx`'s modal.
 */
export function EnvironmentVariablesMatrix({
  orgId,
  projectId,
  envId,
  header,
  onCreate
}: {
  orgId: string;
  projectId: string;
  envId: string;
  /** Page title + tabs, rendered at the top of the main column (the detail panel spans full height). */
  header: React.ReactNode;
  onCreate: () => void;
}) {
  const [compare, setCompare] = React.useState(true);
  const [search, setSearch] = React.useState('');
  const [typeFilter, setTypeFilter] = React.useState<TypeFilter>('all');
  // `undefined` = nothing picked yet (the first row opens by default, as in the design);
  // `null` = the user closed the panel.
  const [selectedKey, setSelectedKey] = React.useState<string | null | undefined>(undefined);
  const isDocked = useMatchesMedia(MEDIA.lg);

  const { rows, columns, otherEnvs, currentEnvName, allColumnsLoaded, gaps } = useVariableMatrix({
    projectId,
    envId,
    compare
  });
  const visible = filterRows(rows, search, typeFilter);

  // First row pre-selected only while the detail panel is docked (≥ lg); below that it's a slide-over.
  const effectiveKey = selectedKey === undefined ? (isDocked ? (rows[0]?.key ?? null) : null) : selectedKey;
  const selected = rows.find((r) => r.key === effectiveKey) ?? null;

  const deletion = useDeleteVariable(envId, (deleted) => {
    if (effectiveKey === deleted.key) setSelectedKey(null);
  });
  const { ref: scrollRef, onScroll, overflow } = useHorizontalOverflow<HTMLDivElement>();

  const gridCols = `minmax(170px,1.3fr) ${columns.map(() => 'minmax(110px,1fr)').join(' ')} 150px`;

  return (
    <div className='-mx-4 -mt-6 -mb-8 flex min-h-0 flex-1 md:-mx-8 md:-mt-7'>
      <div className='flex min-w-0 flex-1 flex-col gap-[18px] px-4 pt-6 pb-8 md:px-8 md:pt-7'>
        {header}

        <DeclarationHint className='-mt-1.5 max-w-3xl' />

        <VariablesToolbar
          search={search}
          onSearch={setSearch}
          typeFilter={typeFilter}
          onTypeFilter={setTypeFilter}
          compare={compare}
          onCompare={setCompare}
          canCompare={otherEnvs.length > 0}
        />

        <div className='relative'>
          <div ref={scrollRef} onScroll={onScroll} className='bg-card border-border overflow-x-auto rounded-card border'>
            {/* CSS-grid rows, so ARIA table roles carry the semantics. */}
            <div role='table' aria-label='Environment variables' className='min-w-fit text-body'>
              <MatrixHeaderRow columns={columns} gridCols={gridCols} />

              {visible.length === 0 ? (
                <div role='row' className='border-surface-sunken flex flex-col items-center gap-2 border-t px-5 py-12 text-center'>
                  <div className='text-ink text-sm font-medium'>
                    {rows.length === 0 ? 'No variables yet' : 'No variables match your filters'}
                  </div>
                  <div className='text-ink-4 text-body'>
                    {rows.length === 0
                      ? 'Add one to reference it from tools and instructions as vars.<key>.'
                      : 'Try a different key, value or type.'}
                  </div>
                  {rows.length === 0 && (
                    <Button className='mt-2' icon={<Icons.add size={14} />} onClick={onCreate}>
                      Add variable
                    </Button>
                  )}
                </div>
              ) : (
                visible.map((row) => {
                  const isSelected = row.key === effectiveKey;
                  return (
                    <MatrixRow
                      key={row.key}
                      row={row}
                      columns={columns}
                      gridCols={gridCols}
                      isSelected={isSelected}
                      onToggle={() => setSelectedKey(isSelected ? null : row.key)}
                      currentEnvName={currentEnvName}
                      comparing={compare}
                      allLoaded={allColumnsLoaded}
                    />
                  );
                })
              )}
            </div>
          </div>
          {overflow.right && (
            <div
              aria-hidden
              className='from-card pointer-events-none absolute inset-y-px right-px w-12 rounded-r-card bg-gradient-to-l to-transparent'
            />
          )}
        </div>
        {(overflow.left || overflow.right) && (
          <div className='text-ink-4 -mt-2.5 flex items-center justify-end gap-1 text-xs'>
            <Icons.arrowRight size={14} />
            {columns.length} environments · scroll sideways to see them all
          </div>
        )}

        {gaps.length > 0 && (
          <GapCallout gap={gaps[0]} more={gaps.length - 1} fromEnvName={currentEnvName} orgId={orgId} projectId={projectId} />
        )}
      </div>

      {selected && (
        <VariableDetailPanel
          key={`${selected.key}:${selected.current?.id ?? 'none'}`}
          envId={envId}
          row={selected}
          envName={currentEnvName}
          onClose={() => setSelectedKey(null)}
          onDelete={deletion.request}
        />
      )}

      <AlertModal
        isOpen={deletion.target !== null}
        onClose={deletion.cancel}
        onConfirm={deletion.confirm}
        loading={deletion.isPending}
        title={`Delete "${deletion.target?.key}"?`}
        description='Tools and agents referencing this variable will stop resolving it. In a protected environment the removal is proposed as a pull request.'
        confirmLabel='Delete'
      />
    </div>
  );
}
