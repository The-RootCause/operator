'use client';

import { DIALOG_STYLES, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { Icons } from '@/components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { Button, Input, Modal, Upload } from 'antd';
import type { UploadFile, UploadProps } from 'antd';
import * as React from 'react';
import { toast } from 'sonner';
import { uploadKbSource } from '../api/service';
import { knowledgeBaseKeys } from '../api/queries';
import { KbUrlSourcesPane, useKbSourceBatch } from './kb-source-batch-form';
import { useCreateKbSource } from '../api/mutations';
import { KB_SOURCE_TYPE_HELP } from '../schemas/kb-source';
import { cn } from '@/lib/utils';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';


const ACCEPTED_EXTENSIONS = ['.pdf', '.txt', '.md'];
const ACCEPT_ATTR = ACCEPTED_EXTENSIONS.join(',');

function isAcceptedFile(file: File): boolean {
  const name = file.name.toLowerCase();
  return ACCEPTED_EXTENSIONS.some((ext) => name.endsWith(ext));
}

/**
 * The "Import" pane of the Add-content modal — real file upload (drag-and-drop or file picker),
 * wired to `service.ts`'s `uploadKbSource` (`POST .../sources/upload`, multipart). Uses antd
 * `Upload.Dragger`'s own `fileList`/`customRequest` machinery for per-file progress/success/failure
 * instead of hand-rolling a progress UI — `customRequest` calls `uploadKbSource` directly (not
 * through `useUploadKbSource`, which is built for one call at a time) so multiple files uploaded in
 * the same drop each get their own independent progress bar/status via antd's own `fileList`
 * state; the query invalidation on success is done here directly rather than through the mutation
 * hook, for the same reason.
 */
function ImportFilesPane({ envId, kbId }: { envId: string; kbId: string }) {
  const [fileList, setFileList] = React.useState<UploadFile[]>([]);
  const queryClient = useQueryClient();

  const customRequest: UploadProps['customRequest'] = (options) => {
    const { file, onProgress, onSuccess, onError } = options;
    uploadKbSource(kbId, file as File, (percent) => onProgress?.({ percent }))
      .then((source) => {
        onSuccess?.(source);
        queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
        toast.success(`"${(file as File).name}" uploaded`);
      })
      .catch((error: unknown) => {
        const message = error instanceof Error ? error.message : 'Upload failed';
        onError?.(new Error(message));
        toast.error(`"${(file as File).name}": ${message}`);
      });
  };

  return (
    <div>
      <Upload.Dragger
        multiple
        fileList={fileList}
        onChange={({ fileList: next }) => setFileList(next)}
        customRequest={customRequest}
        accept={ACCEPT_ATTR}
        beforeUpload={(file) => {
          if (!isAcceptedFile(file)) {
            toast.error(`"${file.name}" isn't a supported file type — only PDF, TXT, or MD.`);
            return Upload.LIST_IGNORE;
          }
          return true;
        }}
      >
        <div className='flex flex-col items-center gap-1.5 py-2'>
          <Icons.upload size={22} className='text-ink-4' />
          <div className='text-ink text-body font-medium'>Drop PDFs, Markdown or text files here</div>
          <div className='text-ink-4 text-xs'>or click to choose · PDF, TXT or MD, several at once</div>
        </div>
      </Upload.Dragger>
    </div>
  );
}

type Mode = 'upload' | 'urls' | 'repo';

const MODES: { key: Mode; label: string; icon: keyof typeof Icons }[] = [
  { key: 'upload', label: 'Upload', icon: 'upload' },
  { key: 'urls', label: 'URLs', icon: 'link' },
  { key: 'repo', label: 'From repo', icon: 'page' }
];

/** A 3px-padded segmented track: 8px radius, active segment white/6px/xs shadow/500. */
function SourceTabs({ value, onChange }: { value: Mode; onChange: (m: Mode) => void }) {
  return (
    <div role='tablist' className='bg-surface-sunken flex gap-0.5 rounded-input p-[3px] text-body'>
      {MODES.map((m) => {
        const Icon = Icons[m.icon];
        const active = value === m.key;
        return (
          <button
            key={m.key}
            type='button'
            role='tab'
            aria-selected={active}
            onClick={() => onChange(m.key)}
            className={cn(
              'flex flex-1 items-center justify-center gap-1.5 rounded-nav p-1.5 transition-colors',
              active ? 'bg-card text-ink shadow-sm font-medium' : 'text-ink-3 hover:text-ink'
            )}
          >
            <Icon size={16} />
            {m.label}
          </button>
        );
      })}
    </div>
  );
}

/**
 * "From repo" — one `GIT_FILE` source (a file path inside this environment's repo/branch) via the
 * existing `POST .../sources` (`useCreateKbSource`), the same source type the edit modal already
 * exposes. A gitless project has no repo file to resolve, which the backend reports at index time.
 */
function useRepoSource(envId: string, kbId: string, onDone: () => void) {
  const [path, setPathState] = React.useState('');
  const [error, setError] = React.useState<string | null>(null);
  const create = useCreateKbSource(envId, kbId);
  const setPath = (value: string) => {
    setPathState(value);
    setError(null);
  };
  function submit() {
    const uri = path.trim();
    if (!uri) return;
    create.mutate(
      { sourceType: 'GIT_FILE', uri },
      {
        onSuccess: () => {
          toast.success(`"${uri}" added`);
          setPath('');
          onDone();
        },
        onError: (err) => {
          // e.g. a path that isn't repo-relative: the backend's 400 `{field: 'uri', message}`.
          const fieldError = getFieldError(err);
          if (fieldError?.field === 'uri') {
            setError(fieldError.message);
            return;
          }
          toast.error(getErrorMessage(err, "Couldn't add this file. Try again."));
        }
      }
    );
  }
  return { path, setPath, submit, error, isPending: create.isPending };
}

/**
 * "Add sources to <KB>": one Modal, three tabs — Upload (real multi-file upload,
 * `ImportFilesPane`), URLs (`KbUrlSourcesPane`, batch create) and From repo (`useRepoSource`).
 * The footer is the shared dialog footer bar; its primary action follows the active tab. Opens on
 * URLs, the design's state and what the page's "paste URLs" link promises. The design's per-URL
 * "· reachable" check has no backend endpoint — the list shows the honest client-side validation
 * ("ready to add") and, after submit, the real per-URL batch result.
 */
export function KbAddContentModal({
  envId,
  kbId,
  kbName,
  open,
  onOpenChange
}: {
  envId: string;
  kbId: string;
  kbName: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const [mode, setMode] = React.useState<Mode>('urls');
  const batch = useKbSourceBatch(envId, kbId);
  const close = () => onOpenChange(false);
  const repo = useRepoSource(envId, kbId, close);
  const ready = batch.parsed.valid.length;

  const footer =
    mode === 'upload' ? (
      <Button className='rounded-button' type='primary' onClick={close}>
        Done
      </Button>
    ) : mode === 'urls' && batch.results ? (
      <>
        <Button className='rounded-button' onClick={batch.reset}>Add more</Button>
        <Button className='rounded-button' type='primary' onClick={close}>
          Done
        </Button>
      </>
    ) : (
      <>
        <Button className='rounded-button' onClick={close}>Cancel</Button>
        {mode === 'urls' ? (
          <Button className='rounded-button' type='primary' loading={batch.isPending} disabled={ready === 0} onClick={batch.submit}>
            {ready > 0 ? `Add ${ready} source${ready === 1 ? '' : 's'}` : 'Add sources'}
          </Button>
        ) : (
          <Button className='rounded-button' type='primary' loading={repo.isPending} disabled={!repo.path.trim()} onClick={repo.submit}>
            Add source
          </Button>
        )}
      </>
    );

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          icon={<Icons.knowledgeBases size={22} />}
          title={`Add sources to ${kbName}`}
          description='Each source is fetched, split into chunks and indexed.'
        />
      }
      open={open}
      onCancel={close}
      footer={<div className='flex justify-end gap-2'>{footer}</div>}
      destroyOnHidden
      width={520}
    >
      <div className='flex flex-col gap-3.5'>
        <SourceTabs value={mode} onChange={setMode} />
        {mode === 'upload' && <ImportFilesPane envId={envId} kbId={kbId} />}
        {mode === 'urls' && <KbUrlSourcesPane batch={batch} />}
        {mode === 'repo' && (
          <div className='flex flex-col gap-1.5'>
            <label htmlFor='kb-repo-path' className='text-ink text-body font-medium'>
              File path
            </label>
            <Input
              id='kb-repo-path'
              className='h-10 font-mono text-body'
              placeholder='docs/handbook.md'
              status={repo.error ? 'error' : undefined}
              value={repo.path}
              onChange={(e) => repo.setPath(e.target.value)}
              onPressEnter={repo.submit}
            />
            {repo.error ? (
              <div className='text-danger-text text-xs leading-normal' role='alert'>
                {repo.error}
              </div>
            ) : (
              <div className='text-ink-4 text-xs leading-normal'>{KB_SOURCE_TYPE_HELP.GIT_FILE}</div>
            )}
          </div>
        )}
      </div>
    </Modal>
  );
}

export function useKbAddContentModal({ envId, kbId, kbName }: { envId: string; kbId: string; kbName: string }) {
  const [open, setOpen] = React.useState(false);
  // Remount per open so the URL list / results from a previous visit don't linger.
  const [openKey, setOpenKey] = React.useState(0);
  const show = () => {
    setOpenKey((k) => k + 1);
    setOpen(true);
  };

  return {
    open: show,
    trigger: (
      <Button className='rounded-button' type='primary' icon={<Icons.add size={17} />} onClick={show}>
        Add sources
      </Button>
    ),
    modal: <KbAddContentModal key={openKey} envId={envId} kbId={kbId} kbName={kbName} open={open} onOpenChange={setOpen} />
  };
}
