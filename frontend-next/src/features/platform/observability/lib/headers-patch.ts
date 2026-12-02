/**
 * One header row in the destination form. `existing` rows came back from the server (value unknown,
 * name fixed); new rows are typed by the user.
 * - existing + `keep`    → not sent (the server keeps it)
 * - existing + `replace` → sent with the new value (a blank value means "keep", not "remove")
 * - existing + `remove`  → sent as `''` (the server removes it)
 * - new                  → sent when both name and value are filled in
 */
export interface HeaderRow {
  key: string;
  name: string;
  value: string;
  existing: boolean;
  action: 'keep' | 'replace' | 'remove';
}

/**
 * The `headers` map for a create/update body, or `undefined` when nothing changed (so the server
 * keeps every current header). Existing header names that aren't in `rows` at all are kept too
 * (not mentioned). A new row that reuses an existing header's name replaces it.
 */
export function buildHeadersPatch(existingNames: readonly string[], rows: readonly HeaderRow[]): Record<string, string> | undefined {
  const existing = new Set(existingNames);
  const patch: Record<string, string> = {};
  for (const row of rows) {
    const name = row.name.trim();
    if (!name) continue;
    if (row.existing && existing.has(name)) {
      if (row.action === 'remove') patch[name] = '';
      else if (row.action === 'replace' && row.value !== '') patch[name] = row.value;
      continue;
    }
    if (row.value !== '') patch[name] = row.value;
  }
  return Object.keys(patch).length ? patch : undefined;
}
