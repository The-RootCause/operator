'use client';

import * as React from 'react';
import { Dropdown } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { AlertModal } from '@/components/modal/alert-modal';
import type { KbSourceView, KnowledgeBaseDetail } from '@/types/platform';
import { useDeleteKbSource } from '../api/mutations';
import { useKbSourceEditModal } from './kb-source-edit-modal';
import { FileTypeIcon, ServiceIcon } from '@/components/icons/type-icons';
import { usePlatformScope } from '@/components/layout/use-platform-scope';
import { projectGitInfo } from '@/features/platform/projects/lib/repo-url';

type Tone = 'danger' | 'warning' | 'success' | 'neutral';

/** A source's four document counts collapsed to one dominant status — failed beats pending beats ready beats "no documents yet". */
function sourceStatus(source: KbSourceView, everIndexed: boolean): { tone: Tone; label: string } {
  if (source.documentCount === 0) {
    return everIndexed ? { tone: 'neutral', label: 'No documents' } : { tone: 'warning', label: 'Waiting to index' };
  }
  if (source.failedCount > 0) return { tone: 'danger', label: `${source.failedCount} failed` };
  if (source.pendingCount > 0) return { tone: 'warning', label: 'Waiting to index' };
  return { tone: 'success', label: 'Indexed' };
}

const STATUS_CLASS: Record<Tone, string> = {
  danger: 'text-danger',
  warning: 'text-warning',
  success: 'text-success',
  neutral: 'text-ink-4'
};

const STATUS_ICON: Record<Tone, keyof typeof Icons> = {
  danger: 'alertCircle',
  warning: 'clock',
  success: 'circleCheck',
  neutral: 'circleDot'
};

const SOURCE_TYPE_LABEL: Record<KbSourceView['sourceType'], string> = {
  GIT_FILE: 'Git file',
  URL: 'URL',
  UPLOADED_OBJECT: 'Upload'
};

/**
 * A source's title: a URL's host, an upload's name as uploaded (`displayName`; the stored name with
 * its UUID prefix stays internal), a git file's base name.
 */
function sourceTitle(source: KbSourceView) {
  if (source.sourceType === 'UPLOADED_OBJECT') return source.displayName ?? 'Uploaded file';
  if (source.sourceType === 'URL') {
    try {
      return new URL(source.uri).host;
    } catch {
      return source.uri;
    }
  }
  return source.uri.split('/').filter(Boolean).pop() ?? source.uri;
}

/**
 * A source's icon: URL → the service's logo when the host is a known brand (no favicons), else a
 * link glyph; GIT_FILE → the git host's logo for a full URL, else the file type; uploads → file type.
 */
function SourceIcon({ source }: { source: KbSourceView }) {
  // A git file / URL on the project's own (possibly self-hosted) git host shows that host's mark.
  const { navProject } = usePlatformScope();
  const project = projectGitInfo(navProject);
  const file = <FileTypeIcon name={source.displayName ?? source.uri} size={28} variant='tile' />;
  if (source.sourceType === 'URL') {
    return (
      <ServiceIcon
        url={source.uri}
        size={28}
        variant='tile'
        project={project}
        fallback={
          <span aria-hidden className='bg-card border-border text-ink-3 inline-flex size-7 shrink-0 items-center justify-center rounded-nav border'>
            <Icons.link size={18} />
          </span>
        }
      />
    );
  }
  if (source.sourceType === 'GIT_FILE') return <ServiceIcon url={source.uri} size={28} variant='tile' project={project} fallback={file} />;
  return file;
}

/**
 * The knowledge base's sources: a framed grid with columns — Source
 * (derived title + mono URI), Type, Documents, Status, row menu. A 0-document source on a KB that
 * was never indexed reads "Waiting to index" (it genuinely hasn't been fetched yet). 2026-11 redesign dropped the left filter sidebar and
 * search (the design has none; a KB's source list is short and human-curated). The design's
 * "Chunks" and "Added" columns aren't in `KbSourceView` — `documentCount` (documents, not chunks)
 * is shown under its honest name and "Added" (no timestamp on the DTO) is replaced by the row menu.
 */
export function KbSourcesTable({ envId, kb }: { envId: string; kb: KnowledgeBaseDetail }) {
  const deleteSource = useDeleteKbSource(envId, kb.id);
  const { openEdit, modal } = useKbSourceEditModal({ envId, kbId: kb.id });
  const [deleteTarget, setDeleteTarget] = React.useState<KbSourceView | null>(null);

  function handleDelete() {
    if (!deleteTarget) return;
    deleteSource.mutate(deleteTarget.id, {
      onSuccess: () => {
        toast.success('Source removed');
        setDeleteTarget(null);
      },
      onError: () => toast.error("Couldn't remove source. Try again.")
    });
  }

  const everIndexed = kb.lastRefreshedAt != null;
  const head = 'ap-eyebrow bg-surface-subtle py-[11px]';
  const cell = 'border-surface-sunken flex h-full items-center border-t py-3.5';

  return (
    <>
      {kb.sources.length > 0 && (
        <div className='bg-card border-border relative overflow-x-auto rounded-card border'>
          <div className='grid min-w-[600px] grid-cols-[1fr_100px_90px_160px_56px] items-center text-body'>
            <div className={`${head} px-5`}>Source</div>
            <div className={head}>Type</div>
            <div className={head}>Documents</div>
            <div className={head}>Status</div>
            <div className='bg-surface-subtle h-full' />
            {kb.sources.map((source) => {
              const { tone, label } = sourceStatus(source, everIndexed);
              const Icon = Icons[STATUS_ICON[tone]];
              return (
                <div key={source.id} className='contents'>
                  <div className='border-surface-sunken flex min-w-0 items-center gap-3 border-t px-5 py-3.5'>
                    <SourceIcon source={source} />
                    <div className='flex min-w-0 flex-col gap-0.5'>
                      <div className='text-ink truncate font-medium'>{sourceTitle(source)}</div>
                      {source.sourceType === 'UPLOADED_OBJECT' ? (
                        <div className='text-ink-5 truncate text-label'>Uploaded file</div>
                      ) : (
                        <div className='text-ink-5 truncate font-mono text-label' title={source.uri}>
                          {source.uri}
                        </div>
                      )}
                    </div>
                  </div>
                  <div className={`${cell} text-ink-3`}>{SOURCE_TYPE_LABEL[source.sourceType]}</div>
                  <div className={`${cell} text-ink font-mono`}>{source.documentCount}</div>
                  <div className={`${cell} gap-1.5 whitespace-nowrap ${STATUS_CLASS[tone]}`}>
                    <Icon size={16} />
                    {label}
                  </div>
                  <div className={`${cell} justify-end pr-5`}>
                    <Dropdown
                      trigger={['click']}
                      menu={{
                        items: [
                          // An uploaded file can't be re-pointed (the backend refuses it); remove and re-upload instead.
                          ...(source.sourceType === 'UPLOADED_OBJECT'
                            ? []
                            : [{ key: 'edit', label: 'Edit', icon: <Icons.edit size={14} />, onClick: () => openEdit(source) }]),
                          {
                            key: 'delete',
                            label: 'Remove',
                            danger: true,
                            icon: <Icons.trash size={14} />,
                            onClick: () => setDeleteTarget(source)
                          }
                        ]
                      }}
                    >
                      <button type='button' aria-label='Source actions' className='text-ink-4 hover:text-ink flex'>
                        <Icons.dots size={18} />
                      </button>
                    </Dropdown>
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      )}
      {modal}
      <AlertModal
        isOpen={deleteTarget !== null}
        onClose={() => setDeleteTarget(null)}
        onConfirm={handleDelete}
        loading={deleteSource.isPending}
        title='Remove this source?'
        description='It will be excluded from the next reindex; its embedded chunks are removed then too.'
        confirmLabel='Remove'
      />
    </>
  );
}
