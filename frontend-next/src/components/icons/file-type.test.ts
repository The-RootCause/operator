import { describe, expect, test } from 'bun:test';
import { BRAND_KEYS, hasBrandLogo } from './brands';
import { builtinToolGlyph, fileKind } from './file-type';
import { toolBrand } from './type-icons';

describe('fileKind', () => {
  const cases: Array<[string | null, string | null, string]> = [
    ['handbook.pdf', null, 'PDF'],
    ['Policy.DOCX', null, 'WORD'],
    ['prices.xlsx', null, 'EXCEL'],
    ['deck.pptx', null, 'POWERPOINT'],
    ['docs/handbook.md', null, 'MARKDOWN'],
    ['data.csv', null, 'CSV'],
    ['events.jsonl', null, 'JSON'],
    ['config.yml', null, 'YAML'],
    ['index.html', null, 'HTML'],
    ['notes.txt', null, 'TEXT'],
    ['photo.JPG', null, 'IMAGE'],
    ['archive.tar.gz', null, 'ARCHIVE'],
    ['https://example.com/files/report.pdf?dl=1', null, 'PDF'],
    [null, 'application/pdf', 'PDF'],
    ['blob', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', 'WORD'],
    [null, 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', 'EXCEL'],
    [
      null,
      'application/vnd.openxmlformats-officedocument.presentationml.presentation',
      'POWERPOINT'
    ],
    [null, 'text/markdown; charset=utf-8', 'MARKDOWN'],
    [null, 'text/csv', 'CSV'],
    [null, 'application/json', 'JSON'],
    [null, 'text/html', 'HTML'],
    [null, 'text/plain', 'TEXT'],
    [null, 'image/png', 'IMAGE'],
    [null, 'audio/mpeg', 'AUDIO'],
    [null, 'video/mp4', 'VIDEO'],
    ['.env', null, 'OTHER'],
    ['README', null, 'OTHER'],
    [null, null, 'OTHER']
  ];
  for (const [name, mime, kind] of cases) {
    test(`${name ?? '-'} / ${mime ?? '-'} → ${kind}`, () =>
      expect(fileKind(name, mime)).toBe(kind as never));
  }
});

describe('builtinToolGlyph', () => {
  test('platform built-ins', () => {
    expect(builtinToolGlyph('request_human_handoff')).toBe('support_agent');
    expect(builtinToolGlyph('return_to_caller')).toBe('undo');
    expect(builtinToolGlyph('delegate_to_billing_agent')).toBe('fork_right');
    expect(builtinToolGlyph('transfer_to_sales')).toBe('fork_right');
    expect(builtinToolGlyph('lookup_order')).toBeNull();
    expect(builtinToolGlyph(null)).toBeNull();
  });
});

describe('toolBrand', () => {
  test('service by URL, else the kind mark', () => {
    expect(toolBrand('HTTP', { url: 'https://api.stripe.com/v1/charges' })).toBe('STRIPE');
    expect(toolBrand('HTTP', { url: 'https://example.com/x' })).toBeNull();
    expect(toolBrand('HTTP')).toBeNull();
    expect(toolBrand('MCP_SERVER', { url: 'https://mcp.notion.com/mcp' })).toBe('NOTION');
    expect(toolBrand('MCP_SERVER', { url: 'https://mcp.example.com' })).toBe('MCP');
    expect(toolBrand('JAVASCRIPT')).toBe('JAVASCRIPT');
    expect(toolBrand('JAVA_BEAN')).toBe('JAVA');
    expect(toolBrand('LANGCHAIN4J_BUILTIN')).toBeNull();
  });

  test('type marks render real logos', () => {
    for (const k of [
      'MCP',
      'JAVASCRIPT',
      'JAVA',
      'SOCKET_IO',
      'FILE_MARKDOWN',
      'FILE_JSON',
      'FILE_YAML',
      'FILE_HTML'
    ]) {
      expect(BRAND_KEYS).toContain(k);
      expect(hasBrandLogo(k)).toBe(true);
    }
  });
});
