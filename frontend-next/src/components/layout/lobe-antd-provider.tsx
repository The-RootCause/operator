'use client';

import { AntdRegistry } from '@ant-design/nextjs-registry';
import { EmotionRegistry } from '@/components/layout/emotion-registry';
import {
  ConfigProvider as LobeConfigProvider,
  ThemeProvider as LobeThemeProvider
} from '@lobehub/ui';
import { ConfigProvider as AntdConfigProvider, theme as antdTheme } from 'antd';
import { Icons } from '@/components/icons';
import type { ThemeConfig } from 'antd';
import { readCssNumber, readCssPx, readCssVar } from '@/styles/tokens';
import { useTheme } from 'next-themes';
import * as m from 'motion/react-m';
import * as React from 'react';

/**
 * Bridges next-themes' resolved light/dark mode into LobeHub UI / antd's theme algorithm.
 *
 * `useTheme()` returns `resolvedTheme: undefined` until after mount (next-themes avoids guessing
 * during SSR to prevent a hydration mismatch on the *text* it renders elsewhere). We fall back to
 * 'light' for that first render — the rest of the app's actual dark-mode class is already applied
 * synchronously pre-paint by next-themes' injected script (see app/layout.tsx), so this only
 * affects the antd/LobeHub-driven components' *first* paint for a dark-mode user: a brief flash
 * to the correct theme on mount, not a hydration error. Documented in ../../../CLAUDE.md.
 */
type ThemeMode = 'light' | 'dark';

/** Theme variables (from `src/styles/theme.css`) the antd theme is built from. */
const COLOR_VARS = [
  'background', 'card', 'popover', 'surface-subtle', 'surface-sunken', 'sidebar', 'topbar', 'hover-wash', 'scrim',
  'foreground', 'ink-2', 'ink-3', 'ink-4', 'ink-5', 'ink-6',
  'border', 'border-strong', 'focus-ring',
  'primary', 'primary-foreground', 'primary-hover', 'primary-active', 'primary-soft', 'primary-softer', 'primary-text', 'primary-border',
  'success', 'success-soft', 'success-border', 'warning', 'warning-soft', 'warning-border',
  'destructive', 'danger-soft', 'danger-border', 'tooltip', 'segmented-track'
] as const;
type ColorVar = (typeof COLOR_VARS)[number];
type Palette = Record<ColorVar, string>;

const RADII = ['mark', 'tag', 'badge', 'nav', 'button', 'input', 'tile', 'avatar', 'card', 'dialog'] as const;
type RadiusName = (typeof RADII)[number];

interface ThemeNumbers {
  radius?: number;
  /** Semantic radii (`--radius-button` …) as computed px — see theme.css. */
  radii: Partial<Record<RadiusName, number>>;
  fontSize: Partial<Record<'xs' | 'body' | 'sm' | 'title' | 'h4' | 'stat' | 'h2' | 'display', number>>;
  controlHeight?: number;
  controlHeightSM?: number;
  controlHeightLG?: number;
  controlPx?: number;
  topbarHeight?: number;
  weightMedium?: number;
  weightSemibold?: number;
  borderWidth?: number;
  focusWidth?: number;
  durations: Partial<Record<'fast' | 'base' | 'slow', string>>;
  ease: Partial<Record<'standard' | 'out', string>>;
}

/** SSR / pre-mount palette: `var(--x)` references (valid CSS in antd's css-var mode). */
const VAR_PALETTE = Object.fromEntries(COLOR_VARS.map((k) => [k, `var(--${k})`])) as Palette; // never fed to color math
const EMPTY_NUMBERS: ThemeNumbers = { radii: {}, fontSize: {}, durations: {}, ease: {} };

function readPalette(): Palette {
  return Object.fromEntries(COLOR_VARS.map((k) => [k, readCssVar(`--${k}`) || `var(--${k})`])) as Palette;
}

function readNumbers(): ThemeNumbers {
  const fsz = (k: string) => readCssPx(`--font-size-${k}`);
  return {
    radius: readCssPx('--radius'),
    radii: Object.fromEntries(RADII.map((k) => [k, readCssPx(`--radius-${k}`)])) as ThemeNumbers['radii'],
    fontSize: { xs: fsz('xs'), body: fsz('body'), sm: fsz('sm'), title: fsz('title'), h4: fsz('h4'), stat: fsz('stat'), h2: fsz('h2'), display: fsz('display') },
    controlHeight: readCssPx('--control-height'),
    controlHeightSM: readCssPx('--control-height-sm'),
    controlHeightLG: readCssPx('--control-height-lg'),
    controlPx: readCssPx('--control-px'),
    topbarHeight: readCssPx('--topbar-height'),
    weightMedium: readCssNumber('--font-weight-medium'),
    weightSemibold: readCssNumber('--font-weight-semibold'),
    borderWidth: readCssPx('--border-width'),
    focusWidth: readCssPx('--border-width-focus'),
    durations: { fast: readCssVar('--duration-fast'), base: readCssVar('--duration-base'), slow: readCssVar('--duration-slow') },
    ease: { standard: readCssVar('--ease-standard'), out: readCssVar('--ease-out') }
  };
}

/** Drops undefined/empty entries so antd keeps its own default for anything not resolved yet. */
function defined<T extends object>(o: T): Partial<T> {
  return Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined && v !== '')) as Partial<T>;
}

/**
 * Builds the antd theme from the theme's CSS variables (`src/styles/theme.css` is the single
 * source of truth — nothing here holds a value).
 *
 * Why an explicit `algorithm` (and not just `token.colorPrimary`): LobeHub's `ThemeProvider`
 * merges our `theme` over its own `createLobeAntdTheme(...)`, whose algorithm spreads its preset
 * `primaryTokens` last; and antd's `formatToken` deletes every *seed* key from the `token`
 * override map (node_modules/antd/es/theme/util/alias.js). So we supply our own chain — antd's
 * stock light/dark algorithm seeded with the real primary, then an overlay pinning map tokens to
 * the theme. Before mount (SSR) the global color tokens are left at antd's defaults — LobeHub's
 * custom-token generator runs color math on them, so they must be concrete — while every
 * component token is a `var(--x)` reference (correct on first paint); after mount the computed
 * CSS values are read and the full theme applies before the next paint.
 */
function buildAntdTheme(mode: ThemeMode, c: Palette, n: ThemeNumbers, resolved: boolean): ThemeConfig {
  const fs = n.fontSize;
  const rd = n.radii;
  /** Same radius for every size variant of a component (antd picks SM/LG by control size). */
  const allSizes = (px: number | undefined) => ({ borderRadius: px, borderRadiusSM: px, borderRadiusLG: px });
  const base = mode === 'dark' ? antdTheme.darkAlgorithm : antdTheme.defaultAlgorithm;
  // Component tokens are interpolated straight into antd's generated CSS (no color math), so they
  // reference the token CSS variables instead of concrete values: one definition that follows
  // `.dark` at runtime. (Concrete per-mode values here went stale — the SSR'd light component
  // CSS kept winning over the client's dark pass under the same css-var scope.)
  const v = (name: ColorVar) => `var(--${name})`;
  const overlay = (_seed: unknown, map: Record<string, unknown> = {}) => ({
    ...map,
    colorPrimary: c.primary,
    colorPrimaryHover: c['primary-hover'],
    colorPrimaryActive: c['primary-active'],
    colorPrimaryBg: c['primary-soft'],
    colorPrimaryBgHover: c['primary-soft'],
    colorPrimaryBorder: c['primary-border'],
    colorPrimaryBorderHover: c.primary,
    colorPrimaryText: c['primary-text'],
    colorPrimaryTextHover: c['primary-hover'],
    colorPrimaryTextActive: c['primary-active'],
    colorLink: c.primary,
    colorLinkHover: c['primary-hover'],
    colorLinkActive: c['primary-active'],
    colorInfo: c.primary,
    colorInfoBg: c['primary-softer'],
    colorInfoBorder: c['primary-border'],
    colorSuccess: c.success,
    colorSuccessBg: c['success-soft'],
    colorSuccessBorder: c['success-border'],
    colorWarning: c.warning,
    colorWarningBg: c['warning-soft'],
    colorWarningBorder: c['warning-border'],
    colorError: c.destructive,
    colorErrorBg: c['danger-soft'],
    colorErrorBorder: c['danger-border'],
    colorText: c.foreground,
    colorTextSecondary: c['ink-3'],
    colorTextTertiary: c['ink-4'],
    colorTextQuaternary: c['ink-6'],
    colorTextDescription: c['ink-4'],
    colorTextPlaceholder: c['ink-5'],
    colorTextHeading: c.foreground,
    colorTextLabel: c['ink-2'],
    colorTextLightSolid: c['primary-foreground'],
    colorIcon: c['ink-4'],
    colorIconHover: c.foreground,
    colorBgLayout: c.background,
    colorBgContainer: c.card,
    colorBgElevated: c.popover,
    colorBgSpotlight: c.tooltip,
    colorBgMask: c.scrim,
    colorBorder: c['border-strong'],
    colorBorderSecondary: c.border,
    colorSplit: c.border,
    colorFillAlter: c['surface-subtle'],
    colorFillQuaternary: c['surface-subtle'],
    colorFillTertiary: c['surface-sunken'],
    colorFillSecondary: c['surface-sunken'],
    controlOutline: c['focus-ring'],
    controlItemBgActive: c['primary-soft'],
    controlItemBgActiveHover: c['primary-soft'],
    controlItemBgHover: c['surface-sunken'],
    boxShadow: 'var(--elevation-pop)',
    boxShadowSecondary: 'var(--elevation-pop)',
    boxShadowTertiary: 'var(--elevation-xs)'
  });
  return {
    // Pre-mount (`resolved=false`) only the stock algorithm runs: LobeHub's custom-token generator
    // does color math (polished) on the global tokens, so `var()` strings can't go there. Component
    // tokens below are always `var(--x)`, so buttons/tables/cards are already themed on first paint.
    algorithm: resolved ? [base, overlay as unknown as typeof base] : base,
    token: defined({
      // Seeds only once real values are known — `var()` strings can't go through color math.
      ...(resolved
        ? {
            colorPrimary: c.primary,
            colorError: c.destructive,
            colorSuccess: c.success,
            colorWarning: c.warning,
            colorInfo: c.primary,
            colorTextBase: c.foreground,
            colorBgBase: c.card
          }
        : {}),
      borderRadius: rd.input,
      borderRadiusXS: rd.tag,
      borderRadiusSM: rd.nav,
      borderRadiusLG: rd.card,
      borderRadiusOuter: rd.tag,
      fontSize: fs.body,
      fontSizeSM: fs.xs,
      fontSizeLG: fs.sm,
      fontSizeHeading1: fs.display,
      fontSizeHeading2: fs.h2,
      fontSizeHeading3: fs.stat,
      fontSizeHeading4: fs.h4,
      fontSizeHeading5: fs.title,
      fontFamily: 'var(--font-family-sans)',
      fontFamilyCode: 'var(--font-family-mono)',
      fontWeightStrong: n.weightSemibold,
      lineWidth: n.borderWidth,
      lineWidthFocus: n.focusWidth,
      controlOutlineWidth: n.focusWidth,
      controlHeight: n.controlHeight,
      controlHeightSM: n.controlHeightSM,
      controlHeightLG: n.controlHeightLG,
      motionDurationFast: n.durations.fast,
      motionDurationMid: n.durations.base,
      motionDurationSlow: n.durations.slow,
      motionEaseInOut: n.ease.standard,
      motionEaseOut: n.ease.out
    }),
    components: {
      Button: {
        colorPrimary: v('primary'),
        colorPrimaryHover: v('primary-hover'),
        colorPrimaryActive: v('primary-active'),
        colorLink: v('primary'),
        fontWeight: n.weightMedium,
        defaultBorderColor: v('border-strong'),
        defaultColor: v('foreground'),
        defaultBg: v('card'),
        defaultHoverBg: v('surface-subtle'),
        defaultHoverBorderColor: v('border-strong'),
        defaultHoverColor: v('foreground'),
        defaultActiveBg: v('surface-sunken'),
        defaultActiveBorderColor: v('border-strong'),
        defaultActiveColor: v('foreground'),
        primaryColor: v('primary-foreground'),
        ...allSizes(rd.button),
        contentFontSize: fs.body,
        paddingInline: n.controlPx,
        defaultShadow: 'none',
        primaryShadow: 'none',
        dangerShadow: 'none',
        contentFontSizeSM: fs.xs
      },
      Card: {
        borderRadiusLG: rd.card,
        bodyPadding: 20,
        headerPadding: 20,
        headerBg: 'transparent',
        headerHeight: n.topbarHeight,
        headerFontSize: fs.title
      },
      Layout: { headerBg: v('topbar'), siderBg: v('sidebar'), bodyBg: v('background') },
      Menu: {
        itemSelectedBg: v('card'),
        itemSelectedColor: v('foreground'),
        itemHoverBg: v('hover-wash'),
        itemActiveBg: v('card'),
        itemColor: v('ink-2'),
        itemHeight: 32,
        itemBorderRadius: rd.nav,
        subMenuItemBorderRadius: rd.nav,
        iconSize: 16
      },
      Tabs: {
        inkBarColor: v('foreground'),
        itemActiveColor: v('foreground'),
        itemSelectedColor: v('foreground'),
        itemHoverColor: v('foreground'),
        itemColor: v('ink-4'),
        titleFontSize: fs.body
      },
      Segmented: {
        borderRadius: rd.input,
        borderRadiusLG: rd.input,
        borderRadiusSM: rd.nav,
        borderRadiusXS: rd.nav,
        trackBg: v('segmented-track'),
        itemSelectedBg: v('card'),
        itemColor: v('ink-4'),
        itemSelectedColor: v('foreground'),
        itemHoverColor: v('foreground')
      },
      Table: {
        borderRadius: rd.card,
        borderRadiusLG: rd.card,
        headerBorderRadius: rd.card,
        headerBg: v('surface-subtle'),
        headerColor: v('ink-5'),
        footerBg: v('surface-subtle'),
        headerSortActiveBg: v('surface-sunken'),
        headerSortHoverBg: v('surface-sunken'),
        bodySortBg: v('surface-subtle'),
        rowHoverBg: v('surface-subtle'),
        rowExpandedBg: v('surface-subtle'),
        rowSelectedBg: v('primary-softer'),
        rowSelectedHoverBg: v('primary-soft'),
        fixedHeaderSortActiveBg: v('surface-sunken'),
        borderColor: v('border'),
        cellPaddingBlock: 14,
        cellPaddingInline: 20,
        headerSplitColor: 'transparent'
      },
      Modal: {
        borderRadiusLG: rd.dialog,
        titleFontSize: fs.h4,
        contentBg: v('popover'),
        headerBg: v('popover'),
        footerBg: v('popover'),
        boxShadow: 'var(--elevation-modal)'
      },
      // Field backgrounds pinned to `--card`: antd derives these component tokens once from the
      // stock (light) algorithm, so without them Select/Input stayed white in `.dark`.
      Input: {
        ...allSizes(rd.input),
        activeBorderColor: v('primary'),
        hoverBorderColor: v('ink-6'),
        activeShadow: 'var(--elevation-focus)',
        activeBg: v('card'),
        hoverBg: v('card')
      },
      InputNumber: {
        ...allSizes(rd.input),
        activeBorderColor: v('primary'),
        hoverBorderColor: v('ink-6'),
        activeShadow: 'var(--elevation-focus)',
        activeBg: v('card'),
        hoverBg: v('card')
      },
      DatePicker: { ...allSizes(rd.input), activeBg: v('card'), hoverBg: v('card') },
      Select: {
        ...allSizes(rd.input),
        selectorBg: v('card'),
        clearBg: v('card'),
        activeBorderColor: v('primary'),
        hoverBorderColor: v('ink-6'),
        activeOutlineColor: v('focus-ring'),
        optionSelectedBg: v('primary-soft')
      },
      Tag: { borderRadiusSM: rd.tag, defaultBg: v('surface-sunken'), defaultColor: v('ink-3') },
      Tooltip: { borderRadius: rd.nav, colorBgSpotlight: v('tooltip') },
      Dropdown: { borderRadiusLG: rd.tile, borderRadiusSM: rd.nav },
      Popover: { borderRadiusLG: rd.tile },
      Breadcrumb: {
        itemColor: v('ink-4'),
        lastItemColor: v('foreground'),
        linkColor: v('ink-4'),
        linkHoverColor: v('foreground'),
        separatorColor: v('ink-6')
      },
      Switch: { colorPrimary: v('primary'), colorPrimaryHover: v('primary-hover') },
      Alert: { borderRadiusLG: rd.tile }
    }
  };
}

/**
 * Reads the theme's CSS variables after mount and again whenever <html>'s class changes (the
 * `.dark` toggle), so antd always mirrors `theme.css`. `useLayoutEffect` → applied before paint.
 */
function useCssThemeValues(): { palette: Palette; numbers: ThemeNumbers; resolved: boolean } {
  const [state, setState] = React.useState({ palette: VAR_PALETTE, numbers: EMPTY_NUMBERS, resolved: false });
  React.useLayoutEffect(() => {
    const read = () => setState({ palette: readPalette(), numbers: readNumbers(), resolved: true });
    read();
    const obs = new MutationObserver(read);
    obs.observe(document.documentElement, { attributes: true, attributeFilter: ['class', 'style', 'data-theme'] });
    return () => obs.disconnect();
  }, []);
  return state;
}

const MODAL_DEFAULTS = { closeIcon: <Icons.close size={20} /> };

function LobeThemeBridge({ children }: { children: React.ReactNode }) {
  const { resolvedTheme } = useTheme();
  const themeMode: ThemeMode = resolvedTheme === 'dark' ? 'dark' : 'light';
  const { palette, numbers, resolved } = useCssThemeValues();
  const antdThemeConfig = React.useMemo(
    () => buildAntdTheme(themeMode, palette, numbers, resolved),
    [themeMode, palette, numbers, resolved]
  );

  return (
    <LobeThemeProvider
      themeMode={themeMode}
      // Still seeds LobeHub's *own* antd-style custom tokens (used by its Markdown/Highlighter/
      // chat bubbles etc.) — `blue`/`slate` are the closest presets to the design's primary and
      // ink ramps. antd components themselves use `ANTD_THEMES` below (see `buildAntdTheme`).
      customTheme={{ primaryColor: 'blue', neutralColor: 'slate' }}
      theme={antdThemeConfig}
      // Both stay off — see this file's history in ../../../CLAUDE.md: `enableGlobalStyle` injects
      // an unlayered body reset that beats Tailwind's layered base styles; `enableCustomFonts`
      // pulls LobeHub's own CDN webfonts. Fonts come from next/font (Plus Jakarta Sans /
      // JetBrains Mono) via `--font-sans`/`--font-mono`.
      enableGlobalStyle={false}
      enableCustomFonts={false}
    >
      {/* App-wide antd defaults (nested ConfigProvider merges with LobeHub's): the design's
          close glyph (dialogs: the `close` glyph, 20px, --ink-4 — placed by `.ant-modal-close`
          in globals.css). */}
      <AntdConfigProvider modal={MODAL_DEFAULTS} drawer={MODAL_DEFAULTS}>
        {children}
      </AntdConfigProvider>
    </LobeThemeProvider>
  );
}

/**
 * Root provider for the LobeHub UI (antd-based) slice of the app: the dashboard shell (sidebar +
 * header) and the /dashboard/product table proof-of-concept. See ../../../CLAUDE.md's "LobeHub UI"
 * section for the SSR-registry rationale and its known limitation.
 *
 * `AntdRegistry` (from `@ant-design/nextjs-registry`) sets up the shared `@ant-design/cssinjs`
 * cache + `useServerInsertedHTML` extraction antd itself needs for correct App Router SSR
 * (avoids the classic "unstyled antd flash" on first paint) — it must wrap everything that renders
 * antd/LobeHub components.
 *
 * `EmotionRegistry` does the same job for the *separate* ambient `@emotion/react` cache that
 * `@lobehub/ui`'s always-on `EssentialStyle`/`GlobalStyle` (built on `antd-style`'s
 * `createGlobalStyle`, i.e. `@emotion/react`'s `Global`) render into — without it, `Global`'s SSR
 * output (a real `<style>` element) structurally mismatches its client output (`null`), which was
 * the actual cause of the hydration error on every `/(platform)/orgs/**` route. See
 * `emotion-registry.tsx`'s own header comment for the full root-cause writeup, and
 * `src/components/layout/CLAUDE.md`'s former "Known issue" section (now fixed).
 */
export function LobeAntdProvider({ children }: { children: React.ReactNode }) {
  return (
    <EmotionRegistry>
      {/* `layer`: emit antd styles into `@layer antd` — see the layer-order note atop globals.css. */}
      <AntdRegistry layer>
        {/* LobeHub's own ConfigProvider (distinct from antd's) supplies the `motion` component
            several base components (Button, ActionIcon, ...) read via context — without it they
            throw "Please wrap your app with <ConfigProvider>" at render time. We pass the
            `motion/react-m` bundle (the lighter LazyMotion-friendly build lobehub's types expect)
            rather than the full `motion/react` package. */}
        <LobeConfigProvider motion={m}>
          <LobeThemeBridge>{children}</LobeThemeBridge>
        </LobeConfigProvider>
      </AntdRegistry>
    </EmotionRegistry>
  );
}
