/**
 * Pure logic for the function editor: `FunctionDefinition` (the wire / `function.yaml` shape, see
 * `docs/functions.md`) ⇄ the editor's form model, step factories, step-target extraction and the
 * client-side structural checks shown before the server's `POST …/functions/validate` answers.
 *
 * The form model differs from the definition only where editing needs it: the `params` map becomes
 * ordered rows, templated maps (`set_state.values`, `call_tool.args`, `webhook.headers`) become
 * key/value rows, and free-JSON fields (`webhook.body`, `end.output`, `llm.output.schema`) become
 * text. Unknown keys are carried through untouched (`extra`) so a hand-written YAML field the editor
 * doesn't know about survives a round trip.
 */

export * from './constants';
export * from './form';
export * from './values';
export * from './conversion';
export * from './targets';
export * from './validation';
export * from './schema-fields';
export * from './run-params';
