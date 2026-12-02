'use client';

import { Icons } from '@/components/icons';
import { LoadingButton } from '@/components/ui/loading-button';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { cn } from '@/lib/utils';
import { useQueryClient } from '@tanstack/react-query';
import { Button, Checkbox, Modal, Switch } from 'antd';
import * as React from 'react';
import { toast } from 'sonner';
import type { EnvironmentVariable } from '@/types/platform';
import { environmentVariableKeys, environmentVariablesQueryOptions } from '../api/queries';
import { createEnvironmentVariable, updateEnvironmentVariable } from '../api/service';
import { announceChange } from '../lib/announce-change';

const KEY_RE = /^[A-Za-z_][A-Za-z0-9_]*$/;

/** Keys that are almost certainly credentials: imported as secrets unless the user unticks it. */
const SECRET_KEY_RE = /(SECRET|TOKEN|PASSWORD|PASSWD|PRIVATE|CREDENTIAL|API_?KEY|ACCESS_?KEY|AUTH)/i;

export interface DotEnvEntry {
  key: string;
  value: string;
  /** 1-based line of the (last) definition. */
  line: number;
  /** The key appeared more than once; the last value wins, like dotenv itself. */
  duplicate: boolean;
}

export interface DotEnvSkippedLine {
  line: number;
  text: string;
  reason: string;
}

/** Parses a `.env` file: `KEY=value` lines, optional `export ` prefix, `#` comments, quoted values. */
export function parseDotEnv(text: string): { entries: DotEnvEntry[]; skipped: DotEnvSkippedLine[] } {
  const entries = new Map<string, DotEnvEntry>();
  const skipped: DotEnvSkippedLine[] = [];
  text.split(/\r?\n/).forEach((raw, i) => {
    const line = raw.trim();
    if (!line || line.startsWith('#')) return;
    const m = /^(?:export\s+)?([^=\s]+)\s*=\s*(.*)$/.exec(line);
    if (!m) {
      skipped.push({ line: i + 1, text: line, reason: 'not a KEY=value line' });
      return;
    }
    if (!KEY_RE.test(m[1])) {
      skipped.push({
        line: i + 1,
        text: line,
        reason: 'invalid key — letters, digits and _ only, not starting with a digit'
      });
      return;
    }
    let value = m[2];
    const quote = value[0];
    if ((quote === '"' || quote === "'") && value.endsWith(quote) && value.length >= 2) {
      value = value.slice(1, -1);
      if (quote === '"') value = value.replace(/\\n/g, '\n').replace(/\\"/g, '"');
    } else {
      value = value.replace(/\s+#.*$/, '');
    }
    entries.set(m[1], { key: m[1], value, line: i + 1, duplicate: entries.has(m[1]) });
  });
  return { entries: [...entries.values()], skipped };
}

type ImportStatus = 'new' | 'changed' | 'unchanged' | 'secret-exists';

interface ImportRow extends DotEnvEntry {
  existing: EnvironmentVariable | undefined;
  status: ImportStatus;
  include: boolean;
  isSecret: boolean;
}

function buildRows(entries: DotEnvEntry[], existing: EnvironmentVariable[]): ImportRow[] {
  return entries.map((e) => {
    const current = existing.find((v) => v.key === e.key);
    const status: ImportStatus = !current
      ? 'new'
      : current.isSecret
        ? 'secret-exists'
        : current.value === e.value
          ? 'unchanged'
          : 'changed';
    return {
      ...e,
      existing: current,
      status,
      // Only brand-new keys are pre-selected: overwriting an existing value is an explicit choice.
      include: status === 'new',
      isSecret: current ? current.isSecret : SECRET_KEY_RE.test(e.key)
    };
  });
}

const STATUS_TAG: Record<ImportStatus, { label: string; className: string }> = {
  new: { label: 'New', className: 'bg-success-soft text-success-text' },
  changed: { label: 'Overwrites value', className: 'bg-warning-soft text-warning-text' },
  'secret-exists': { label: 'Overwrites secret', className: 'bg-warning-soft text-warning-text' },
  unchanged: { label: 'Unchanged', className: 'bg-surface-sunken text-ink-3' }
};

/**
 * The Variables page's "Import .env" header action. Picking a file opens a preview — nothing is written
 * until "Import" is confirmed. The preview lists every parsed key with what importing it would do
 * (new / overwrites an existing value / overwrites a secret whose value can't be compared /
 * unchanged), a per-row include checkbox (only new keys are pre-selected, so an existing value is
 * never overwritten silently), a per-row Secret switch (existing rows keep their current setting;
 * new keys that look like credentials — `*_TOKEN`, `*_SECRET`, `*API_KEY`… — default to secret),
 * and every skipped line with its line number and reason. Client-side over the existing
 * per-variable endpoints (there is no bulk endpoint); a toast reports the outcome.
 */
export function ImportEnvButton({ envId, envName }: { envId: string; envName?: string }) {
  const queryClient = useQueryClient();
  const inputRef = React.useRef<HTMLInputElement>(null);
  const [reading, setReading] = React.useState(false);
  const [preview, setPreview] = React.useState<{
    fileName: string;
    rows: ImportRow[];
    skipped: DotEnvSkippedLine[];
  } | null>(null);

  async function openPreview(file: File) {
    setReading(true);
    try {
      const { entries, skipped } = parseDotEnv(await file.text());
      if (entries.length === 0) {
        toast.error(
          `No KEY=value lines found in ${file.name}` + (skipped.length ? ` (${skipped.length} invalid).` : '.')
        );
        return;
      }
      const existing = await queryClient.fetchQuery(environmentVariablesQueryOptions(envId));
      setPreview({ fileName: file.name, rows: buildRows(entries, existing), skipped });
    } catch {
      toast.error(`Couldn't read ${file.name}. Try again.`);
    } finally {
      setReading(false);
    }
  }

  return (
    <>
      <input
        ref={inputRef}
        type='file'
        accept='.env,text/plain'
        className='hidden'
        onChange={(e) => {
          const file = e.target.files?.[0];
          e.target.value = '';
          if (file) void openPreview(file);
        }}
      />
      <Button
        className='rounded-button'
        icon={<Icons.upload size={17} />}
        loading={reading}
        onClick={() => inputRef.current?.click()}
      >
        Import .env
      </Button>
      {preview && (
        <ImportPreviewModal
          key={preview.fileName + preview.rows.length}
          envId={envId}
          envName={envName}
          fileName={preview.fileName}
          initialRows={preview.rows}
          skipped={preview.skipped}
          onClose={() => setPreview(null)}
          onDone={() => {
            setPreview(null);
            void queryClient.invalidateQueries({ queryKey: environmentVariableKeys.list(envId) });
          }}
        />
      )}
    </>
  );
}

function ImportPreviewModal({
  envId,
  envName,
  fileName,
  initialRows,
  skipped,
  onClose,
  onDone
}: {
  envId: string;
  envName?: string;
  fileName: string;
  initialRows: ImportRow[];
  skipped: DotEnvSkippedLine[];
  onClose: () => void;
  onDone: () => void;
}) {
  const [rows, setRows] = React.useState(initialRows);
  const [busy, setBusy] = React.useState(false);
  const target = envName ?? 'this environment';
  const selected = rows.filter((r) => r.include);
  const counts = {
    new: rows.filter((r) => r.status === 'new').length,
    existing: rows.filter((r) => r.status === 'changed' || r.status === 'secret-exists').length,
    unchanged: rows.filter((r) => r.status === 'unchanged').length
  };
  const patch = (key: string, p: Partial<ImportRow>) =>
    setRows((rs) => rs.map((r) => (r.key === key ? { ...r, ...p } : r)));

  async function runImport() {
    setBusy(true);
    const results = await Promise.allSettled(
      selected.map((r) =>
        r.existing
          ? updateEnvironmentVariable(envId, r.existing.id, { key: r.key, value: r.value, isSecret: r.isSecret })
          : createEnvironmentVariable(envId, { key: r.key, value: r.value, isSecret: r.isSecret })
      )
    );
    setBusy(false);
    const failedKeys = selected.filter((_, i) => results[i].status === 'rejected').map((r) => r.key);
    const created = selected.filter((r, i) => !r.existing && results[i].status === 'fulfilled').length;
    const updated = selected.filter((r, i) => r.existing && results[i].status === 'fulfilled').length;
    // A protected environment answers 202: the new keys are proposed as pull requests, not added yet.
    const proposed = results.find(
      (res): res is PromiseFulfilledResult<Awaited<ReturnType<typeof createEnvironmentVariable>>> =>
        res.status === 'fulfilled' && !!res.value?.pendingPrUrl
    );
    if (proposed) {
      announceChange(proposed.value, '');
    } else if (created + updated > 0) {
      const parts = [
        created ? `${created} added` : null,
        updated ? `${updated} overwritten` : null,
        skipped.length ? `${skipped.length} line${skipped.length === 1 ? '' : 's'} skipped` : null
      ].filter(Boolean);
      toast.success(`Imported into ${target}: ${parts.join(' · ')}`);
    }
    if (failedKeys.length > 0) {
      toast.error(`Couldn't import ${failedKeys.join(', ')}. Try again.`);
      // Keep the dialog open with only the failed rows still selected, so a retry is one click.
      setRows((rs) => rs.map((r) => ({ ...r, include: failedKeys.includes(r.key) })));
      return;
    }
    onDone();
  }

  return (
    <Modal
      open
      styles={DIALOG_STYLES}
      width={600}
      onCancel={onClose}
      destroyOnHidden
      title={
        <ModalTitle
          icon={<Icons.upload size={22} />}
          title={`Import ${fileName}`}
          description={
            <>
              Review before anything is written to <span className='font-mono'>{target}</span>.
            </>
          }
        />
      }
      footer={
        <ModalFooter
          hint={`${selected.length} of ${rows.length} selected`}
        >
          <Button className='rounded-button' onClick={onClose}>
            Cancel
          </Button>
          <LoadingButton className='rounded-button' loading={busy} disabled={selected.length === 0} onClick={() => void runImport()}>
            {selected.length === 0 ? 'Import' : `Import ${selected.length} variable${selected.length === 1 ? '' : 's'}`}
          </LoadingButton>
        </ModalFooter>
      }
    >
      <div className='flex flex-col gap-3.5 text-body'>
        <div className='text-ink-3'>
          {counts.new} new · {counts.existing} already set here
          {counts.unchanged ? ` · ${counts.unchanged} unchanged` : ''}
          {skipped.length ? ` · ${skipped.length} invalid line${skipped.length === 1 ? '' : 's'}` : ''}.{' '}
          {counts.existing > 0 && 'Existing values are only overwritten for the rows you tick.'}
        </div>

        <div className='border-border max-h-[45vh] overflow-y-auto rounded-tile border'>
          {rows.map((r) => {
            const tag = STATUS_TAG[r.status];
            return (
              <div
                key={r.key}
                className={cn(
                  'border-surface-sunken flex items-start gap-3 border-b px-3 py-2.5 last:border-b-0',
                  !r.include && 'bg-surface-subtle'
                )}
              >
                <Checkbox
                  className='mt-0.5'
                  checked={r.include}
                  disabled={r.status === 'unchanged'}
                  aria-label={`Import ${r.key}`}
                  onChange={(e) => patch(r.key, { include: e.target.checked })}
                />
                <div className='flex min-w-0 flex-1 flex-col gap-1'>
                  <div className='flex min-w-0 flex-wrap items-center gap-1.5'>
                    <span className='text-ink truncate font-mono text-meta font-medium'>{r.key}</span>
                    <span className={cn('rounded-tag px-1.5 text-caption', tag.className)}>{tag.label}</span>
                    {r.duplicate && (
                      <span className='text-ink-4 text-caption'>defined twice · line {r.line} wins</span>
                    )}
                  </div>
                  <div className='text-ink-3 flex min-w-0 items-center gap-1.5 font-mono text-xs'>
                    {r.status === 'changed' && (
                      <>
                        <span className='text-danger-text max-w-[40%] truncate line-through' title={r.existing?.value ?? ''}>
                          {r.existing?.value || '""'}
                        </span>
                        <Icons.arrowRight size={13} className='shrink-0' />
                      </>
                    )}
                    <span className='truncate' title={r.isSecret ? undefined : r.value}>
                      {r.isSecret ? '••••••' : r.value || <span className='font-sans italic'>empty</span>}
                    </span>
                  </div>
                </div>
                <label
                  htmlFor={`import-secret-${r.key}`}
                  className='text-ink-3 flex shrink-0 cursor-pointer items-center gap-1.5 text-meta'
                >
                  <Switch
                    id={`import-secret-${r.key}`}
                    size='small'
                    checked={r.isSecret}
                    disabled={!r.include}
                    onChange={(v) => patch(r.key, { isSecret: v })}
                  />
                  Secret
                </label>
              </div>
            );
          })}
        </div>

        {skipped.length > 0 && (
          <div className='bg-warning-soft text-warning-text flex flex-col gap-1 rounded-tile px-3 py-2.5 text-meta'>
            <div className='flex items-center gap-1.5 font-medium'>
              <Icons.alertCircle size={16} className='shrink-0' />
              {skipped.length} line{skipped.length === 1 ? '' : 's'} won&apos;t be imported
            </div>
            <ul className='flex flex-col gap-0.5'>
              {skipped.map((s) => (
                <li key={s.line} className='min-w-0 truncate'>
                  Line {s.line}: <span className='font-mono'>{s.text}</span> — {s.reason}
                </li>
              ))}
            </ul>
          </div>
        )}
      </div>
    </Modal>
  );
}
