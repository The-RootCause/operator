'use client';

import * as React from 'react';

const FIELD_SELECTOR = [
  'input:not([type=hidden]):not([disabled]):not([readonly])',
  'textarea:not([disabled]):not([readonly])',
  'select:not([disabled])',
  '[role=combobox]:not([aria-disabled=true])',
  '[contenteditable=true]'
].join(', ');

/**
 * antd's `Modal` (rc-dialog) moves focus to the first focusable element when it opens — which is
 * its header's Close button, so every form dialog ("Add variable", "Add API key", Chat…) opened with
 * focus on Close instead of the first field. antd 6 has no option for the initial focus
 * target, so this fixes it once for every modal: the first time focus lands on a dialog's Close
 * button, it's moved to that dialog's first form field instead, if it has one. Dialogs without a
 * field (confirmations) keep antd's behaviour, and focus moved to Close later (Tab/Shift+Tab) is
 * left alone. A field with its own `autoFocus` already wins, because antd never focuses Close then.
 */
export function useModalInitialFocus() {
  React.useEffect(() => {
    const handled = new WeakSet<Element>();
    const onFocusIn = (event: FocusEvent) => {
      const target = event.target;
      if (!(target instanceof HTMLElement) || !target.closest('.ant-modal-close')) return;
      const modal = target.closest('.ant-modal');
      if (!modal || handled.has(modal)) return;
      handled.add(modal);
      const field = modal.querySelector<HTMLElement>(`.ant-modal-body :is(${FIELD_SELECTOR})`);
      if (field) requestAnimationFrame(() => field.focus());
    };
    document.addEventListener('focusin', onFocusIn, true);
    return () => document.removeEventListener('focusin', onFocusIn, true);
  }, []);
}
