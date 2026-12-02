/**
 * The read-only `system.*` namespace — mirror of the backend's
 * `com.platform.domain.SystemVariables` (see docs/system-variables.md). Values are computed by the
 * platform for every message, tool call and function run from the conversation clock (wall clock,
 * or the replay clock pin set at creation); they are never stored in conversation state.
 */
export interface SystemVariableInfo {
  /** Name inside the namespace, e.g. `vf_now` → `{{system.vf_now}}`. */
  name: string;
  description: string;
  example: string;
}

export const SYSTEM_VARIABLES: SystemVariableInfo[] = [
  {
    name: 'vf_now',
    description: 'Current time, ISO-8601 with the offset of vf_timezone',
    example: '2030-01-02T04:04:05+01:00'
  },
  { name: 'vf_now_utc', description: 'Current time in UTC', example: '2030-01-02T03:04:05Z' },
  { name: 'vf_date', description: 'Local date (yyyy-MM-dd)', example: '2030-01-02' },
  { name: 'vf_time', description: 'Local time (HH:mm, 24 h)', example: '04:04' },
  { name: 'vf_weekday', description: 'Local weekday name (English)', example: 'Wednesday' },
  {
    name: 'vf_timezone',
    description: 'IANA time zone (state "timezone" or the platform default)',
    example: 'Europe/Paris'
  },
  { name: 'vf_epoch_ms', description: 'Epoch milliseconds (number)', example: '1893553445000' },
  { name: 'conversation_id', description: 'Conversation (transcript) id', example: '…' },
  { name: 'environment_id', description: 'Environment id', example: '…' },
  {
    name: 'turn',
    description: 'Number of the AI turn in progress (0 before the first)',
    example: '3'
  },
  {
    name: 'locale',
    description: 'User locale when known (state "locale"), else null',
    example: 'fr-FR'
  },
  {
    name: 'clock_pinned',
    description: 'True when the conversation runs on a replay clock pin',
    example: 'false'
  }
];

export const SYSTEM_VARIABLE_NAMES = SYSTEM_VARIABLES.map((v) => v.name);

/** The handful of `system.*` paths offered as quick-insert chips (e.g. in the Functions editor). */
export const SYSTEM_VARIABLE_CHIPS = [
  'system.vf_now',
  'system.vf_date',
  'system.vf_time',
  'system.vf_timezone',
  'system.turn'
];

import type { ConversationSystemVariables } from '@/types/platform';

export type { ConversationSystemVariables };

/** One-line, human description of the conversation clock (shown on the System variables card). */
export function describeClock(clock: ConversationSystemVariables['clock']): string {
  switch (clock.mode) {
    case 'frozen':
      return clock.override
        ? `Frozen at ${clock.override} (replay pin)`
        : 'Frozen at creation time (replay pin)';
    case 'advancing':
      return `Replay pin: started at ${clock.override ?? 'creation'}, advancing with wall time`;
    default:
      return 'Wall clock';
  }
}

/** Display text for one value (null → `null`, objects as JSON). */
export function formatSystemValue(value: unknown): string {
  if (value === null || value === undefined) return 'null';
  if (typeof value === 'string') return value;
  return JSON.stringify(value);
}
