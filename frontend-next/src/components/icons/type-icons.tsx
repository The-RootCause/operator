/**
 * Icons for third-party services and recognizable types, built on `BrandIcon` (`./brands.tsx`):
 *   - `<ServiceIcon url=… name=… fallback=… />` — the logo of the service a URL (host → brand,
 *     `./service-brand.ts`) or a secret / variable name points at; `fallback` when unknown. Never
 *     loads a favicon or anything else from the network.
 *   - `<FileTypeIcon name=… mime=… />` — Simple Icons marks for Markdown / JSON / YAML / HTML,
 *     consistent (Lucide) file glyphs for the rest (PDF, Word, Excel, PowerPoint, CSV, text, …).
 *   - `toolBrand(kind, binding)` — the brand a tool shows: its service for HTTP / MCP tools whose
 *     URL matches, else the kind's mark (MCP, JavaScript, Java); `null` → the kind's (Lucide) glyph.
 * Decorative by default (`aria-hidden`): the name / URL is always in adjacent text.
 */
import * as React from 'react';
import { Icon, type GlyphName } from '@/components/icons';
import { cn } from '@/lib/utils';
import { BrandIcon, MarkFrame } from './brands';
import { fileKind, type FileKind } from './file-type';
import {
  serviceFromName,
  serviceFromUrl,
  serviceFromUrlInProject,
  type ProjectGitInfo
} from './service-brand';

export interface ServiceIconProps {
  url?: string | null;
  /** Secret / variable key (`STRIPE_SECRET_KEY`); used when `url` doesn't match. */
  name?: string | null;
  size?: number;
  variant?: 'tile' | 'bare';
  /** Rendered when nothing matches (default: nothing). */
  fallback?: React.ReactNode;
  /** The project's git provider + repo URL: URLs on its (self-hosted) git host get its mark. */
  project?: ProjectGitInfo | null;
  className?: string;
}

export function ServiceIcon({
  url,
  name,
  size = 16,
  variant = 'bare',
  fallback = null,
  project,
  className
}: ServiceIconProps) {
  const brand = serviceFromUrlInProject(url, project) ?? serviceFromName(name);
  if (!brand) return <>{fallback}</>;
  return (
    <BrandIcon provider={brand} size={size} variant={variant} decorative className={className} />
  );
}

const FILE_BRAND: Partial<Record<FileKind, string>> = {
  MARKDOWN: 'FILE_MARKDOWN',
  JSON: 'FILE_JSON',
  YAML: 'FILE_YAML',
  HTML: 'FILE_HTML'
};

export const FILE_GLYPH: Record<FileKind, GlyphName> = {
  PDF: 'picture_as_pdf',
  WORD: 'description',
  EXCEL: 'table_chart',
  POWERPOINT: 'slideshow',
  MARKDOWN: 'article',
  CSV: 'table_rows',
  JSON: 'data_object',
  YAML: 'data_object',
  HTML: 'code',
  XML: 'code',
  TEXT: 'article',
  IMAGE: 'image',
  AUDIO: 'music_note',
  VIDEO: 'videocam',
  ARCHIVE: 'folder_zip',
  OTHER: 'draft'
};

const FILE_LABEL: Record<FileKind, string> = {
  PDF: 'PDF',
  WORD: 'Word document',
  EXCEL: 'Spreadsheet',
  POWERPOINT: 'Presentation',
  MARKDOWN: 'Markdown',
  CSV: 'CSV',
  JSON: 'JSON',
  YAML: 'YAML',
  HTML: 'HTML',
  XML: 'XML',
  TEXT: 'Text',
  IMAGE: 'Image',
  AUDIO: 'Audio',
  VIDEO: 'Video',
  ARCHIVE: 'Archive',
  OTHER: 'File'
};

export function FileTypeIcon({
  name,
  mime,
  size = 16,
  variant = 'bare',
  className
}: {
  name?: string | null;
  mime?: string | null;
  size?: number;
  variant?: 'tile' | 'bare';
  className?: string;
}) {
  const kind = fileKind(name, mime);
  const brand = FILE_BRAND[kind];
  if (brand)
    return (
      <BrandIcon provider={brand} size={size} variant={variant} decorative className={className} />
    );
  const glyphSize = variant === 'bare' ? size : Math.round(size * 0.64);
  return (
    <MarkFrame
      title={FILE_LABEL[kind]}
      size={size}
      variant={variant}
      decorative
      className={cn('text-ink-3', className)}
    >
      <Icon name={FILE_GLYPH[kind]} size={glyphSize} />
    </MarkFrame>
  );
}

/** Brand key a tool shows (service for HTTP / MCP by URL, else the kind's mark), or `null`. */
export function toolBrand(kind: string, binding?: unknown): string | null {
  const url =
    binding && typeof binding === 'object' && typeof (binding as { url?: unknown }).url === 'string'
      ? (binding as { url: string }).url
      : null;
  if (kind === 'HTTP') return serviceFromUrl(url);
  if (kind === 'MCP_SERVER') return serviceFromUrl(url) ?? 'MCP';
  if (kind === 'JAVASCRIPT') return 'JAVASCRIPT';
  if (kind === 'JAVA_BEAN') return 'JAVA';
  return null;
}

/** A project as the environment / branch UI sees it: git-backed when it has an owner + repo name. */
export interface VcsProject {
  gitProvider?: string | null;
  githubRepoOwner?: string | null;
  githubRepoName?: string | null;
}

/** True when a project is backed by a real git repo (else the platform versions it: "gitless"). */
export function isGitBacked(project: VcsProject | null | undefined): boolean {
  return !!project?.githubRepoOwner && !!project?.githubRepoName;
}

/** Brand key for a project's environments / branches: its git provider, or `null` when gitless. */
export function vcsBrand(project: VcsProject | null | undefined): string | null {
  return isGitBacked(project) ? (project?.gitProvider ?? 'GITHUB') : null;
}

/**
 * Environment / branch mark: the project's git provider (GitHub / GitLab / Gitea) when it's
 * git-backed, else a neutral "versioned" glyph (built-in versioning). Decorative.
 */
export function VcsMark({
  project,
  size = 16,
  className
}: {
  project: VcsProject | null | undefined;
  size?: number;
  className?: string;
}) {
  const brand = vcsBrand(project);
  if (brand) {
    return (
      <BrandIcon
        provider={brand}
        size={size}
        variant='bare'
        decorative
        className={cn('shrink-0', className)}
      />
    );
  }
  return <Icon name='history' size={size} className={cn('shrink-0', className)} />;
}
