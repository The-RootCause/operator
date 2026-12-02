'use client';

/**
 * Read-only "Skills" card on the agent page (`GET …/agents/{agentId}/skills`): the agent's resolved
 * `runtime.skills` — each skill's name, source (library / inline), a not-found state for a library
 * slug the environment doesn't have, and the tools its allowed-tools names that the agent lacks.
 * Hidden entirely when the endpoint 404s (a backend without skills). Edited on the Runtime card.
 */
import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import { Icons } from '@/components/icons';
import { Pill } from '@/components/platform/ds';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { agentSkillsQueryOptions, skillsQueryOptions } from '../api/queries';
import { isSkillsUnavailableError } from '../api/service';
import { ToolNameChip } from './skills-table';

const capitalize = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);

export function AgentSkillsCard({
  envId,
  agentId,
  envBase
}: {
  envId: string;
  agentId: string;
  /** `/orgs/…/env/<envId>` — for links to library skills */
  envBase: string;
}) {
  const query = useQuery(agentSkillsQueryOptions(envId, agentId));
  const library = useQuery(skillsQueryOptions(envId));
  if (query.isLoading || (query.error && isSkillsUnavailableError(query.error))) return null;
  if (query.error) return null;
  const skills = query.data ?? [];
  const idBySlug = new Map((library.data ?? []).map((s) => [s.slug, s.id] as const));
  const gaps = skills.filter((s) => s.missingTools.length > 0).length;
  const missing = skills.filter((s) => !s.found).length;

  return (
    <PanelCard
      title={
        <span className='inline-flex items-center gap-2 font-semibold'>
          <Icons.skills size={17} className='text-ink-4' />
          Skills
          {skills.length > 0 && (
            <span className='bg-sidebar text-ink-3 rounded-full px-1.5 text-caption font-normal'>
              {skills.length}
            </span>
          )}
        </span>
      }
      bodyClassName='flex flex-col gap-3'
    >
      {skills.length === 0 ? (
        <span className='text-ink-4 text-meta'>
          No skills. Add library or inline skills in the Runtime card.
        </span>
      ) : (
        <>
          {(gaps > 0 || missing > 0) && (
            <p className='text-warning-text flex items-start gap-1.5 text-xs leading-normal'>
              <Icons.warning size={14} className='mt-px shrink-0' />
              <span>
                {capitalize(
                  [
                    missing > 0 &&
                      `${missing === 1 ? 'a skill isn’t' : `${missing} skills aren’t`} in this environment’s library`,
                    gaps > 0 &&
                      `${gaps === 1 ? 'a skill names tools' : `${gaps} skills name tools`} this agent isn’t granted`
                  ]
                    .filter(Boolean)
                    .join('; ')
                )}
                .
              </span>
            </p>
          )}
          <ul className='flex flex-col gap-2.5'>
            {skills.map((s) => {
              const id = s.slug ? idBySlug.get(s.slug) : undefined;
              const name = s.name || s.slug || s.ref;
              return (
                <li key={`${s.source}:${s.ref}`} className='flex min-w-0 flex-col gap-1'>
                  <div className='flex min-w-0 items-center gap-2'>
                    {id ? (
                      <Link
                        href={`${envBase}/skills/${id}`}
                        className='text-ink truncate font-medium hover:underline'
                      >
                        {name}
                      </Link>
                    ) : (
                      <span className='text-ink truncate font-medium'>{name}</span>
                    )}
                    <Pill tone={s.source === 'INLINE' ? 'neutral' : 'primary'}>
                      {s.source === 'INLINE' ? 'Inline' : 'Library'}
                    </Pill>
                    {!s.found && <Pill tone='danger'>Not found</Pill>}
                  </div>
                  {s.description && (
                    <span className='text-ink-4 line-clamp-2 text-xs'>{s.description}</span>
                  )}
                  {!s.found && (
                    <span className='text-danger-text text-xs'>
                      No skill <span className='font-mono'>{s.slug ?? s.ref}</span> in this
                      environment — the agent runs without it.
                    </span>
                  )}
                  {s.missingTools.length > 0 && (
                    <span className='flex flex-wrap items-center gap-1 text-xs'>
                      <span className='text-warning-text'>Missing tools:</span>
                      {s.missingTools.map((t) => (
                        <ToolNameChip key={t} name={t} missing />
                      ))}
                    </span>
                  )}
                </li>
              );
            })}
          </ul>
        </>
      )}
    </PanelCard>
  );
}
