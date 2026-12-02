# frontend-next

The web UI of Agent Platform: Next.js 16, React 19, Tailwind v4, shadcn/ui and antd (via LobeHub
UI). It talks to the Spring Boot backend through same-origin rewrites (`next.config.ts`), so the
browser only ever sees this app's origin.

See the root [README](../README.md) for what the platform does, and [SETUP](../SETUP.md) to run
the whole stack.

## Develop

```bash
bun install
cp env.example.txt .env.local      # NEXT_PUBLIC_PLATFORM_ORIGIN / PLATFORM_INTERNAL_ORIGIN
bun run dev                        # http://localhost:23000 against a backend on :28080
```

## Scripts

| Command | What it does |
| --- | --- |
| `bun run dev` | Dev server with hot reload |
| `bun run build` / `bun run start` | Production build / serve |
| `bun run lint` | oxlint |
| `bun test src` | Unit tests |
| `npx tsc --noEmit` | Type check |
| `bun run api:sync` | Export the OpenAPI spec from the backend code (Testcontainers, no compose) into `openapi/platform.json` and regenerate the types |
| `bun run api:check` | Fail if the snapshot or generated types are out of date (CI) |
| `bun run api:check:types` | Offline: fail if the generated types don't match the checked-in snapshot |
| `bun run api:codegen` | Regenerate API types from `openapi/platform.json` only |
| `bun run icons:brands` | Regenerate the Simple Icons brand paths (`src/components/icons/brands.generated.ts`) |

## Conventions

Read [CLAUDE.md](./CLAUDE.md) before changing the UI. The essentials:
- `src/styles/theme.css` is the single source of every visual value (colors, radii, fonts,
  shadows, sizes). No hard-coded colors or radii elsewhere.
- Icons only from `@/components/icons`.
- Read the backend controller/DTO before wiring a page.

## License

MIT. Based on an MIT-licensed dashboard starter template (credited in the [root README](../README.md#license)),
whose license is kept in [LICENSE](./LICENSE).

## Credits

UI icons are [Lucide](https://lucide.dev) (`lucide-react`, ISC, © Lucide Contributors), imported
per icon in `src/components/icons/glyph-map.ts`.

Provider, model and integration logos (`src/components/icons/brands.tsx`, `model-icon.tsx`,
`provider-tile.tsx`) come from [LobeHub Icons](https://github.com/lobehub/lobe-icons) (`@lobehub/icons`,
MIT, © LobeHub) and [Simple Icons](https://simpleicons.org) (CC0-1.0), bundled as SVG components and
path data (no images, no runtime fetch). Marks neither package carries (Pinecone, Weaviate, Chroma,
Oracle, Infinispan, Arize, Phoenix, Honeycomb, Nomic, Mixedbread, Slack, Twilio, Salesforce) are path data taken from the SVGs
those vendors publish in their own GitHub organisations (`src/components/icons/brands.vendor.ts`
names each source); they are not covered by this project's MIT license. All logos and brand names are trademarks of their
respective owners and are used only to identify the integration; no endorsement is implied.
