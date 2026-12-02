import type { ReactNode } from 'react';
import { Icons } from '@/components/icons';
import type { AgentFormValues } from '../../schemas/agent';

/** Starting points for a new agent — only ever prefill the instructions textarea. */
export const AGENT_TEMPLATES: {
  key: string;
  title: string;
  description: string;
  icon: ReactNode;
  instructions: string;
}[] = [
  {
    key: 'blank',
    title: 'Blank',
    description: 'Write the instructions yourself.',
    icon: <Icons.page size={22} />,
    instructions: ''
  },
  {
    key: 'specialist',
    title: 'Support specialist',
    description: 'Answers one topic and uses tools.',
    icon: <Icons.chatbot size={22} />,
    instructions:
      'You are a support specialist for one topic. Answer the user directly and concisely.\nUse your tools to look up real data before answering — never guess.\nIf the request is outside your topic, say so and hand back.'
  },
  {
    key: 'router',
    title: 'Router',
    description: 'Routes requests to subagents.',
    icon: <Icons.route size={22} />,
    instructions:
      'You are a router. Work out what the user needs, then delegate to the subagent best suited to it.\nOnly answer directly when no subagent fits.\nKeep your own replies short and friendly.'
  }
];

export const FIELD_LABELS: Record<keyof AgentFormValues, string> = {
  name: 'Name',
  description: 'Description',
  instructionsText: 'Instructions',
  modelConfigId: 'Model'
};

export function fieldErrors(errors: unknown[]): string[] {
  return errors
    .map((e) => (typeof e === 'string' ? e : (e as { message?: string } | undefined)?.message))
    .filter((m): m is string => !!m);
}
