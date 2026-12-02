'use client';

import { ModelConfigsTable } from './model-configs-table';
import { ModelConfigEditorDrawer } from './model-config-editor-drawer';

/**
 * Renders the model-configs table for `models/page.tsx`, and — when `modelConfigId` is passed
 * from `models/[modelConfigId]/page.tsx` — the same table with the editor `Drawer` open on top of
 * it (the Voiceflow/Linear "table stays visible behind the panel" pattern this codebase already
 * uses for products/projects, see `product-form-drawer.tsx`'s header comment).
 */
export function ModelConfigsView({
  orgId,
  projectId,
  modelConfigId
}: {
  orgId: string;
  projectId: string;
  modelConfigId?: string;
}) {
  return (
    <>
      <ModelConfigsTable orgId={orgId} projectId={projectId} />
      {modelConfigId && (
        <ModelConfigEditorDrawer orgId={orgId} projectId={projectId} modelConfigId={modelConfigId} />
      )}
    </>
  );
}
