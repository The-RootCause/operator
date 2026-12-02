'use client';

import * as React from 'react';

/**
 * Sideways-scroll affordance: tracks whether a horizontally scrolling element hides content on
 * either side, so a fade + hint can say so (a bare overflow-x scrollbar is invisible on macOS
 * until you scroll). Attach `ref` and `onScroll` to the scroll container.
 */
export function useHorizontalOverflow<T extends HTMLElement>() {
  const ref = React.useRef<T>(null);
  const [overflow, setOverflow] = React.useState({ left: false, right: false });
  const onScroll = React.useCallback(() => {
    const el = ref.current;
    if (!el) return;
    const next = {
      left: el.scrollLeft > 1,
      right: el.scrollLeft + el.clientWidth < el.scrollWidth - 1
    };
    setOverflow((prev) => (prev.left === next.left && prev.right === next.right ? prev : next));
  }, []);
  React.useEffect(() => {
    const el = ref.current;
    if (!el) return;
    onScroll();
    const ro = new ResizeObserver(onScroll);
    ro.observe(el);
    if (el.firstElementChild) ro.observe(el.firstElementChild);
    return () => ro.disconnect();
  }, [onScroll]);
  return { ref, onScroll, overflow };
}
