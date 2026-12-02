import { JetBrains_Mono, Plus_Jakarta_Sans } from 'next/font/google';

import { cn } from '@/lib/utils';

/**
 * The two design-system fonts (2026-11 redesign). Their next/font CSS variables are applied to
 * <html> (app/layout.tsx) and consumed by `src/styles/theme.css`
 * (`--font-family-sans: var(--font-jakarta), …` → Tailwind `font-sans`), so the theme — not this
 * file — decides which family each role uses. The template's other 14 fonts were removed with its
 * theme presets.
 */
const fontSans = Plus_Jakarta_Sans({
  subsets: ['latin'],
  weight: ['400', '500', '600', '700'],
  style: ['normal', 'italic'],
  variable: '--font-jakarta'
});

const fontMono = JetBrains_Mono({
  subsets: ['latin'],
  variable: '--font-jetbrains'
});

export const fontVariables = cn(fontSans.variable, fontMono.variable);
