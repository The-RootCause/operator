import { z } from 'zod';

// Agent editor form schema.
// `modelConfigId` may be '' (no model of its own): the backend gives a new agent the project's
// default chat model and runs a model-less agent (e.g. an Oracle created before any model existed)
// on that default, so the form must not demand a pick (SETUP.md "Connect a real LLM").
export const agentFormSchema = z.object({
  name: z.string().min(1, 'Name is required'),
  description: z.string().optional(),
  instructionsText: z.string().min(1, 'Instructions are required'),
  modelConfigId: z.string()
});

export type AgentFormValues = z.infer<typeof agentFormSchema>;
