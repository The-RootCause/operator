'use client';

import * as React from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { parseAsString, parseAsStringEnum, useQueryStates } from 'nuqs';
import { sessionUserQueryOptions } from '@/features/platform/api-keys/api/queries';
import { Dropdown, Input, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { Eyebrow } from '@/components/platform/ds';
import { MEDIA, useMatchesMedia } from '@/hooks/use-matches-media';
import { cn } from '@/lib/utils';
import { auditLogQueryOptions } from '../api/queries';
import type { AuditActorType, AuditLogEntry } from '@/types/platform';
import { AuditDetail } from './audit-detail';
import { EnvChip, useEnvironmentIndex } from './audit-log-env';
import {
  ACTOR_LABEL,
  ACTOR_TYPES,
  actorName,
  canonicalEvent,
  changedFields,
  dayLabel,
  describe,
  ENTITY_NOUN,
  entityFilterLabel,
  envIdOf,
  exportCsv,
  FETCH_LIMIT,
  FILTER_BTN,
  FILTER_BTN_ACTIVE,
  glyphOf,
  matches,
  RANGE_KEYS,
  RANGES,
  type RangeKey,
  sentence,
  TONE_ICON,
  TONE_TILE,
  toneOf
} from './audit-log-lib';

/**
 * Org audit log: filter row (search · actor type · entity type · range) + CSV
 * export, a day-grouped event list (Today / Yesterday / date), and a sticky detail panel on the
 * right for the selected event — who/when/where/commit/event, then a field-level diff of `before` →
 * `after` (only changed top-level fields; unchanged ones listed as hidden) with a "Full JSON" toggle.
 *
 * Data: `GET /orgs/{orgId}/audit-log` with the actor/entity/range filters applied server-side
 * (`AuditLogQueryService.Filter`, before the limit), so "Last 30 days" isn't just a slice of the
 * newest 200 rows. Search is client-side over exactly what's displayed (the sentence, the canonical
 * event name, the environment), so "api key" or "revoked" match what the user reads. Every filter
 * lives in the URL (`q`, `actor`, `entity`, `range`, `event`), so a reload or a shared link keeps it.
 *
 * Wording: `action` is free text on the backend in two conventions (`UPDATE` + `WebhookSubscription`
 * vs. `tool.change.committed`). `canonicalEvent` maps both onto one `entity.verb` shape (shown in
 * the detail and exported to CSV next to the raw value), `ENTITY_NOUN` gives each entity type a
 * readable noun, and `entityLabel`/`actorLabel` come from the backend's read-time resolution (agent
 * name, tool/KB slug) before falling back to the snapshot's `name`/`slug` and finally a short id.
 *
 * Gaps vs. the design: no "All environments" filter (org-level events can't be placed), no revert
 * endpoint ("Revert change" omitted), no "Open agent" link. Users are shown by email (the entry has
 * no display name) — except the signed-in user, shown by name.
 */

export function AuditLogTable({
  orgId,
  title,
  description
}: {
  orgId: string;
  title: React.ReactNode;
  description: React.ReactNode;
}) {
  const isDocked = useMatchesMedia(MEDIA.lg);
  const [params, setParams] = useQueryStates({
    q: parseAsString.withDefault(''),
    actor: parseAsStringEnum<AuditActorType>(ACTOR_TYPES),
    entity: parseAsString,
    range: parseAsStringEnum<RangeKey>([...RANGE_KEYS]).withDefault('7d'),
    // Selected event id; absent = the newest event opens by default, `none` = panel closed.
    event: parseAsString
  });
  const { data: me } = useQuery(sessionUserQueryOptions());
  const envIndex = useEnvironmentIndex(orgId);
  // Fixed at mount so the `since` filter (and therefore the query key) is stable across renders.
  const [now] = React.useState(() => Date.now());

  const rangeMs = RANGES.find((r) => r.key === params.range)!.ms;
  const since = Number.isFinite(rangeMs) ? new Date(now - rangeMs).toISOString() : undefined;
  const { data: entries, isFetching } = useQuery({
    ...auditLogQueryOptions(orgId, {
      limit: FETCH_LIMIT,
      actorType: params.actor ?? undefined,
      entityType: params.entity ?? undefined,
      since
    }),
    placeholderData: keepPreviousData
  });

  // Known types first, plus any type seen in the data, de-duplicated case-insensitively and sorted
  // by what the menu shows — not by raw key (which split lowerCamel and PascalCase into two runs).
  const entityTypes = React.useMemo(() => {
    const byKey = new Map<string, string>();
    for (const t of Object.keys(ENTITY_NOUN)) byKey.set(t, t);
    for (const e of entries ?? []) {
      const k = e.entityType.toLowerCase();
      if (!byKey.has(k) || byKey.get(k) === k) byKey.set(k, e.entityType);
    }
    return [...byKey.values()].toSorted((a, b) =>
      entityFilterLabel(a).localeCompare(entityFilterLabel(b))
    );
  }, [entries]);

  const q = params.q.trim().toLowerCase();
  const filtered = (entries ?? []).filter((e) => {
    if (!q) return true;
    const env = envIndex.get(envIdOf(e) ?? '');
    return matches(
      [
        sentence(e, me),
        e.actorEmail ?? '',
        canonicalEvent(e),
        e.action,
        e.entityType,
        e.entityId ?? '',
        env ? `${env.projectName} ${env.name}` : ''
      ].join(' '),
      q
    );
  });

  const groups: { day: string; items: AuditLogEntry[] }[] = [];
  for (const e of filtered) {
    const day = dayLabel(e.occurredAt);
    const g = groups.at(-1);
    if (g && g.day === day) g.items.push(e);
    else groups.push({ day, items: [e] });
  }

  // The first event is pre-selected only while the detail panel is a docked column (≥ lg); below
  // that it's a slide-over, which shouldn't open by itself.
  const effectiveId =
    params.event === 'none'
      ? null
      : params.event != null
        ? Number(params.event)
        : isDocked
          ? (filtered[0]?.id ?? null)
          : null;
  const selected = (entries ?? []).find((e) => e.id === effectiveId) ?? null;
  const hasFilters =
    q !== '' || params.actor != null || params.entity != null || params.range !== 'all';
  const select = (id: number | null) => void setParams({ event: id == null ? 'none' : String(id) });

  // The three filter menus share ONE open state, so at most one popup exists at a time. Left
  // uncontrolled, each antd Dropdown kept its own state: picking from Actor and pressing Escape
  // could leave Actor's popup alive while Range opened, and Range then showed Actor's items too.
  // `destroyOnHidden` also unmounts a closed menu instead of keeping it hidden in the DOM.
  const [openMenu, setOpenMenu] = React.useState<'actor' | 'entity' | 'range' | null>(null);
  const menuProps = (name: 'actor' | 'entity' | 'range') => ({
    trigger: ['click' as const],
    destroyOnHidden: true,
    open: openMenu === name,
    onOpenChange: (open: boolean) => setOpenMenu((cur) => (open ? name : cur === name ? null : cur))
  });
  React.useEffect(() => {
    if (!openMenu) return;
    const onKey = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') setOpenMenu(null);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [openMenu]);

  return (
    <div className='-mx-4 -mt-6 -mb-8 flex min-h-0 flex-1 md:-mx-8 md:-mt-7'>
      <div className='flex min-w-0 flex-1 flex-col gap-4 px-4 pt-6 pb-8 md:px-8 md:pt-7'>
        <div className='flex flex-wrap items-end justify-between gap-x-4 gap-y-3'>
          <div className='flex min-w-0 flex-col gap-2'>
            <h2 className='text-ink text-3xl leading-none font-semibold tracking-tight'>{title}</h2>
            <div className='text-ink-3 text-body'>{description}</div>
          </div>
          <button
            type='button'
            className={cn(
              FILTER_BTN,
              'border-border-strong text-ink shrink-0 font-medium disabled:opacity-50'
            )}
            disabled={filtered.length === 0}
            onClick={() => exportCsv(filtered, me, envIndex)}
          >
            <Icons.download size={17} />
            Export CSV
          </button>
        </div>

        <div className='flex flex-wrap items-center gap-2 text-body'>
          <Input
            allowClear
            prefix={<Icons.search size={17} className='text-ink-5' />}
            placeholder='Search events'
            value={params.q}
            onChange={(e) => void setParams({ q: e.target.value || null, event: null })}
            className='h-[34px] w-[260px] rounded-button'
          />
          <Dropdown
            {...menuProps('actor')}
            menu={{
              selectable: true,
              selectedKeys: [params.actor ?? 'ALL'],
              onClick: ({ key }) => {
                setOpenMenu(null);
                void setParams({
                  actor: key === 'ALL' ? null : (key as AuditActorType),
                  event: null
                });
              },
              items: [
                { key: 'ALL', label: 'Anyone' },
                ...ACTOR_TYPES.map((v) => ({ key: v, label: ACTOR_LABEL[v] }))
              ]
            }}
          >
            <button type='button' className={params.actor ? FILTER_BTN_ACTIVE : FILTER_BTN}>
              <Icons.user size={17} />
              {params.actor ? ACTOR_LABEL[params.actor] : 'Anyone'}
            </button>
          </Dropdown>
          {params.entity == null ? (
            <Dropdown
              {...menuProps('entity')}
              menu={{
                onClick: ({ key }) => {
                  setOpenMenu(null);
                  void setParams({ entity: key, event: null });
                },
                items: entityTypes.map((t) => ({ key: t, label: entityFilterLabel(t) }))
              }}
            >
              <button type='button' className={FILTER_BTN}>
                <Icons.agents size={17} />
                All entities
              </button>
            </Dropdown>
          ) : (
            <button
              type='button'
              onClick={() => void setParams({ entity: null, event: null })}
              className={FILTER_BTN_ACTIVE}
              aria-label={`Clear ${entityFilterLabel(params.entity)} filter`}
            >
              <Icons.agents size={17} />
              {entityFilterLabel(params.entity)}
              <Icons.close size={15} />
            </button>
          )}
          <Dropdown
            {...menuProps('range')}
            menu={{
              selectable: true,
              selectedKeys: [params.range],
              onClick: ({ key }) => {
                setOpenMenu(null);
                void setParams({ range: key as RangeKey, event: null });
              },
              items: RANGES.map((r) => ({ key: r.key, label: r.label }))
            }}
          >
            <button type='button' className={FILTER_BTN}>
              <Icons.calendar size={17} />
              {RANGES.find((r) => r.key === params.range)!.label}
            </button>
          </Dropdown>
          {hasFilters && (params.q || params.actor || params.entity) && (
            <button
              type='button'
              onClick={() => void setParams({ q: null, actor: null, entity: null, event: null })}
              className='text-ink-3 hover:text-ink text-meta font-medium'
            >
              Clear filters
            </button>
          )}
          {entries && (
            <span className='text-ink-4 ml-auto text-meta'>
              {isFetching
                ? 'Loading…'
                : `${filtered.length} event${filtered.length === 1 ? '' : 's'}`}
              {entries.length >= FETCH_LIMIT ? ` · newest ${FETCH_LIMIT} shown` : ''}
            </span>
          )}
        </div>

        <div className='bg-card border-border overflow-hidden rounded-card border'>
          {!entries ? (
            <div className='px-5 py-6'>
              <Skeleton active paragraph={{ rows: 6 }} />
            </div>
          ) : groups.length === 0 ? (
            <div className='flex flex-col items-center gap-1.5 px-5 py-12 text-center'>
              <div className='text-ink text-sm font-medium'>
                {hasFilters ? 'No events match your filters' : 'No audit events yet'}
              </div>
              <div className='text-ink-4 text-body'>
                {hasFilters
                  ? 'Try a different search, a wider time range, or clear a filter.'
                  : 'Every change across this organization will show up here.'}
              </div>
            </div>
          ) : (
            groups.map((g) => (
              // A day-grouped event feed: each day is a labelled list, each event a list item holding
              // its open-details button (was bare buttons in divs, no structure for screen readers).
              <div key={g.day} role='group' aria-label={g.day}>
                <Eyebrow className='bg-surface-subtle border-surface-sunken border-b px-5 py-2'>
                  {g.day}
                </Eyebrow>
                <div role='list'>
                  {g.items.map((e) => {
                    const tone = toneOf(e);
                    const Icon = Icons[glyphOf(e) ?? TONE_ICON[tone] ?? 'edit'];
                    const d = describe(e);
                    const isSelected = e.id === effectiveId;
                    const fields = changedFields(e);
                    const env = envIndex.get(envIdOf(e) ?? '');
                    return (
                      <div key={e.id} role='listitem'>
                        <button
                          type='button'
                          aria-pressed={isSelected}
                          onClick={() => select(isSelected ? null : e.id)}
                          className={cn(
                            'border-surface-sunken relative flex w-full items-center gap-3 border-b px-5 py-3 text-left text-body transition-colors [div:last-child>&]:border-b-0',
                            isSelected
                              ? 'bg-primary-softer before:bg-primary before:absolute before:inset-y-0 before:left-0 before:w-[3px]'
                              : 'hover:bg-surface-subtle'
                          )}
                        >
                          <span
                            className={cn(
                              'inline-flex size-[30px] shrink-0 items-center justify-center rounded-input',
                              TONE_TILE[tone]
                            )}
                          >
                            <Icon size={17} />
                          </span>
                          <div className='text-ink min-w-0 flex-1 truncate'>
                            <span className='font-semibold'>{actorName(e, me)}</span> {d.verb}{' '}
                            {d.noun} {d.label && <span className='font-semibold'>{d.label}</span>}
                            {fields.length === 1 ? (
                              <span className='text-ink-4'> · {fields[0]}</span>
                            ) : null}
                          </div>
                          {env ? <EnvChip env={env} /> : null}
                          <span className='text-ink-5 w-[60px] shrink-0 text-right text-xs'>
                            {new Date(e.occurredAt).toLocaleTimeString(undefined, {
                              hour: 'numeric',
                              minute: '2-digit'
                            })}
                          </span>
                        </button>
                      </div>
                    );
                  })}
                </div>
              </div>
            ))
          )}
        </div>
      </div>

      {selected && (
        <AuditDetail
          key={selected.id}
          entry={selected}
          me={me}
          env={envIndex.get(envIdOf(selected) ?? '') ?? null}
          onClose={() => select(null)}
        />
      )}
    </div>
  );
}
