# Environment declarations in git

Three environment-level files live at the root of an environment's branch (or in a gitless
environment's virtual repository) next to the per-entity definitions. They are definition types
on the same registry as agents and tools (`DefinitionKinds.STATE_VARIABLES`, `VARIABLES`,
`PROJECT`), so sync, fork, merge, diff and the merge view handle them like any other definition.

| File | Declares | Postgres rows it drives |
|---|---|---|
| `state/variables.yaml` | state variable declarations (`{{state.*}}`): key, type, description, default | `state_variable_declarations` |
| `variables.yaml` | the environment variable **schema** (`{{vars.*}}`): key, type, secret flag, description | `environment_variables` (keys, flags, type, description) |
| `project.yaml` | `main_agent: <slug>` — the environment's main agent | `environments.main_agent_id` |

```yaml
# state/variables.yaml
variables:
  order_id:
    type: STRING            # STRING | NUMBER | BOOLEAN | OBJECT | ARRAY
    description: The order being discussed
  tier:
    type: STRING
    default: silver         # present = declared default (a null default is a real value)
```

```yaml
# variables.yaml — never values
variables:
  ORDERS_API_URL:
    type: string            # string | number | boolean | json (a hint; values are text)
    secret: false
    description: Base URL of the orders API
  ORDERS_API_TOKEN:
    type: string
    secret: true
```

```yaml
# project.yaml
main_agent: oracle
```

## Values stay in Postgres

`variables.yaml` carries no values. A value (and a secret's AES-GCM ciphertext) is stored per
environment in `environment_variables` only. A key the file declares but the environment has no
value for is listed with `needsValue: true` (UI tag "needs value") until someone sets one — the
same state a secret is in right after a fork, which never copies secret values. Flipping a key's
`secret` flag in the file re-encodes the stored value; removing a key from the file removes the
variable and its value.

## Sync semantics

- **An absent file is "not declared"**: environments without these files keep their database
  state, and deleting a file from the branch does not wipe anything (the registry reports no stored
  paths for these types).
- **A present file is the whole declaration**: a sync makes the rows match it exactly (keys added,
  updated, removed). An empty `variables: {}` declares nothing.
- `project.yaml` is applied after every agent of the same sync; a `main_agent` slug that names no
  agent of the environment is skipped (logged) and the current main agent stays. It is written when an
  environment gets its main agent at creation (git and gitless, best effort) and on every main-agent
  change through the API.

## Edits go through the git change path

The variables, state-variables and main-agent endpoints render the whole file from the rows they
are about to write and propose it like any definition edit (`DeclarationChangeService`):

- open environment → a commit, then the rows change;
- protected environment → a pull request; nothing changes yet, the response is `202` with
  `pendingPrUrl` (the merge sync applies it);
- gitless project → a commit to its virtual repository (see [gitless.md](./gitless.md)), then the rows change.

A value-only update of a variable never touches git.

## Fork and merge

A fork carries the files with the rest of the branch (git) or the virtual repository (gitless), so
the declarations travel with every merge; values are copied by the fork (plain values only) and
never merged.
