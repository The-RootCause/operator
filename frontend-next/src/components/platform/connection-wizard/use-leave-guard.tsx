'use client';

/**
 * Unsaved-changes guard for the full-page connection wizards. While `dirty`:
 *  - reload / tab close → the browser's native "Leave site?" prompt (`beforeunload`);
 *  - any in-app link click (sidebar, breadcrumb, topbar) → a confirm dialog, then navigates;
 *  - the browser's Back button → the same dialog (see "Back" below);
 *  - the wizard's own Cancel / back arrow → `confirmLeave(href)` (same dialog).
 *
 * Render the returned `holder` exactly once inside the wizard. It is the context holder of the
 * guard's antd `Modal.useModal()` instance, which the wizard should also use for its own dialogs
 * (`modal.confirm(...)` for Delete): two `useModal` holders side by side both render with the key
 * `modal-holder`, which React reports as duplicate children.
 *
 * **Back.** The App Router can't cancel a history pop, so the guard parks a sentinel entry on top
 * of the wizard's own entry once the draft turns dirty (same URL, same Next history state). Back
 * then only pops the sentinel: the page stays, the dialog opens, and the sentinel is re-armed.
 * "Leave" steps back past the wizard's entry for real. A pop of the sentinel while nothing is dirty
 * (e.g. right after a save) just continues back, so Back never needs two presses.
 */

import { Modal } from 'antd';
import { useRouter } from 'next/navigation';
import * as React from 'react';

const SENTINEL = '__connectionWizardLeaveGuard';

export function useLeaveGuard(dirty: boolean, what = 'This connection') {
  const router = useRouter();
  const [modal, holder] = Modal.useModal();
  const dirtyRef = React.useRef(dirty);
  React.useEffect(() => {
    dirtyRef.current = dirty;
  }, [dirty]);
  const openRef = React.useRef(false);
  /** A sentinel history entry is currently on top of the wizard's entry. */
  const armedRef = React.useRef(false);

  const ask = React.useCallback(
    (onLeave: () => void) => {
      if (!dirtyRef.current) return onLeave();
      if (openRef.current) return;
      openRef.current = true;
      modal.confirm({
        title: 'Leave without saving?',
        content: `${what} isn’t saved yet. Your choices in this wizard will be lost.`,
        okText: 'Leave',
        okButtonProps: { danger: true },
        cancelText: 'Keep editing',
        width: 420,
        onOk: () => {
          dirtyRef.current = false;
          onLeave();
        },
        afterClose: () => {
          openRef.current = false;
        }
      });
    },
    [modal, what]
  );

  // Arm the Back-button sentinel once there is something to lose.
  React.useEffect(() => {
    if (!dirty || armedRef.current) return;
    const state = window.history.state as Record<string, unknown> | null;
    window.history.pushState({ ...state, [SENTINEL]: true }, '', window.location.href);
    armedRef.current = true;
  }, [dirty]);

  React.useEffect(() => {
    const onPopState = () => {
      if (!armedRef.current) return;
      // The pop consumed the sentinel: we're on the wizard's own entry now.
      armedRef.current = false;
      if (!dirtyRef.current) {
        window.history.back();
        return;
      }
      const state = window.history.state as Record<string, unknown> | null;
      window.history.pushState({ ...state, [SENTINEL]: true }, '', window.location.href);
      armedRef.current = true;
      ask(() => {
        // Past the sentinel and the wizard's own entry, to wherever Back was going.
        armedRef.current = false;
        window.history.go(-2);
      });
    };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, [ask]);

  React.useEffect(() => {
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      if (!dirtyRef.current) return;
      e.preventDefault();
      e.returnValue = '';
    };
    const onClick = (e: MouseEvent) => {
      if (!dirtyRef.current || e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      const a = (e.target as Element | null)?.closest?.('a[href]') as HTMLAnchorElement | null;
      if (!a || a.target === '_blank' || a.hasAttribute('download')) return;
      const url = new URL(a.href, window.location.href);
      if (url.origin !== window.location.origin) return;
      if (url.pathname === window.location.pathname && url.search === window.location.search) return;
      e.preventDefault();
      e.stopPropagation();
      ask(() => router.push(url.pathname + url.search + url.hash));
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    document.addEventListener('click', onClick, true);
    return () => {
      window.removeEventListener('beforeunload', onBeforeUnload);
      document.removeEventListener('click', onClick, true);
    };
  }, [ask, router]);

  const confirmLeave = React.useCallback((href: string) => ask(() => router.push(href)), [ask, router]);
  /** Call right before navigating away after a successful save. */
  const release = React.useCallback(() => {
    dirtyRef.current = false;
  }, []);

  return { holder, modal, confirmLeave, release };
}
