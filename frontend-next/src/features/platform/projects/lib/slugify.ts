/**
 * Project slug suggested from its name (`QA Dup` → `qa-dup`, `Support Bot 2!` → `support-bot-2`).
 * Produces exactly what `createProjectSchema` and the backend's `ProjectService` accept:
 * lowercase ASCII letters/digits in hyphen-separated runs, no leading/trailing/double hyphens.
 */
export function slugify(name: string): string {
  return name
    .normalize('NFKD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64)
    .replace(/-+$/g, '');
}
