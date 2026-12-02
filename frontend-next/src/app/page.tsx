import { OnboardingView } from './onboarding-view';
import { redirect } from 'next/navigation';
import { getServerSession, loginUrl } from '@/lib/platform-api/session';
import { serverApiFetch, serverApiPost } from '@/lib/platform-api/server';
import type { AutoJoinResult, Organization } from '@/types/platform';

/**
 * Platform entry point (served at `localhost:23000` on the host; the container listens on 3000):
 * check the session, land on the user's first org, or show an explicit dead-end state.
 *
 * `GET /orgs` is filtered to the caller's org memberships (see backend
 * `OrganizationController.list`), so an empty result means "this account has no org membership
 * yet". Before showing a dead end this calls `POST /orgs/auto-join`: a caller whose email domain matches
 * an org's configured `domain` gets silently assigned as a plain member and redirected straight to
 * it. No match means a human admin needs to add them manually in the identity provider — see the message below.
 * Deliberately no client-side org picker/switcher/creation UI anywhere in this flow (out of scope
 * by design — this platform is single-org-per-user). For the dead-end screen itself see `./onboarding-view.tsx` (incl. why its create-organization form isn't built).
 */
export default async function Page() {
  const session = await getServerSession();
  if (!session) {
    redirect(loginUrl());
  }

  const orgs = await serverApiFetch<Organization[]>('/orgs').catch(() => []);
  if (orgs.length > 0) {
    redirect(`/orgs/${orgs[0].id}`);
  }

  const autoJoin = await serverApiPost<AutoJoinResult>('/orgs/auto-join').catch(() => ({ joined: false, organization: null }) as AutoJoinResult);
  if (autoJoin.joined && autoJoin.organization) {
    redirect(`/orgs/${autoJoin.organization.id}`);
  }

  return <OnboardingView email={session.user?.email} />;
}
