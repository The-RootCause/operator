'use client';

import { signOut } from '@/lib/platform-api/auth-client';
import * as React from 'react';

/** Text button that signs out via `POST /auth/logout` (see `auth-client.ts`'s `signOut`). */
export function SignOutButton({ className, children = 'Sign out' }: { className?: string; children?: React.ReactNode }) {
  const [pending, setPending] = React.useState(false);
  return (
    <button
      type='button'
      disabled={pending}
      className={className}
      onClick={() => {
        setPending(true);
        void signOut();
      }}
    >
      {children}
    </button>
  );
}
