'use client';

import { useMemo } from 'react';
import { useTheme } from 'next-themes';
import { DiffModeEnum, DiffView } from '@git-diff-view/react';
import { generateDiffFile } from '@git-diff-view/file';
import '@git-diff-view/react/styles/diff-view-pure.css';

/**
 * Thin wrapper around the same `@git-diff-view` viewer `conflicts-panel.tsx` already uses, shared
 * by the merge preview's per-resource pane and the conflicts tab so both render diffs
 * identically. `oldText`/`newText` are whole documents (YAML from the conflict-detail API, or the
 * client-composed definition JSON from `../lib/changed-resources.ts`).
 */
export function DefinitionDiff({
  fileName,
  oldText,
  newText,
  lang = 'json',
  mode = 'unified'
}: {
  fileName: string;
  oldText: string;
  newText: string;
  lang?: string;
  mode?: 'unified' | 'split';
}) {
  const { resolvedTheme } = useTheme();
  const theme: 'light' | 'dark' = resolvedTheme === 'dark' ? 'dark' : 'light';

  const diffFile = useMemo(() => {
    const file = generateDiffFile(fileName, oldText, fileName, newText, lang, lang);
    file.initTheme(theme);
    file.init();
    if (mode === 'split') file.buildSplitDiffLines();
    else file.buildUnifiedDiffLines();
    return file;
  }, [fileName, oldText, newText, lang, theme, mode]);

  return (
    <DiffView
      diffFile={diffFile}
      diffViewMode={mode === 'split' ? DiffModeEnum.Split : DiffModeEnum.Unified}
      diffViewTheme={theme}
      diffViewHighlight
      diffViewWrap
      diffViewFontSize={12}
    />
  );
}
