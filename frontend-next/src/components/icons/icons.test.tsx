import { describe, expect, test } from 'bun:test';
import { renderToStaticMarkup } from 'react-dom/server';
import { FILLED_GLYPHS, GLYPHS, type GlyphName } from './glyph-map';
import { Icon, Icons } from './index';

const glyphNames = Object.keys(GLYPHS) as GlyphName[];

describe('@/components/icons (Lucide)', () => {
  test('every glyph name maps to a Lucide component', () => {
    expect(glyphNames.length).toBeGreaterThan(150);
    for (const name of glyphNames) {
      const C = GLYPHS[name];
      expect(C, name).toBeDefined();
      // lucide-react icons are forwardRef objects carrying a render function
      expect(typeof (C as unknown as { render?: unknown }).render, name).toBe('function');
    }
  });

  test('every glyph renders an SVG with drawn content', () => {
    for (const name of glyphNames) {
      const html = renderToStaticMarkup(<Icon name={name} size={18} />);
      expect(html, name).toStartWith('<svg');
      expect(html, name).toMatch(/<(path|circle|rect|line|polyline|polygon|ellipse)\b/);
      expect(html, name).toContain(`data-icon="${name}"`);
    }
  });

  test('every Icons.* alias resolves to a component that renders', () => {
    const entries = Object.entries(Icons);
    expect(entries.length).toBeGreaterThan(250);
    for (const [alias, C] of entries) {
      expect(typeof C, alias).toBe('object'); // forwardRef
      const html = renderToStaticMarkup(<C />);
      expect(html, alias).toStartWith('<svg');
      const glyph = /data-icon="([^"]+)"/.exec(html)?.[1];
      expect(glyph && glyph in GLYPHS, alias).toBe(true);
    }
  });

  test('semantic aliases keep their meaning', () => {
    const glyphOf = (C: (typeof Icons)[keyof typeof Icons]) =>
      /class="lucide (lucide-[a-z0-9-]+)/.exec(renderToStaticMarkup(<C />))?.[1];
    expect(glyphOf(Icons.agents)).toBe('lucide-bot');
    expect(glyphOf(Icons.tools)).toBe('lucide-wrench');
    expect(glyphOf(Icons.functions)).toBe('lucide-square-function');
    expect(glyphOf(Icons.knowledgeBases)).toBe('lucide-book-open');
    expect(glyphOf(Icons.merge)).toBe('lucide-git-merge');
    expect(glyphOf(Icons.branch)).toBe('lucide-git-fork');
    expect(glyphOf(Icons.spinner)).toBe('lucide-loader-circle');
    expect(glyphOf(Icons.close)).toBe('lucide-x');
  });

  test('decorative by default: aria-hidden, no role', () => {
    const html = renderToStaticMarkup(<Icons.search />);
    expect(html).toContain('aria-hidden="true"');
    expect(html).not.toContain('role=');
    expect(html).toContain('focusable="false"');
  });

  test('title → role=img with a <title>, not hidden', () => {
    const html = renderToStaticMarkup(<Icons.warning title='Warning' />);
    expect(html).toContain('role="img"');
    expect(html).toContain('<title>Warning</title>');
    expect(html).not.toContain('aria-hidden');
  });

  test('aria-label → labelled, not hidden', () => {
    const html = renderToStaticMarkup(<Icon name='close' aria-label='Close' />);
    expect(html).toContain('role="img"');
    expect(html).toContain('aria-label="Close"');
    expect(html).not.toContain('aria-hidden');
  });

  test('size: default comes from CSS (ap-icon), explicit px sets width/height', () => {
    const def = renderToStaticMarkup(<Icons.add />);
    expect(def).toMatch(/class="[^"]*\bap-icon\b/);
    expect(def).toMatch(/class="[^"]*\bap-glyph\b/);
    const sized = renderToStaticMarkup(<Icons.add size={14} className='text-ink-4' />);
    expect(sized).toContain('width="14"');
    expect(sized).toContain('height="14"');
    expect(sized).not.toMatch(/\bap-icon\b/);
    expect(sized).toMatch(/class="[^"]*\bap-glyph\b[^"]*text-ink-4/);
  });

  test('stroke: non-scaling paths (token-driven); explicit strokeWidth/stroke win inline', () => {
    const html = renderToStaticMarkup(<Icons.add />);
    expect(html).toContain('vector-effect="non-scaling-stroke"');
    expect(html).toContain('stroke="currentColor"');
    expect(html).not.toContain('style=');
    expect(renderToStaticMarkup(<Icons.add strokeWidth={2} />)).toContain('style="stroke-width:2"');
    expect(renderToStaticMarkup(<Icons.add stroke={1.25} />)).toContain(
      'style="stroke-width:1.25"'
    );
  });

  test('fill: outline by default, solid for the filled dot, caller fill honoured', () => {
    expect(renderToStaticMarkup(<Icons.circle />)).toContain('fill="none"');
    expect(FILLED_GLYPHS.has('fiber_manual_record')).toBe(true);
    expect(renderToStaticMarkup(<Icons.dot />)).toContain('fill="currentColor"');
    expect(renderToStaticMarkup(<Icons.exclusive fill='currentColor' />)).toContain(
      'fill="currentColor"'
    );
  });
});
