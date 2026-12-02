/**
 * Pure matchers from a URL / host / key name to a third-party *brand key* that `BrandIcon` renders
 * (`./brands.tsx`). Used for HTTP and MCP tools, webhook targets, function `webhook` steps, KB URL
 * sources, PR links and secret names. Never fetches anything (no favicons).
 *
 * - `serviceFromUrl('https://api.stripe.com/v1/charges')` → `'STRIPE'`
 * - `serviceFromName('STRIPE_SECRET_KEY')` → `'STRIPE'`
 *
 * Unit-tested in `service-brand.test.ts`; every key returned here must exist in `BRAND_KEYS`
 * (enforced by `brands.test.ts`).
 */

interface HostRule {
  brand: string;
  /** Matched against the lower-cased host (exact or as a dot-suffix). */
  hosts: readonly string[];
  /** Alternative host pattern (regional hosts: `bedrock-runtime.<region>.amazonaws.com`). */
  hostRe?: RegExp;
  /** Optional extra test on the path (`/wiki` → Confluence on atlassian.net). */
  path?: RegExp;
}

/** Ordered: the first matching rule wins (specific hosts / paths before broad ones). */
const HOST_RULES: readonly HostRule[] = [
  // Google products before the generic Google rule
  {
    brand: 'FIREBASE',
    hosts: [
      'firebaseio.com',
      'firebaseapp.com',
      'firebase.google.com',
      'firestore.googleapis.com',
      'firebasestorage.googleapis.com',
      'fcm.googleapis.com'
    ]
  },
  { brand: 'GOOGLE_SHEETS', hosts: ['sheets.googleapis.com'] },
  { brand: 'GOOGLE_DOCS', hosts: ['docs.googleapis.com'] },
  { brand: 'GMAIL', hosts: ['gmail.googleapis.com', 'mail.google.com'] },
  { brand: 'GOOGLE_CALENDAR', hosts: ['calendar.google.com'] },
  { brand: 'GOOGLE_DRIVE', hosts: ['drive.google.com'] },
  { brand: 'GOOGLE_SHEETS', hosts: ['docs.google.com'], path: /^\/spreadsheets/ },
  { brand: 'GOOGLE_DOCS', hosts: ['docs.google.com'], path: /^\/document/ },
  { brand: 'GOOGLE_CALENDAR', hosts: ['googleapis.com'], path: /^\/calendar\// },
  { brand: 'GOOGLE_DRIVE', hosts: ['googleapis.com'], path: /^\/(upload\/)?drive\// },
  { brand: 'GMAIL', hosts: ['googleapis.com'], path: /^\/gmail\// },
  { brand: 'YOUTUBE', hosts: ['youtube.com', 'youtu.be'] },
  { brand: 'YOUTUBE', hosts: ['googleapis.com'], path: /^\/youtube\// },
  { brand: 'GOOGLE_AI_GEMINI', hosts: ['generativelanguage.googleapis.com'] },
  { brand: 'VERTEX_AI', hosts: ['aiplatform.googleapis.com'] },
  { brand: 'GOOGLE', hosts: ['googleapis.com', 'google.com', 'googleusercontent.com'] },
  // Atlassian
  { brand: 'CONFLUENCE', hosts: ['atlassian.net'], path: /^\/wiki/ },
  { brand: 'JIRA', hosts: ['atlassian.net', 'jira.com'] },
  { brand: 'TRELLO', hosts: ['trello.com'] },
  { brand: 'BITBUCKET', hosts: ['bitbucket.org'] },
  { brand: 'ATLASSIAN', hosts: ['atlassian.com'] },
  // Git hosts
  { brand: 'GITHUB', hosts: ['github.com', 'githubusercontent.com', 'github.io'] },
  { brand: 'GITLAB', hosts: ['gitlab.com', 'gitlab.io'] },
  { brand: 'GITEA', hosts: ['gitea.com', 'gitea.io'] },
  // Microsoft / AWS / Cloudflare
  { brand: 'AZURE_OPENAI', hosts: ['openai.azure.com'] },
  {
    brand: 'MICROSOFT',
    hosts: [
      'graph.microsoft.com',
      'microsoft.com',
      'microsoftonline.com',
      'office.com',
      'office365.com',
      'outlook.com',
      'live.com',
      'sharepoint.com',
      'azure.com',
      'windows.net'
    ]
  },
  {
    brand: 'BEDROCK',
    hosts: [],
    hostRe: /^bedrock(-runtime|-agent-runtime)?\.[a-z0-9-]+\.amazonaws\.com$/
  },
  { brand: 'AWS', hosts: ['amazonaws.com', 'aws.amazon.com', 'awsapps.com'] },
  { brand: 'CLOUDFLARE', hosts: ['cloudflare.com', 'workers.dev', 'pages.dev'] },
  // Payments / commerce
  { brand: 'STRIPE', hosts: ['stripe.com'] },
  { brand: 'PAYPAL', hosts: ['paypal.com'] },
  { brand: 'SQUARE', hosts: ['squareup.com', 'squareupsandbox.com'] },
  { brand: 'SHOPIFY', hosts: ['shopify.com', 'myshopify.com'] },
  { brand: 'QUICKBOOKS', hosts: ['intuit.com'] },
  { brand: 'XERO', hosts: ['xero.com'] },
  // CRM / support / messaging
  { brand: 'SALESFORCE', hosts: ['salesforce.com', 'force.com'] },
  { brand: 'HUBSPOT', hosts: ['hubspot.com', 'hubapi.com'] },
  { brand: 'ZENDESK', hosts: ['zendesk.com'] },
  { brand: 'INTERCOM', hosts: ['intercom.io', 'intercom.com'] },
  { brand: 'HELPSCOUT', hosts: ['helpscout.net', 'helpscout.com'] },
  { brand: 'SLACK', hosts: ['slack.com'] },
  { brand: 'DISCORD', hosts: ['discord.com', 'discordapp.com'] },
  { brand: 'TELEGRAM', hosts: ['telegram.org'] },
  { brand: 'WHATSAPP', hosts: ['whatsapp.com', 'whatsapp.net'] },
  { brand: 'TWILIO', hosts: ['twilio.com'] },
  { brand: 'MAILCHIMP', hosts: ['mailchimp.com', 'list-manage.com'] },
  { brand: 'MAILGUN', hosts: ['mailgun.net', 'mailgun.org'] },
  { brand: 'BREVO', hosts: ['brevo.com', 'sendinblue.com'] },
  { brand: 'RESEND', hosts: ['resend.com'] },
  { brand: 'ZOOM', hosts: ['zoom.us'] },
  { brand: 'CALENDLY', hosts: ['calendly.com'] },
  // Productivity / files
  { brand: 'NOTION', hosts: ['notion.so', 'notion.com', 'notion.site'] },
  { brand: 'LINEAR', hosts: ['linear.app'] },
  { brand: 'ASANA', hosts: ['asana.com'] },
  { brand: 'CLICKUP', hosts: ['clickup.com'] },
  { brand: 'AIRTABLE', hosts: ['airtable.com'] },
  { brand: 'TYPEFORM', hosts: ['typeform.com'] },
  { brand: 'DROPBOX', hosts: ['dropbox.com', 'dropboxapi.com'] },
  { brand: 'BOX', hosts: ['box.com'] },
  { brand: 'FIGMA', hosts: ['figma.com'] },
  // Dev / ops / data
  { brand: 'SENTRY', hosts: ['sentry.io'] },
  { brand: 'PAGERDUTY', hosts: ['pagerduty.com'] },
  { brand: 'DATADOG', hosts: ['datadoghq.com', 'datadoghq.eu', 'ddog-gov.com'] },
  { brand: 'VERCEL', hosts: ['vercel.com', 'vercel.app'] },
  { brand: 'NETLIFY', hosts: ['netlify.com', 'netlify.app'] },
  { brand: 'SUPABASE', hosts: ['supabase.co', 'supabase.com'] },
  { brand: 'POSTMAN', hosts: ['postman.com', 'getpostman.com'] },
  { brand: 'ZAPIER', hosts: ['zapier.com'] },
  { brand: 'MAKE', hosts: ['make.com', 'integromat.com'] },
  { brand: 'N8N', hosts: ['n8n.io', 'n8n.cloud'] },
  { brand: 'MIXPANEL', hosts: ['mixpanel.com'] },
  { brand: 'POSTHOG', hosts: ['posthog.com'] },
  { brand: 'ALGOLIA', hosts: ['algolia.net', 'algolia.com', 'algolianet.com'] },
  { brand: 'ELASTICSEARCH', hosts: ['elastic.co', 'es.io', 'elastic-cloud.com'] },
  { brand: 'MONGODB_ATLAS', hosts: ['mongodb.net', 'mongodb.com'] },
  { brand: 'PINECONE', hosts: ['pinecone.io'] },
  { brand: 'QDRANT', hosts: ['qdrant.io', 'qdrant.tech'] },
  { brand: 'WEAVIATE', hosts: ['weaviate.network', 'weaviate.cloud', 'weaviate.io'] },
  { brand: 'BRAINTRUST', hosts: ['braintrust.dev'] },
  { brand: 'LANGFUSE', hosts: ['langfuse.com'] },
  { brand: 'HONEYCOMB', hosts: ['honeycomb.io'] },
  { brand: 'ARIZE', hosts: ['arize.com'] },
  // AI providers
  { brand: 'OPENAI', hosts: ['openai.com'] },
  { brand: 'ANTHROPIC', hosts: ['anthropic.com'] },
  { brand: 'COHERE', hosts: ['cohere.ai', 'cohere.com'] },
  { brand: 'MISTRAL_AI', hosts: ['mistral.ai'] },
  { brand: 'GROQ', hosts: ['groq.com'] },
  { brand: 'DEEPSEEK', hosts: ['deepseek.com'] },
  { brand: 'TOGETHER', hosts: ['together.xyz', 'together.ai'] },
  { brand: 'OPENROUTER', hosts: ['openrouter.ai'] },
  { brand: 'FIREWORKS', hosts: ['fireworks.ai'] },
  { brand: 'HUGGING_FACE', hosts: ['huggingface.co', 'hf.co'] },
  { brand: 'JINA', hosts: ['jina.ai'] },
  { brand: 'VOYAGE', hosts: ['voyageai.com'] },
  // Social / media / reference
  { brand: 'X', hosts: ['x.com', 'twitter.com', 'twimg.com'] },
  { brand: 'FACEBOOK', hosts: ['facebook.com', 'fb.com'] },
  { brand: 'INSTAGRAM', hosts: ['instagram.com'] },
  { brand: 'REDDIT', hosts: ['reddit.com', 'redd.it'] },
  { brand: 'SPOTIFY', hosts: ['spotify.com'] },
  { brand: 'WIKIPEDIA', hosts: ['wikipedia.org', 'wikimedia.org'] }
];

/** Host (lower-case, no port) + path of a URL-ish string, or null. Template hosts (`{{base}}`) → null. */
export function parseHost(input: string | null | undefined): { host: string; path: string } | null {
  if (!input) return null;
  const s = input.trim();
  const m =
    /^(?:[a-z][a-z0-9+.-]*:)?\/\/([^/?#\s]+)([^?#\s]*)/i.exec(s) ??
    /^([a-z0-9.-]+\.[a-z]{2,})(\/[^?#\s]*)?$/i.exec(s);
  if (!m) return null;
  const host = m[1]
    .replace(/^[^@]*@/, '')
    .replace(/:\d+$/, '')
    .toLowerCase();
  if (!/^[a-z0-9.-]+$/.test(host)) return null;
  return { host, path: m[2] ?? '' };
}

function hostMatches(host: string, h: string) {
  return host === h || host.endsWith(`.${h}`);
}

/** The brand key of the service a URL points at, or `null`. */
export function serviceFromUrl(url: string | null | undefined): string | null {
  const parsed = parseHost(url);
  if (!parsed) return null;
  for (const rule of HOST_RULES) {
    if (!rule.hosts.some((h) => hostMatches(parsed.host, h)) && !rule.hostRe?.test(parsed.host))
      continue;
    if (rule.path && !rule.path.test(parsed.path)) continue;
    return rule.brand;
  }
  return null;
}

/**
 * Name tokens → brand, for secret / variable keys (`OPENAI_API_KEY`, `stripe-secret`,
 * `secrets.GITHUB_TOKEN`). Only whole tokens match, so `MAKE_TIMEOUT` doesn't become Make.
 */
const NAME_TOKENS: Record<string, string> = {
  OPENAI: 'OPENAI',
  ANTHROPIC: 'ANTHROPIC',
  CLAUDE: 'ANTHROPIC',
  AZURE: 'MICROSOFT',
  AWS: 'AWS',
  BEDROCK: 'BEDROCK',
  GEMINI: 'GOOGLE_AI_GEMINI',
  GCP: 'GOOGLE',
  GOOGLE: 'GOOGLE',
  VERTEX: 'VERTEX_AI',
  MISTRAL: 'MISTRAL_AI',
  COHERE: 'COHERE',
  GROQ: 'GROQ',
  DEEPSEEK: 'DEEPSEEK',
  TOGETHER: 'TOGETHER',
  OPENROUTER: 'OPENROUTER',
  FIREWORKS: 'FIREWORKS',
  HF: 'HUGGING_FACE',
  HUGGINGFACE: 'HUGGING_FACE',
  JINA: 'JINA',
  VOYAGE: 'VOYAGE',
  WATSONX: 'WATSONX',
  OLLAMA: 'OLLAMA',
  PINECONE: 'PINECONE',
  QDRANT: 'QDRANT',
  WEAVIATE: 'WEAVIATE',
  STRIPE: 'STRIPE',
  SLACK: 'SLACK',
  GITHUB: 'GITHUB',
  GH: 'GITHUB',
  GITLAB: 'GITLAB',
  GITEA: 'GITEA',
  NOTION: 'NOTION',
  JIRA: 'JIRA',
  CONFLUENCE: 'CONFLUENCE',
  ATLASSIAN: 'ATLASSIAN',
  LINEAR: 'LINEAR',
  SALESFORCE: 'SALESFORCE',
  SFDC: 'SALESFORCE',
  HUBSPOT: 'HUBSPOT',
  ZENDESK: 'ZENDESK',
  INTERCOM: 'INTERCOM',
  SHOPIFY: 'SHOPIFY',
  TWILIO: 'TWILIO',
  AIRTABLE: 'AIRTABLE',
  ASANA: 'ASANA',
  TRELLO: 'TRELLO',
  DISCORD: 'DISCORD',
  TELEGRAM: 'TELEGRAM',
  WHATSAPP: 'WHATSAPP',
  MAILCHIMP: 'MAILCHIMP',
  MAILGUN: 'MAILGUN',
  BREVO: 'BREVO',
  RESEND: 'RESEND',
  PAYPAL: 'PAYPAL',
  CALENDLY: 'CALENDLY',
  ZOOM: 'ZOOM',
  DROPBOX: 'DROPBOX',
  FIGMA: 'FIGMA',
  SENTRY: 'SENTRY',
  PAGERDUTY: 'PAGERDUTY',
  DATADOG: 'DATADOG',
  DD: 'DATADOG',
  VERCEL: 'VERCEL',
  SUPABASE: 'SUPABASE',
  FIREBASE: 'FIREBASE',
  CLOUDFLARE: 'CLOUDFLARE',
  CF: 'CLOUDFLARE',
  NETLIFY: 'NETLIFY',
  ZAPIER: 'ZAPIER',
  N8N: 'N8N',
  ALGOLIA: 'ALGOLIA',
  POSTHOG: 'POSTHOG',
  MIXPANEL: 'MIXPANEL',
  LANGFUSE: 'LANGFUSE',
  BRAINTRUST: 'BRAINTRUST',
  HONEYCOMB: 'HONEYCOMB',
  ARIZE: 'ARIZE',
  PHOENIX: 'PHOENIX',
  OKTA: 'OKTA',
  AUTH0: 'AUTH0',
  KEYCLOAK: 'KEYCLOAK'
};

/** The brand a secret / variable key names (`STRIPE_SECRET_KEY` → STRIPE), or `null`. */
export function serviceFromName(name: string | null | undefined): string | null {
  if (!name) return null;
  const tokens = name
    .replace(/^(secrets|vars)\./i, '')
    .split(/[^a-z0-9]+/i)
    .filter(Boolean)
    .map((t) => t.toUpperCase());
  for (const t of tokens) if (NAME_TOKENS[t]) return NAME_TOKENS[t];
  return null;
}

/** Every brand key the matchers can return (coverage test: all must render a real logo). */
export const SERVICE_BRAND_KEYS = [
  ...new Set([...HOST_RULES.map((r) => r.brand), ...Object.values(NAME_TOKENS)])
];

/** The bits of a project needed to recognise its own (possibly self-hosted) git host. */
export interface ProjectGitInfo {
  gitProvider?: string | null;
  /** The project's repo URL (`buildRepoUrl(...)`), e.g. `http://localhost:23001/team/agents`. */
  repoUrl?: string | null;
  /** The backend's web URL of the repository (`ProjectSummary.gitRepoBaseUrl`) — self-hosted too. */
  gitRepoBaseUrl?: string | null;
  /** The backend's git host root (`ProjectSummary.gitHostBaseUrl`), e.g. `https://git.example.test`. */
  gitHostBaseUrl?: string | null;
}

/** `host:port` of an absolute URL (default port filled in from the scheme), or null. */
export function urlOrigin(url: string | null | undefined): string | null {
  if (!url) return null;
  const m = /^([a-z][a-z0-9+.-]*):\/\/(?:[^@/?#]*@)?([^/?#\s]+)/i.exec(url.trim());
  if (!m) return null;
  const scheme = m[1].toLowerCase();
  const host = m[2].toLowerCase();
  if (/:\d+$/.test(host)) return host;
  return `${host}${scheme === 'https' ? ':443' : scheme === 'http' ? ':80' : ''}`;
}

/**
 * `serviceFromUrl` that also knows the project's own git host: a URL on the same host:port as the
 * project's repo or git host (`gitHostBaseUrl` / `gitRepoBaseUrl` from the backend, or the
 * client-built `repoUrl`) belongs to that provider — a self-hosted Gitea, a company GitLab, ….
 * The project's host wins over the generic table.
 */
export function serviceFromUrlInProject(
  url: string | null | undefined,
  project?: ProjectGitInfo | null
): string | null {
  if (project?.gitProvider) {
    const target = urlOrigin(url);
    const own = [project.gitHostBaseUrl, project.gitRepoBaseUrl, project.repoUrl]
      .map(urlOrigin)
      .filter((o): o is string => !!o);
    if (target && own.includes(target)) return project.gitProvider;
  }
  return serviceFromUrl(url);
}
