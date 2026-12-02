# Skills

A **skill** is a packet of instructions an agent loads only when it needs it: a refund procedure, a
tone guide, the steps for a rare request. Until then the model sees just the skill's name and
description, so a long procedure costs no prompt tokens on turns that don't need it. Skills are
opt-in per agent (`runtime.skills`); an agent without them behaves exactly as before.

## Library: `skills/<slug>/` in the environment

A skill lives in the environment's repository (or, gitless, in the platform with the same fork /
merge model as every other definition):

```
skills/refund-policy/SKILL.md
skills/refund-policy/references/windows.md     # optional, any number of *.md files
```

`SKILL.md` is YAML frontmatter followed by markdown:

```markdown
---
id: 5b0f…            # stable identity (written by the platform; derived from the slug when absent)
name: Refund policy
description: How to answer refund questions. Use when the caller asks for money back.
allowed-tools: lookup-order issue-refund     # tool slugs, space- or comma-separated, or a YAML list
license: internal                            # any other key is kept as written
---
# Refunds

1. Look up the order with lookup-order.
2. …
```

- The **slug** is the folder name, used by agents to reference the skill and by the model to load it.
  It can't be changed (create a new skill instead).
- Parsing and writing are **lossless**: every frontmatter key and the body (byte for byte) survive a
  round trip; references are separate files.
- The `skills` table is only the runtime index (V12_4). A push or a resync re-reads the folder
  (a change to a reference re-syncs its skill); deleting `SKILL.md` removes the skill.
- Edits through the platform write `SKILL.md` and its references in **one** commit — or one pull
  request on a protected branch, in which case the served skill stays as it is until the merge syncs.
- Forks copy skills; gitless merges merge them field by field, with references merged per file.

## Using skills in an agent: `runtime.skills`

```yaml
runtime:
  skills: [refund-policy, {name: tone, description: Voice and tone rules., content: "Be brief…"}]
  # or, to offer a skill's allowed tools only after it is loaded:
  skills: {items: [refund-policy], scopeTools: true}
```

An item is a library slug (resolved in the agent's environment) or an inline skill. At most 20 per
agent. Saving an agent whose `runtime.skills` names a slug that isn't in the library is a 400 with
`field: runtime.skills[i]` (`runtime.skills.items[i]` for the object form). Only a runtime block sent
with the save is checked, so a skill deleted from the library *later* keeps the agent saveable: the
agent's skills card shows it as "not found", and at runtime it is skipped with a warning log and the
span attribute `platform.skills.missing` (string array) on the turn's span.

At runtime (LangChain4j's `langchain4j-skills` skills tool mode, `AgentSkills`):

- the system prompt lists the available skills (name + description) after the agent's own prompt;
- the model loads one with `activate_skill` (its instructions come back as the tool result) and reads
  a reference with `read_skill_resource`;
- a loaded skill stays loaded for the rest of the conversation: chat memory keeps only text, so the
  activation is recorded (`conversation_loaded_skills`) and the skill's instructions are re-attached
  to the system prompt on later turns;
- with `scopeTools: true`, a granted tool named in an unloaded skill's `allowed-tools` is offered only
  after that skill is loaded (it becomes the skill's own tool).

**Skill text is never templated.** The skills block is appended after the agent's prompt has been
rendered, so `{{x}}` inside a skill (common in prompt-writing guidance) reaches the model verbatim
instead of being resolved — or blanked — as a variable.

**Tool gaps.** A skill's `allowed-tools` names tools; an agent that references the skill but isn't
granted one of them gets a tool-gap notice (skill editor and agent page). It is a warning, not an
error: the skill still loads.

## API

All under `/api/v1/environments/{envId}`:

| Method | Path | |
|---|---|---|
| GET | `/skills` | list (`SkillSummary`) |
| GET | `/skills/{skillId}` | detail: body, extra frontmatter, references |
| POST | `/skills` | create `{slug, name, description, body, allowedTools?, frontmatter?, references?: [{name, content}]}` — 201 / 202 (pull request) |
| PUT | `/skills/{skillId}/changes` | change (same body + `baseCommitSha`; an omitted `allowedTools`, `frontmatter` or `references` keeps the stored one, `[]`/`{}` clears it) — 200 / 202 / 409 `STALE_BASE` |
| DELETE | `/skills/{skillId}` | 200 / 202 / 409 |
| POST | `/skills/validate` | `{document: "<SKILL.md>"}` or the fields → `{valid, errors: [{path, message}], skill}` |
| GET | `/skills/{skillId}/tool-gaps` | agents referencing the skill that lack its tools |
| GET | `/agents/{agentId}/skills` | the agent's resolved `runtime.skills` |

An invalid skill on create/change is a 400 `{errorCode: "INVALID_SKILL", errors: [{path, message}]}`.
Every write is audited (`skill.change.committed`, `skill.change.proposed_pr`, `skill.deleted`, …).

## Library version

`dev.langchain4j:langchain4j-skills:1.20.0-beta30` comes from the LangChain4j BOM 1.20.0 the backend
pins; its only LangChain4j dependency is `langchain4j` 1.20.0 (checked against the published POM and
the jar's API), so no core upgrade was needed.
