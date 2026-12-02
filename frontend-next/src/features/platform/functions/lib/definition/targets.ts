// Outgoing step references of a step.
import type { StepForm } from './form';

export interface StepTarget {
  /** Field path relative to the step, e.g. `next`, `then`, `cases[1].next`. */
  field: string;
  target: string;
}

/** Every outgoing step reference of a step (only non-empty ones). */
export function stepTargets(step: StepForm): StepTarget[] {
  const out: StepTarget[] = [];
  const add = (field: string, target: string) =>
    target.trim() && out.push({ field, target: target.trim() });
  switch (step.type) {
    case 'if':
      add('then', step.thenTarget);
      add('else', step.elseTarget);
      break;
    case 'switch':
      step.cases.forEach((c, i) => add(`cases[${i}].next`, c.next));
      add('default', step.default);
      break;
    case 'end':
      break;
    default:
      add('next', step.next);
  }
  return out;
}
