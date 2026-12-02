'use client';

import { Alert, Button, Modal, Skeleton } from 'antd';
import * as React from 'react';
import { StatusTag } from './status-tag';
import type { StatusTone } from './status-colors';
import {
  diffStaleSave,
  type StaleSaveConflict,
  type StaleSaveField,
  type StaleSaveRow,
  type StaleSaveSnapshot,
  type Who
} from './stale-save-diff';

export type { StaleSaveConflict, StaleSaveField } from './stale-save-diff';

const WHO_LABEL: Record<Who, string> = { theirs: 'Changed by someone else', mine: 'Your edit', both: 'Both changed' };
const WHO_TONE: Record<Who, StatusTone> = { theirs: 'attention', mine: 'primary', both: 'bad' };
const shortSha = (sha: string) => (sha.length > 12 ? sha.slice(0, 7) : sha);
type ViewState = { state: 'idle' } | { state: 'loading' } | { state: 'error' } | { state: 'ready'; rows: StaleSaveRow[] };

function ValueBlock({ title, text }: { title: string; text: string }) {
  return (
    <div className='flex min-w-0 flex-1 flex-col gap-1'>
      <span className='text-ink-3 text-xs'>{title}</span>
      <pre className='bg-sidebar border-border text-ink m-0 max-h-48 overflow-auto rounded-input border px-2.5 py-2 font-mono text-xs whitespace-pre-wrap break-words'>
        {text === '' ? <span className='text-ink-4'>(empty)</span> : text}
      </pre>
    </div>
  );
}

/**
 * The blocked-save dialog shown when a save hits the backend's optimistic-concurrency check
 * (409 `STALE_BASE`) — shared by the agent and tool editors so the copy is right in both storage
 * modes:
 *
 * - **Gitless projects** (built-in versioning, no repository) have no branches and no blob shas —
 *   the conflict tokens are internal version ids, so the dialog never shows them, and never says
 *   "landed on this environment's branch".
 * - **Repo-backed projects** show the short base → head shas only when both are actually known
 *   (an entity loaded without a blob sha used to print an empty "your base:").
 *
 * "View what changed" fetches the entity's current saved version fresh (`loadCurrent`, bypassing
 * the query cache so the editor's form isn't re-hydrated under the user) and compares it field by
 * field against the version the editor loaded and the edit that was blocked. "Keep editing" closes
 * the dialog without discarding anything, so the user can copy their changes before refreshing.
 */
export function StaleSaveDialog({
  entityLabel,
  conflict,
  isGitless,
  fields,
  base,
  mine,
  loadCurrent,
  onRefresh,
  onClose
}: {
  /** Lower-case noun: "agent", "tool". */
  entityLabel: string;
  /** Non-null opens the dialog. */
  conflict: StaleSaveConflict | null;
  isGitless: boolean;
  fields: StaleSaveField[];
  base: StaleSaveSnapshot | null;
  mine: StaleSaveSnapshot | null;
  loadCurrent: () => Promise<StaleSaveSnapshot>;
  onRefresh: () => void;
  onClose: () => void;
}) {
  const open = conflict !== null;
  // Tagged with the conflict it belongs to, so a fresh conflict derives back to 'idle' (collapsed)
  // without an effect resetting it.
  const [rawView, setView] = React.useState<{ for: StaleSaveConflict | null } & ViewState>({
    for: null,
    state: 'idle'
  });
  const view: ViewState = rawView.for === conflict ? rawView : { state: 'idle' };

  const canCompare = base !== null && mine !== null;

  async function showChanges() {
    if (!base || !mine) return;
    const forConflict = conflict;
    setView({ for: forConflict, state: 'loading' });
    try {
      const current = await loadCurrent();
      setView({ for: forConflict, state: 'ready', rows: diffStaleSave(fields, base, current, mine) });
    } catch {
      setView({ for: forConflict, state: 'error' });
    }
  }

  const showShas = !isGitless && !!conflict?.yourBaseSha && !!conflict?.currentHeadSha;

  return (
    <Modal
      title={`This ${entityLabel} has changed since you loaded it`}
      open={open}
      onCancel={onClose}
      width={view.state === 'ready' ? 720 : 520}
      destroyOnHidden
      footer={[
        <Button key='close' onClick={onClose}>
          Keep editing
        </Button>,
        canCompare && view.state !== 'ready' ? (
          <Button key='view' loading={view.state === 'loading'} onClick={() => void showChanges()}>
            View what changed
          </Button>
        ) : null,
        <Button key='refresh' type='primary' onClick={onRefresh}>
          Refresh
        </Button>
      ]}
    >
      <div className='flex flex-col gap-3'>
        <p className='text-ink-2 m-0'>
          {isGitless
            ? `Someone else saved a change to this ${entityLabel} while you were editing (for example in another tab).`
            : `Someone else's change to this ${entityLabel} landed on this environment's branch while you were editing.`}{' '}
          Saving now would overwrite it, so your save was blocked. Refresh loads the latest version and
          replaces your unsaved edits here.
        </p>
        {showShas && conflict && (
          <p className='text-ink-3 m-0 font-mono text-xs'>
            your base {shortSha(conflict.yourBaseSha)} → current {shortSha(conflict.currentHeadSha)}
          </p>
        )}
        {view.state === 'loading' && <Skeleton active paragraph={{ rows: 3 }} />}
        {view.state === 'error' && (
          <Alert type='error' showIcon message={`Couldn't load the current version of this ${entityLabel}.`} />
        )}
        {view.state === 'ready' &&
          (view.rows.length === 0 ? (
            <Alert
              type='info'
              showIcon
              message='The saved version already matches your edit — refreshing loses nothing.'
            />
          ) : (
            <div className='flex flex-col gap-4'>
              {view.rows.map((row) => (
                <div key={row.field.key} className='flex flex-col gap-1.5'>
                  <div className='flex items-center gap-2'>
                    <span className='text-ink text-sm font-medium'>{row.field.label}</span>
                    <StatusTag tone={WHO_TONE[row.who]}>{WHO_LABEL[row.who]}</StatusTag>
                  </div>
                  <div className='flex gap-3'>
                    <ValueBlock title='Saved now' text={row.current} />
                    <ValueBlock title='Your version' text={row.mine} />
                  </div>
                </div>
              ))}
            </div>
          ))}
      </div>
    </Modal>
  );
}
