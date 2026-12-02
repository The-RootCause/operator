"use client";

/** Step 3 — Round-trip test. */

import { Icon } from "@/components/icons";
import {
  Card,
  SectionEyebrow,
  StatusBadge,
  StepHeading,
  WizardCallout,
} from "@/components/platform/connection-wizard/primitives";
import { cn } from "@/lib/utils";
import * as React from "react";
import type {
  VectorTestProblem,
  VectorTestResult,
  VectorTestStep,
} from "../../types";

export function TestStep({
  result,
  running,
  retrying,
  error,
  notice,
  environments,
  skipped,
  onRetry,
  onRunAgain,
}: {
  result: VectorTestResult | null;
  running: boolean;
  /** Env id currently being retried. */
  retrying: string | null;
  error: string | null;
  /** Server said the test is stale (409 test_required). */
  notice: string | null;
  /** Matrix columns: the test response's environments when present, else the project's. */
  environments: { id: string; name: string }[];
  skipped: string[];
  onRetry: (envId: string) => void;
  onRunAgain: () => void;
}) {
  const problems = result
    ? result.problems.filter((p) => !skipped.includes(p.environmentId))
    : [];
  const badge = running ? (
    <StatusBadge tone="neutral">Running…</StatusBadge>
  ) : result ? (
    problems.length > 0 ? (
      <StatusBadge tone="danger">
        {problems.length} check{problems.length === 1 ? "" : "s"} failed
      </StatusBadge>
    ) : (
      <StatusBadge tone="success">All checks passed</StatusBadge>
    )
  ) : null;

  return (
    // this step's main panel gap is 20px (shell: 22px)
    <div className="flex flex-col gap-5 pt-px">
      <StepHeading
        title="Round-trip test"
        description="We write three sample passages to every environment, search them, then delete them."
        aside={badge}
      />
      {notice && (
        <WizardCallout
          tone="warning"
          title="Run the test again"
          action={<RunAgain onClick={onRunAgain} disabled={running} />}
        >
          {notice}
        </WizardCallout>
      )}
      {error && (
        <WizardCallout
          tone="danger"
          title="The test couldn’t run"
          action={<RunAgain onClick={onRunAgain} disabled={running} />}
        >
          {error}
        </WizardCallout>
      )}
      {running && !result && (
        <div className="text-body text-ink-4 flex items-center gap-2">
          <Icon name="progress_activity" size={17} className="animate-spin" />
          Writing, searching and cleaning up in every environment…
        </div>
      )}
      {result && (
        <>
          <StepMatrix
            steps={result.steps}
            environments={environments}
            skipped={skipped}
            retrying={retrying}
          />
          {problems.map((p) => (
            <ProblemCallout
              key={p.environmentId}
              problem={p}
              retrying={retrying === p.environmentId}
              onRetry={() => onRetry(p.environmentId)}
            />
          ))}
          {result.sampleSearch && result.sampleSearch.results.length > 0 && (
            <div className="flex flex-col gap-2">
              <SectionEyebrow>
                Search result on {result.sampleSearch.environmentName} · “
                {result.sampleSearch.query.toLowerCase()}”
              </SectionEyebrow>
              <div className="bg-card border-border text-body overflow-hidden rounded-tile border">
                {result.sampleSearch.results.map((r, i) => (
                  <div
                    key={i}
                    className={cn(
                      "flex items-center gap-3 px-4 py-[11px]",
                      i > 0 && "border-surface-sunken border-t",
                      r.expected ? "bg-primary-softer" : "text-ink-3",
                    )}
                  >
                    {/* design rgb(30,158,95) — closest token success */}
                    {r.expected ? (
                      <Icon
                        name="check_circle"
                        size={17}
                        className="text-success shrink-0"
                      />
                    ) : (
                      <span className="w-[17px] shrink-0" />
                    )}
                    <div className="min-w-0 flex-1 truncate">{r.text}</div>
                    <span
                      className={cn(
                        "font-mono text-xs",
                        r.expected ? "text-ink-2" : "text-ink-3",
                      )}
                    >
                      {r.score.toFixed(2)}
                    </span>
                  </div>
                ))}
              </div>
            </div>
          )}
        </>
      )}
    </div>
  );
}

function RunAgain({
  onClick,
  disabled,
}: {
  onClick: () => void;
  disabled?: boolean;
}) {
  return (
    <button
      type="button"
      onClick={onClick}
      disabled={disabled}
      className="bg-card border-border-strong hover:bg-hover-wash text-body flex h-[34px] shrink-0 items-center gap-1.5 rounded-button border px-3 font-medium whitespace-nowrap transition-colors disabled:opacity-50"
    >
      <Icon name="replay" size={16} />
      Run again
    </button>
  );
}

/** Env column width: 110px, wider for long names (design: 150px for `feature-refunds`). */
function envCol(name: string) {
  return `${Math.max(110, name.length * 7 + 45)}px`;
}

function StepLabel({ step }: { step: VectorTestStep }) {
  const m =
    step.key === "FILTER" ? step.label.match(/^Filter by (.+=.+)$/) : null;
  if (!m) return <>{step.label}</>;
  return (
    <>
      Filter by <span className="font-mono text-xs">{m[1]}</span>
    </>
  );
}

function StepMatrix({
  steps,
  environments,
  skipped,
  retrying,
}: {
  steps: VectorTestStep[];
  environments: { id: string; name: string }[];
  skipped: string[];
  retrying: string | null;
}) {
  const envs = environments.filter((e) => steps.some((s) => s.results[e.id]));
  // Many environments: the matrix scrolls sideways inside its card, # and Step columns pinned.
  const cols = `44px minmax(180px,1fr) ${envs.map((e) => envCol(e.name)).join(" ")}`;
  const td =
    "border-surface-sunken flex items-center self-stretch border-t p-3";
  const pin0 = "sticky left-0 z-[1] bg-card";
  const pin1 = "sticky left-[44px] z-[1] bg-card";
  return (
    <Card>
      <div className="overflow-x-auto overscroll-x-contain">
        <div
          className="text-body grid w-max min-w-full items-center"
          style={{ gridTemplateColumns: cols }}
        >
          <div className="bg-surface-subtle sticky left-0 z-[1] self-stretch" />
          <div className="bg-surface-subtle text-ink-5 text-caption tracking-eyebrow sticky left-[44px] z-[1] flex h-[35px] items-center px-3 font-medium uppercase">
            Step
          </div>
          {envs.map((e) => (
            <div
              key={e.id}
              className="bg-surface-subtle text-ink-2 text-label flex h-[35px] items-center truncate px-3 font-mono"
            >
              {e.name}
            </div>
          ))}
          {steps.map((s, i) => (
            <React.Fragment key={s.key}>
              <div
                className={cn(
                  td,
                  pin0,
                  "text-ink-5 py-3 pr-0 pl-4 font-mono text-xs",
                )}
              >
                {i + 1}
              </div>
              <div className={cn(td, pin1, "min-w-0")}>
                <span className="truncate">
                  <StepLabel step={s} />
                </span>
              </div>
              {envs.map((e) => {
                const r = s.results[e.id];
                const skip = skipped.includes(e.id);
                if (retrying === e.id)
                  return (
                    <div
                      key={e.id}
                      className={cn(td, "text-ink-5 font-mono text-xs")}
                    >
                      …
                    </div>
                  );
                if (skip || !r || r.status === "SKIPPED")
                  return (
                    <div
                      key={e.id}
                      className={cn(td, "text-ink-6 font-mono text-xs")}
                    >
                      skipped
                    </div>
                  );
                if (r.status === "FAILED")
                  return (
                    // design rgb(252,244,242) — half-strength danger-soft
                    <div
                      key={e.id}
                      className={cn(
                        td,
                        "text-destructive bg-danger-soft/50 self-stretch font-mono text-xs",
                      )}
                    >
                      ✕ {r.code ?? "failed"}
                    </div>
                  );
                return (
                  // design rgb(30,123,79) — closest token success-text
                  <div
                    key={e.id}
                    className={cn(td, "text-success-text font-mono text-xs")}
                  >
                    ✓{r.latencyMs != null ? ` ${r.latencyMs} ms` : ""}
                  </div>
                );
              })}
            </React.Fragment>
          ))}
        </div>
      </div>
    </Card>
  );
}

/** Split `…create support-help-center__staging yourself…` so collection names render mono. */
function DetailText({ text }: { text: string }) {
  const parts = text.split(/([\w.-]+__[\w.-]*\w)/g);
  return (
    <>
      {parts.map((p, i) =>
        i % 2 === 1 ? (
          <span key={i} className="font-mono text-xs">
            {p}
          </span>
        ) : (
          <React.Fragment key={i}>{p}</React.Fragment>
        ),
      )}
    </>
  );
}

function ProblemCallout({
  problem,
  retrying,
  onRetry,
}: {
  problem: VectorTestProblem;
  retrying: boolean;
  onRetry: () => void;
}) {
  return (
    <div className="bg-danger-soft text-danger-text text-body flex items-start gap-3 rounded-tile px-4 py-3.5 leading-normal">
      <Icon name="error" size={19} className="shrink-0" />
      <div className="flex min-w-0 flex-1 flex-col gap-1">
        <div className="font-semibold">{problem.title}</div>
        <div>
          <DetailText text={problem.detail} />
        </div>
      </div>
      <button
        type="button"
        onClick={onRetry}
        disabled={retrying}
        className="bg-card border-danger-border hover:bg-danger-soft flex h-[34px] shrink-0 items-center gap-1.5 rounded-button border px-3 font-medium whitespace-nowrap transition-colors disabled:opacity-60"
      >
        <Icon
          name={retrying ? "progress_activity" : "replay"}
          size={16}
          className={cn(retrying && "animate-spin")}
        />
        Retry {problem.envName}
      </button>
    </div>
  );
}
