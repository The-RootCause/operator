// Structured-output field builder (flat object schemas only).

export type SchemaFieldType = 'string' | 'number' | 'integer' | 'boolean';
export const SCHEMA_FIELD_TYPES: SchemaFieldType[] = ['string', 'number', 'integer', 'boolean'];

export interface SchemaFieldRow {
  name: string;
  type: SchemaFieldType;
  required: boolean;
  description: string;
}

/** Rows for a flat `{type: object, properties: {x: {type: primitive}}}` schema, else `null`. */
export function schemaToFieldRows(text: string): SchemaFieldRow[] | null {
  let schema: unknown;
  try {
    schema = JSON.parse(text);
  } catch {
    return null;
  }
  if (!schema || typeof schema !== 'object' || Array.isArray(schema)) return null;
  const s = schema as { type?: unknown; properties?: unknown; required?: unknown };
  if (s.type !== 'object') return null;
  const props = (s.properties ?? {}) as Record<string, unknown>;
  if (typeof props !== 'object' || Array.isArray(props)) return null;
  const required = Array.isArray(s.required) ? (s.required as unknown[]).map(String) : [];
  const rows: SchemaFieldRow[] = [];
  for (const [name, def] of Object.entries(props)) {
    if (!def || typeof def !== 'object') return null;
    const d = def as Record<string, unknown>;
    const extraKeys = Object.keys(d).filter((k) => k !== 'type' && k !== 'description');
    if (extraKeys.length || !SCHEMA_FIELD_TYPES.includes(d.type as SchemaFieldType)) return null;
    rows.push({
      name,
      type: d.type as SchemaFieldType,
      required: required.includes(name),
      description: typeof d.description === 'string' ? d.description : ''
    });
  }
  return rows;
}

export function fieldRowsToSchemaText(rows: SchemaFieldRow[]): string {
  const properties: Record<string, Record<string, unknown>> = {};
  for (const r of rows) {
    const prop: Record<string, unknown> = { type: r.type };
    if (r.description.trim()) prop.description = r.description.trim();
    properties[r.name] = prop;
  }
  const schema = {
    type: 'object',
    required: rows.filter((r) => r.required && r.name).map((r) => r.name),
    properties
  };
  return JSON.stringify(schema, null, 2);
}
