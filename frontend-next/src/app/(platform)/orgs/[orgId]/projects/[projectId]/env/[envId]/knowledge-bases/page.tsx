import { KnowledgeBasesView } from '@/features/platform/knowledge-bases/components/knowledge-bases-view';

export const metadata = { title: 'Agent Platform: Knowledge Base' };

type PageProps = { params: Promise<{ projectId: string; envId: string }> };

// `KnowledgeBasesView` renders its own `PageContainer` — the page title, status line and header
// actions all come from the fetched knowledge base.
export default async function Page({ params }: PageProps) {
  const { projectId, envId } = await params;

  return <KnowledgeBasesView envId={envId} projectId={projectId} />;
}
