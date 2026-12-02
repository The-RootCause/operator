'use client';

import { Icons } from '@/components/icons';
import type { Column, Row } from '../lib/matrix';
import type { EnvVar } from '../lib/variable-schema';
import { SameValue, Tag } from './variable-badges';

/**
 * One environment's cell of a matrix row. An absent key always reads "Not set"; it's tinted red
 * when the key IS set on the current environment (a real gap). A key missing here but set
 * elsewhere reads "Not set · set in N other envs" in the current column only. "only here" tags a
 * value only when that environment is the ONE environment setting the key (once all columns loaded).
 * A declared key without a value (a secret copied into a fork, or a key declared in
 * `variables.yaml` with no value here yet) reads "needs value".
 */
export function ValueCell({
  variable,
  column,
  row,
  currentEnvName,
  someOtherDiffers,
  comparing,
  allLoaded
}: {
  variable: EnvVar | undefined;
  column: Column;
  row: Row;
  currentEnvName: string;
  /** True when a non-current column holds a different value — "Same" then reads "Same as main". */
  someOtherDiffers: boolean;
  /** "Compare environments" is on (other columns are shown). */
  comparing: boolean;
  /** Every compared environment's variables have loaded — "only here" is only claimed then. */
  allLoaded: boolean;
}) {
  const current = row.current;
  if (column.loading)
    return <span className='bg-surface-sunken inline-block h-3 w-16 animate-pulse rounded-tag' />;
  // How many environments set this key: "only here" means exactly one (this column), not "missing
  // on the current environment" — that was the old (wrong) rule, which tagged keys set in 5 envs.
  const setInCount = [...row.byEnv.values()].filter(Boolean).length;
  if (!variable) {
    if (!column.isCurrent && current) {
      return (
        <span
          className='text-danger inline-flex items-center gap-1.5 text-meta'
          title={`Set on ${currentEnvName}, not here`}
        >
          <Icons.alertCircle size={16} className='shrink-0' />
          Not set
        </span>
      );
    }
    if (column.isCurrent && comparing && allLoaded && setInCount > 0) {
      // The key exists elsewhere but not on this environment: say so once, here, instead of
      // tagging every other environment's value.
      return (
        <span
          className='flex min-w-0 flex-col items-start gap-1'
          title={`Not set on ${currentEnvName}`}
        >
          <span className='text-ink-6 text-body'>Not set</span>
          <Tag tone='brand'>
            set in {setInCount} other env{setInCount === 1 ? '' : 's'}
          </Tag>
        </span>
      );
    }
    return <span className='text-ink-6 text-body'>Not set</span>;
  }
  const onlyHere = comparing && allLoaded && setInCount === 1;
  if (variable.needsValue) {
    // Declared without a value: a secret copied into a fork (forks never copy secret values) or a
    // key declared in variables.yaml that has no value on this environment yet.
    return (
      <span className='flex min-w-0 flex-col items-start gap-1'>
        <Tag tone='warning'>needs value</Tag>
      </span>
    );
  }
  if (variable.isSecret) {
    return (
      <span className='flex min-w-0 flex-col items-start gap-1'>
        <span className='text-ink-4 font-mono text-xs tracking-wide'>••••••</span>
        {onlyHere && <Tag tone='brand'>only here</Tag>}
      </span>
    );
  }
  const value = variable.value ?? '';
  if (!column.isCurrent && current && !current.isSecret && current.value === variable.value) {
    return <SameValue envName={someOtherDiffers ? currentEnvName : undefined} />;
  }
  // Value on its own line, tag below: in a narrow column a tag beside the value squeezed the value
  // out entirely, leaving only the badge.
  return (
    <span className='flex min-w-0 max-w-full flex-col items-start gap-1'>
      <span className='text-ink max-w-full truncate font-mono text-xs' title={value}>
        {value || <span className='text-ink-5 font-sans italic'>empty</span>}
      </span>
      {!column.isCurrent && current && !current.isSecret && <Tag tone='primary'>differs</Tag>}
      {onlyHere && <Tag tone='brand'>only here</Tag>}
    </span>
  );
}
