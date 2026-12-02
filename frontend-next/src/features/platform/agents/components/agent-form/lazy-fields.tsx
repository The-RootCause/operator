'use client';

import dynamic from 'next/dynamic';
import { Skeleton } from 'antd';

// `ssr: false` dynamic imports, not static ones: merely importing either of these
// at module scope crashes this whole page's SSR with `RangeError: Maximum call stack size
// exceeded` (a Next.js dev-mode on-demand-compilation artifact, but keeping these genuinely heavy
// client-only libraries out of the SSR module graph is correct regardless). `ChatWindow` pulls in
// `@lobehub/ui/chat`'s `ChatItem`; `VariableAutocompleteTextareaField` pulls in CodeMirror 6 — its
// sibling `@codemirror/*` imports are static, so importing ANYTHING from that module evaluates them
// on the server; dynamic-importing the whole module is what keeps CodeMirror out of the SSR pass.
export const ChatWindow = dynamic(
  () => import('@/features/chat/components/ChatWindow').then((m) => m.ChatWindow),
  {
    ssr: false,
    loading: () => <Skeleton active paragraph={{ rows: 6 }} />
  }
);
export const VariableAutocompleteTextareaField = dynamic(
  () =>
    import('@/components/forms/fields/variable-autocomplete/variable-autocomplete-fields').then(
      (m) => m.VariableAutocompleteTextareaField
    ),
  { ssr: false, loading: () => <Skeleton active paragraph={{ rows: 4 }} /> }
);
