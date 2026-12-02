/**
 * Populates a TanStack Form instance's fields from freshly-loaded server data, via one
 * `setFieldValue` call per key instead of a blanket `form.reset(newValues)`.
 *
 * `form.reset(newValues)` looks like the obvious call to make from inside a `useEffect` that fires
 * once an edit target's data has loaded (or changes), and it does correctly update
 * `form.state.values` synchronously — but the REACTIVE store every `useStore(form.store, ...)`/
 * `form.Subscribe`/`form.AppField` in this codebase actually subscribes to does not reliably
 * re-render off the back of it. Every field silently keeps showing its stale/default value after
 * loading an existing entity, until the user manually touches it. This is a confirmed, recurring
 * bug class here — independently hit and fixed the same way in the tool editor
 * (`features/platform/tools/components/tool-editor/use-tool-editor-form.ts`) before this helper existed, then
 * found again in the model-config editor and several drawer forms. Setting each top-level key
 * through `setFieldValue` does trigger the reactive store correctly, so that's the real fix; this
 * helper just avoids re-typing the same `Object.keys(...).forEach(...)` loop at every call site.
 *
 * Only use this for the "hydrate an edit form from loaded data" case. A `form.reset()` call with no
 * arguments (or resetting back to a static empty/default object after a successful *create*) is a
 * different, unaffected use of `reset()` — leave those alone.
 */
export function populateFormFromEntity<TValues extends Record<string, unknown>>(
  // `useAppForm`'s return type is a deeply generic `createFormHook` instance that can't be named
  // generically outside the component that called the hook — every such instance has
  // `setFieldValue`, so a narrow structural type is enough here.
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  form: { setFieldValue: (name: any, value: any) => void },
  values: TValues
): void {
  (Object.keys(values) as Array<keyof TValues>).forEach((key) => {
    form.setFieldValue(key as string, values[key]);
  });
}
