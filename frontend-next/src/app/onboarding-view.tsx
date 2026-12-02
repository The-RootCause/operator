import { Icons } from '@/components/icons';
import { SignOutButton } from '@/components/layout/sign-out-button';
import { cn } from '@/lib/utils';
import Link from 'next/link';

/**
 * Onboarding screen — the "no organization" state, rendered by `app/page.tsx`.
 *
 * Layout is the design's 1:1: 64px brand bar (signed-in identity + sign-out), a 560px column at
 * 72px from the top with a 28px rhythm — the three-step header, the 40px title + 15px lead, a white
 * card, and the link/button footer row.
 *
 * The design's create-organization form is deliberately NOT built: `POST /api/v1/orgs` exists but
 * only creates the org row + its identity groups — it does not make the caller a member/owner, so
 * the new org would never show up in that caller's `GET /orgs` (membership comes from the JWT's
 * `group_membership` claim) and they'd land right back here. The card instead explains the two
 * real ways in (an admin adds you; email-domain auto-join, already attempted by `page.tsx`).
 */
export function OnboardingView({ email }: { email?: string }) {
  const domain = email?.split('@')[1];
  const steps = ['Organization', 'First project', 'Connect a model'];

  return (
    <div className='bg-background text-foreground flex min-h-dvh flex-col'>
      <header className='border-border flex h-16 shrink-0 items-center justify-between gap-3 border-b px-4 sm:px-10'>
        <div className='flex items-center gap-2.5'>
          <span className='bg-inverse text-background flex size-[26px] items-center justify-center rounded-button text-lg leading-none font-semibold tracking-tight italic'>
            a
          </span>
          <span className='text-sm font-semibold'>Agent Platform</span>
        </div>
        <div className='text-ink-3 flex items-center gap-4 text-body'>
          {email && <span>Signed in as {email}</span>}
          <SignOutButton className='text-primary hover:text-primary-hover' />
        </div>
      </header>

      <main className='flex flex-1 justify-center px-4 pt-10 pb-16 sm:px-6 sm:pt-[72px]'>
        <div className='flex w-full max-w-[560px] flex-col gap-7'>
          <div className='flex items-center gap-2 text-body'>
            {steps.map((label, i) => (
              <div key={label} className={cn('flex items-center gap-2', i > 0 && 'flex-1')}>
                {i > 0 && <span className='bg-border-strong h-px flex-1' />}
                <span className={cn('flex items-center gap-2', i === 0 ? 'text-ink font-medium' : 'text-ink-4')}>
                  <span
                    className={cn(
                      'flex size-[22px] items-center justify-center rounded-full text-caption',
                      i === 0 ? 'bg-inverse text-primary-foreground' : 'border-border-strong border'
                    )}
                  >
                    {i + 1}
                  </span>
                  {label}
                </span>
              </div>
            ))}
          </div>

          <div className='flex flex-col gap-2.5'>
            <h1 className='text-display-lg leading-heading font-semibold tracking-snug'>No organization yet</h1>
            <p className='text-ink-3 text-title leading-relaxed text-pretty'>
              {email ? (
                <>
                  No organization includes <span className='text-ink'>{email}</span> yet.
                </>
              ) : (
                'Your account is not part of an organization yet.'
              )}{' '}
              Ask an admin to add you, then come back here.
            </p>
          </div>

          <div className='bg-card border-border flex flex-col gap-[22px] rounded-card border p-7'>
            <div className='flex flex-col gap-1.5'>
              <div className='text-ink text-body font-medium'>Ask an admin to add you</div>
              <div className='text-ink-4 text-xs leading-normal'>
                An organization admin can add your account to their organization from your identity
                provider&apos;s admin console.
              </div>
            </div>
            <div className='bg-border h-px' />
            <div className='flex flex-col gap-1.5'>
              <div className='text-ink text-body font-medium'>
                Or sign in with your work email <span className='text-ink-5 font-normal'>· automatic</span>
              </div>
              <div className='text-ink-4 text-xs leading-normal'>
                {domain ? (
                  <>
                    Organizations can let anyone with a matching email domain join automatically.{' '}
                    <span className='text-ink-3 font-mono'>{domain}</span> doesn&apos;t match one yet.
                  </>
                ) : (
                  'Organizations can let anyone with a matching email domain join automatically.'
                )}
              </div>
            </div>
          </div>

          <div className='flex items-center justify-between'>
            <SignOutButton className='text-primary hover:text-primary-hover text-sm'>
              Use a different account
            </SignOutButton>
            <Link
              href='/'
              className='bg-primary hover:bg-primary-hover text-primary-foreground inline-flex h-[42px] items-center gap-2 rounded-input px-5 text-sm font-medium transition-colors'
            >
              Check again
              <Icons.arrowRight size={18} />
            </Link>
          </div>
        </div>
      </main>
    </div>
  );
}
