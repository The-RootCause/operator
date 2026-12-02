import PageContainer from '@/components/layout/page-container';
import { SettingsView } from '@/features/platform/settings/components/settings-view';

export const metadata = { title: 'Agent Platform: Settings' };

type PageProps = { params: Promise<{ orgId: string }> };

// No `pageTitle` here: the settings layout puts the left settings sub-nav beside a per-section title,
// so `SettingsView` renders each section's own header instead of one shared "Settings" title.
export default async function Page({ params }: PageProps) {
  const { orgId } = await params;

  return (
    <PageContainer>
      <SettingsView orgId={orgId} />
    </PageContainer>
  );
}
