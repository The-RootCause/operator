export function IssueList({ items }: { items: string[] | undefined }) {
  if (!items || items.length === 0) return null;
  return (
    <ul className='text-danger-text flex flex-col gap-0.5 text-caption'>
      {items.map((m) => (
        <li key={m}>{m}</li>
      ))}
    </ul>
  );
}
