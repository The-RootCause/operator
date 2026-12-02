import { toast } from 'sonner';
import type { SkillChangeResult } from '../../api/service';

export const MAX_IMPORT_BYTES = 1024 * 1024;

/** Toast for a change-proposal result: PR opened vs. committed/saved. */
export function announceChange(result: SkillChangeResult | undefined, done: string) {
  if (result?.pendingPrUrl || result?.prNumber) {
    const url = result.pendingPrUrl;
    toast.success(
      result.prNumber ? `Pull request #${result.prNumber} opened` : 'Pull request opened',
      {
        action: url
          ? { label: 'Open', onClick: () => window.open(url, '_blank', 'noopener') }
          : undefined
      }
    );
  } else {
    toast.success(done);
  }
}

export function readFileText(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.addEventListener('load', () =>
      resolve(typeof reader.result === 'string' ? reader.result : '')
    );
    reader.addEventListener('error', () =>
      reject(reader.error ?? new Error('Could not read the file'))
    );
    reader.readAsText(file);
  });
}
