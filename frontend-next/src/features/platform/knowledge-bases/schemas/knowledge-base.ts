import { z } from 'zod';

// The Settings modal only edits the environment's one knowledge base (creating it is the explicit
// empty-state action, see `components/knowledge-bases-view.tsx`) — no `name` field, since there's
// nothing for a name to disambiguate between. Just the two settings fields the
// Settings modal edits.
export const knowledgeBaseFormSchema = z.object({
  // '' means "no embedding model configured yet" (backend accepts a blank/absent ref).
  embeddingModelConfigId: z.string(),
  chunkingConfigText: z.string().refine((value) => {
    try {
      const parsed = JSON.parse(value);
      return typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed);
    } catch {
      return false;
    }
  }, 'Must be a valid JSON object')
});

export type KnowledgeBaseFormValues = z.infer<typeof knowledgeBaseFormSchema>;
