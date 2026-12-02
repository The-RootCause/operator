import { ConversationDetailView } from '@/features/platform/conversations/components/conversation-detail-view';
import { Skeleton } from 'antd';
import { ensureFound } from '@/lib/platform-api/server-guards';
import type { ConversationTimeline } from '@/types/platform';
import * as React from 'react';

export const metadata = { title: 'Agent Platform: Conversation' };

type PageProps = { params: Promise<{ envId: string; conversationId: string }> };

// Full-bleed (no `PageContainer`): the detail view renders its own white header band + tab body
// with independent scroll regions and right rails, filling `#platform-main-content`.
export default async function Page({ params }: PageProps) {
  const { envId, conversationId } = await params;
  // Unknown id, or a conversation of another environment than the URL's → in-shell not-found state
  // with a real HTTP 404. Without this the view's `useSuspenseQuery` failed inside the
  // Suspense boundary mid-stream: HTTP 200 plus React #419 (server render aborted → client retry).
  // The timeline endpoint is the only per-conversation GET; there's no lighter lookup.
  await ensureFound<ConversationTimeline>(
    `/conversations/${encodeURIComponent(conversationId)}/timeline`,
    (timeline) => timeline.environmentId === envId
  );

  return (
    <React.Suspense
      fallback={
        <div className='px-8 py-7'>
          <Skeleton active paragraph={{ rows: 6 }} />
        </div>
      }
    >
      <ConversationDetailView envId={envId} conversationId={conversationId} />
    </React.Suspense>
  );
}
