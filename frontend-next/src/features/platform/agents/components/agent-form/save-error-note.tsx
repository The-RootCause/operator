import { Icons } from '@/components/icons';

/** The inline "why the save failed" line (§7e) — above the sticky Save bar, or above Create. */
export function SaveErrorNote({ message, onDismiss }: { message: string; onDismiss?: () => void }) {
  return (
    <div
      role='alert'
      className='bg-danger-soft text-danger-text border-danger-border flex items-start gap-2 rounded-card border px-4 py-2.5 text-body'
    >
      <Icons.alertCircle size={17} className='mt-px shrink-0' />
      <span className='min-w-0 flex-1 break-words'>{message}</span>
      {onDismiss && (
        <button
          type='button'
          onClick={onDismiss}
          aria-label='Dismiss'
          className='hover:text-ink shrink-0'
        >
          <Icons.close size={16} />
        </button>
      )}
    </div>
  );
}
