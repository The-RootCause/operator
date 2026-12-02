# ============================================
# Stage 1: Install dependencies
# ============================================

ARG NODE_VERSION=22-slim

FROM node:${NODE_VERSION} AS dependencies

WORKDIR /app

# Install bun to use bun.lock for dependency resolution
RUN npm install -g bun

# Copy package-related files to leverage Docker cache
COPY package.json bun.lock* ./

# Install dependencies with frozen lockfile for reproducible builds
RUN --mount=type=cache,target=/root/.bun/install/cache \
    bun install --no-save --frozen-lockfile

# ============================================
# Stage 2: Build the Next.js application
# ============================================

FROM node:${NODE_VERSION} AS builder

WORKDIR /app

COPY --from=dependencies /app/node_modules ./node_modules
COPY . .

ENV NODE_ENV=production
ENV NEXT_TELEMETRY_DISABLED=1

# next.config.ts's rewrites() (proxies client-side /api/v1, /bff, /oauth2, /login/oauth2, /logout,
# /v3/api-docs, /swagger-ui calls to the real backend, avoiding a cross-origin-port CORS problem —
# see src/lib/platform-api/config.ts) is evaluated when the Next.js server boots, but a
# *standalone*-output build (BUILD_STANDALONE below) bakes that evaluation into the build itself
# rather than re-reading env vars at container runtime — e.g. setting
# PLATFORM_INTERNAL_ORIGIN only in docker-compose.yml's runtime `environment:` was too late, the
# proxy target had already resolved to this ARG's default at build time, `getaddrinfo ENOTFOUND`
# against a hostname not resolvable inside the Docker network. Must be passed as a build ARG too,
# not just a runtime env var — see compose.yml's `build.args`.
ARG PLATFORM_INTERNAL_ORIGIN=http://backend:8080
ENV PLATFORM_INTERNAL_ORIGIN=$PLATFORM_INTERNAL_ORIGIN

ARG NEXT_PUBLIC_PLATFORM_ORIGIN=http://localhost:23000
ENV NEXT_PUBLIC_PLATFORM_ORIGIN=$NEXT_PUBLIC_PLATFORM_ORIGIN
ARG NEXT_PUBLIC_TRACES_URL_TEMPLATE=
ENV NEXT_PUBLIC_TRACES_URL_TEMPLATE=$NEXT_PUBLIC_TRACES_URL_TEMPLATE

ENV BUILD_STANDALONE=true

RUN npm run build

# ============================================
# Stage 3: Production runner
# ============================================

FROM node:${NODE_VERSION} AS runner

WORKDIR /app

ENV NODE_ENV=production
ENV PORT=3000
ENV HOSTNAME="0.0.0.0"
ENV NEXT_TELEMETRY_DISABLED=1

# Copy public assets
COPY --from=builder --chown=node:node /app/public ./public

# Create .next dir with correct permissions for prerender cache
RUN mkdir .next && chown node:node .next

# Copy standalone output and static files
COPY --from=builder --chown=node:node /app/.next/standalone ./
COPY --from=builder --chown=node:node /app/.next/static ./.next/static

# Run as non-root user
USER node

EXPOSE 3000

CMD ["node", "server.js"]
