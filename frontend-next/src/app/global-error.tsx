'use client';

import { useEffect } from 'react';
import '../styles/globals.css';

// global-error replaces the root layout when it errors, so globals.css is not
// loaded by the root layout here — it imports globals.css itself so the theme tokens apply.
export default function GlobalError({
  error,
  reset
}: {
  error: Error & { digest?: string };
  reset: () => void;
}) {
  useEffect(() => {
    console.error(error);
  }, [error]);

  return (
    <html lang='en'>
      <body className='bg-background text-foreground flex min-h-screen items-center justify-center font-sans'>
        <div className='p-4 text-center'>
          <h1 className='mb-2 text-2xl font-semibold'>Something went wrong</h1>
          <p className='text-ink-3 mb-5'>An unexpected error occurred. Please try again.</p>
          <button
            onClick={() => reset()}
            className='border-border-strong cursor-pointer rounded-md border bg-transparent px-5 py-2'
          >
            Try again
          </button>
        </div>
      </body>
    </html>
  );
}
