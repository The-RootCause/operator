import { describe, expect, test } from 'bun:test';
import { renderToStaticMarkup } from 'react-dom/server';
import { BrandIcon } from './brands';
import { ModelIcon } from './model-icon';

describe('ModelIcon / BrandIcon render', () => {
  test('family logos render as decorative SVG tiles', () => {
    for (const m of [
      'gpt-4o',
      'llama3.1:8b',
      'bge-m3',
      'claude-sonnet-4-5',
      'qwen2.5:3b',
      'BAAI/bge-m3'
    ]) {
      const html = renderToStaticMarkup(<ModelIcon model={m} provider='OLLAMA' />);
      expect(html).toContain('<svg');
      expect(html).toContain('aria-hidden="true"');
    }
  });

  test('no family → the serving provider logo', () => {
    const html = renderToStaticMarkup(
      <ModelIcon model='multilingual-e5-large' provider='OLLAMA' />
    );
    expect(html).toContain('<svg');
    expect(html).toContain('title="Ollama"');
  });

  test('no family, unknown provider → monogram', () => {
    expect(
      renderToStaticMarkup(<ModelIcon model='prod-chat' provider='SOMETHING_NEW' />)
    ).toContain('>SN<');
  });

  test('vendor marks and the SAML glyph', () => {
    expect(renderToStaticMarkup(<BrandIcon provider='GITLAB' />)).toContain('<svg');
    expect(renderToStaticMarkup(<BrandIcon provider='LANGFUSE' />)).toContain('<svg');
    expect(renderToStaticMarkup(<BrandIcon provider='PINECONE' />)).toContain('<svg');
    expect(renderToStaticMarkup(<BrandIcon provider='SAML' />)).toContain('<svg');
    expect(
      renderToStaticMarkup(<ModelIcon model='mxbai-embed-large' provider='OLLAMA' />)
    ).toContain('title="Mixedbread"');
  });
});
