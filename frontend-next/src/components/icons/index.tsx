/**
 * THE icon entry point — the only icon import in the app (`@/components/icons`).
 *
 * Glyphs are **Lucide** (`lucide-react`, ISC) stroke icons — 24-unit grid, round caps/joins, color
 * `currentColor`. Each one is a named import in `./glyph-map.ts`, keyed by the Material Symbols name
 * the call sites were written against (the UI used Material Symbols until 2026-12), so `GlyphName`,
 * `<Icon name='…' />` and every `Icons.*` alias kept their spelling. No icon font, no CDN, no
 * runtime fetch, no dynamic/barrel lookup (only the mapped icons are bundled).
 *
 * Usage:
 *   <Icons.smartToy size={18} />            Material glyph names, camelCased
 *   <Icons.agents />                         legacy/semantic names → the glyph for that spot
 *   <Icon name='fork_right' size={17} />     by (Material) glyph name
 *
 * `size` takes px (13–28 all occur). Without `size` the icon is `var(--icon-size)` (18px, theme.css)
 * — and a parent's `[&_svg]:size-4` / a `size-*` class still wins, like any SVG.
 *
 * Stroke weight: `var(--icon-stroke)` (1.5, theme.css — the single source) in **screen px at every
 * size**: paths carry `vector-effect: non-scaling-stroke` (Lucide's `nonScalingStroke`, the CSS
 * equivalent of `absoluteStrokeWidth` that also works when the size comes from CSS rather than a
 * numeric prop), so a 14px badge glyph and a 28px empty-state glyph draw the same 1.5px line.
 * `strokeWidth` (or the Tabler-style `stroke`, a number) overrides it per icon — avoid it; the token
 * keeps weights consistent. `fill` is honoured (default none; the filled status dot
 * `fiber_manual_record` / `Icons.dot` is drawn solid). Icons are `aria-hidden` unless given a
 * `title` or `aria-label` — always give one to an icon used without text.
 */
import * as React from 'react';
import { FILLED_GLYPHS, GLYPHS, type GlyphName } from './glyph-map';

export type { GlyphName };

export interface IconProps extends Omit<
  React.SVGProps<SVGSVGElement>,
  'ref' | 'stroke' | 'strokeWidth'
> {
  /** px (number) or any CSS length; defaults to `var(--icon-size)`. */
  size?: number | string;
  /** Accessible name. Without it (or `aria-label`) the icon is decorative (`aria-hidden`). */
  title?: string;
  /** Stroke width in screen px (Tabler-style alias of `strokeWidth`). Default `var(--icon-stroke)`. */
  stroke?: number | string;
  /** Stroke width in screen px. Default `var(--icon-stroke)`. */
  strokeWidth?: number | string;
}

export type Icon = React.ForwardRefExoticComponent<IconProps & React.RefAttributes<SVGSVGElement>>;

function renderGlyph(
  name: GlyphName,
  { size, title, className, stroke, strokeWidth, fill, style, ...rest }: IconProps,
  ref: React.ForwardedRef<SVGSVGElement>
) {
  const Glyph = GLYPHS[name];
  const labelled = !!title || !!rest['aria-label'];
  const weight = strokeWidth ?? stroke;
  const cls = size === undefined ? 'ap-glyph ap-icon' : 'ap-glyph';
  return (
    <Glyph
      ref={ref}
      size={size}
      nonScalingStroke
      fill={fill ?? (FILLED_GLYPHS.has(name) ? 'currentColor' : 'none')}
      focusable='false'
      aria-hidden={labelled ? undefined : true}
      role={labelled ? 'img' : undefined}
      data-icon={name}
      className={className ? `${cls} ${className}` : cls}
      style={weight === undefined ? style : { ...style, strokeWidth: weight }}
      {...rest}
    >
      {title ? <title>{title}</title> : null}
    </Glyph>
  );
}

function icon(name: GlyphName): Icon {
  const C = React.forwardRef<SVGSVGElement, IconProps>((props, ref) =>
    renderGlyph(name, props, ref)
  );
  C.displayName = `Icon(${name})`;
  return C;
}

/** Render any bundled glyph by its (Material Symbols) name — see `./glyph-map.ts`. */
export const Icon = React.forwardRef<SVGSVGElement, IconProps & { name: GlyphName }>(
  ({ name, ...props }, ref) => renderGlyph(name, props, ref)
);
Icon.displayName = 'Icon';

export const Icons = {
  // ── glyph names (the Material Symbols names, camelCased): Icons.smartToy, Icons.forkRight, …
  accountTree: icon('account_tree'),
  addCircle: icon('add_circle'),
  addLink: icon('add_link'),
  altRoute: icon('alt_route'),
  api: icon('api'),
  arrowBack: icon('arrow_back'),
  arrowDownward: icon('arrow_downward'),
  arrowForward: icon('arrow_forward'),
  arrowUpward: icon('arrow_upward'),
  block: icon('block'),
  cached: icon('cached'),
  calculate: icon('calculate'),
  calendarToday: icon('calendar_today'),
  callSplit: icon('call_split'),
  cancel: icon('cancel'),
  chatBubble: icon('chat_bubble'),
  checkCircle: icon('check_circle'),
  cloudOff: icon('cloud_off'),
  computer: icon('computer'),
  construction: icon('construction'),
  contentCopy: icon('content_copy'),
  contrast: icon('contrast'),
  createNewFolder: icon('create_new_folder'),
  currencyExchange: icon('currency_exchange'),
  darkMode: icon('dark_mode'),
  dataObject: icon('data_object'),
  delete: icon('delete'),
  description: icon('description'),
  difference: icon('difference'),
  dns: icon('dns'),
  domain: icon('domain'),
  draft: icon('draft'),
  east: icon('east'),
  editNote: icon('edit_note'),
  equal: icon('equal'),
  error: icon('error'),
  expandLess: icon('expand_less'),
  expandMore: icon('expand_more'),
  filterList: icon('filter_list'),
  fitScreen: icon('fit_screen'),
  folder: icon('folder'),
  forkRight: icon('fork_right'),
  forum: icon('forum'),
  functions: icon('function'),
  skills: icon('lightbulb'),
  group: icon('group'),
  http: icon('http'),
  hub: icon('hub'),
  input: icon('input'),
  insights: icon('insights'),
  inventory2: icon('inventory_2'),
  key: icon('key'),
  keyOff: icon('key_off'),
  keyboard: icon('keyboard'),
  libraryAdd: icon('library_add'),
  lightMode: icon('light_mode'),
  lightbulb: icon('lightbulb'),
  linkOff: icon('link_off'),
  localShipping: icon('local_shipping'),
  lockPerson: icon('lock_person'),
  login: icon('login'),
  manageSearch: icon('manage_search'),
  memory: icon('memory'),
  menuBook: icon('menu_book'),
  monitoring: icon('monitoring'),
  moreHoriz: icon('more_horiz'),
  notifications: icon('notifications'),
  openInNew: icon('open_in_new'),
  output: icon('output'),
  pending: icon('pending'),
  person: icon('person'),
  personAdd: icon('person_add'),
  personSearch: icon('person_search'),
  playArrow: icon('play_arrow'),
  playCircle: icon('play_circle'),
  psychology: icon('psychology'),
  public: icon('public'),
  radioButtonUnchecked: icon('radio_button_unchecked'),
  rateReview: icon('rate_review'),
  remove: icon('remove'),
  replay: icon('replay'),
  rule: icon('rule'),
  schedule: icon('schedule'),
  science: icon('science'),
  shieldPerson: icon('shield_person'),
  smartToy: icon('smart_toy'),
  spaceDashboard: icon('space_dashboard'),
  stopCircle: icon('stop_circle'),
  subdirectoryArrowRight: icon('subdirectory_arrow_right'),
  supportAgent: icon('support_agent'),
  sync: icon('sync'),
  syncAlt: icon('sync_alt'),
  tableRows: icon('table_rows'),
  taskAlt: icon('task_alt'),
  timer: icon('timer'),
  timerOff: icon('timer_off'),
  token: icon('token'),
  traffic: icon('traffic'),
  transform: icon('transform'),
  translate: icon('translate'),
  tune: icon('tune'),
  unfoldMore: icon('unfold_more'),
  uploadFile: icon('upload_file'),
  visibility: icon('visibility'),
  visibilityOff: icon('visibility_off'),
  waterfallChart: icon('waterfall_chart'),
  // ── legacy / semantic names → the glyph for that spot
  alertCircle: icon('error'),
  warning: icon('warning'),
  arrowRight: icon('arrow_forward'),
  check: icon('check'),
  checks: icon('done_all'),
  circleCheck: icon('check_circle'),
  close: icon('close'),
  clock: icon('schedule'),
  code: icon('code'),
  cornerDownRight: icon('subdirectory_arrow_right'),
  dots: icon('more_horiz'),
  ellipsis: icon('more_vert'),
  externalLink: icon('open_in_new'),
  help: icon('help'),
  info: icon('info'),
  spinner: icon('progress_activity'),
  search: icon('search'),
  settings: icon('settings'),
  trash: icon('delete'),
  refresh: icon('refresh'),
  eye: icon('visibility'),
  history: icon('history'),
  play: icon('play_arrow'),
  pause: icon('pause'),
  xray: icon('hub'),
  chevronDown: icon('expand_more'),
  chevronLeft: icon('chevron_left'),
  chevronRight: icon('chevron_right'),
  chevronUp: icon('expand_less'),
  chevronsDown: icon('keyboard_double_arrow_down'),
  chevronsLeft: icon('keyboard_double_arrow_left'),
  chevronsRight: icon('keyboard_double_arrow_right'),
  chevronsUpDown: icon('unfold_more'),
  dashboard: icon('space_dashboard'),
  kanban: icon('view_kanban'),
  panelLeft: icon('side_navigation'),
  panelClose: icon('left_panel_close'),
  panelOpen: icon('left_panel_open'),
  menu: icon('menu'),
  table: icon('table_rows'),
  sitemap: icon('account_tree'),
  user: icon('person'),
  teams: icon('group'),
  github: icon('code'),
  logo: icon('token'),
  chat: icon('chat'),
  notification: icon('notifications'),
  phone: icon('call'),
  video: icon('videocam'),
  send: icon('send'),
  paperclip: icon('attach_file'),
  page: icon('draft'),
  post: icon('description'),
  fileTypePdf: icon('picture_as_pdf'),
  fileTypeDoc: icon('article'),
  fileTypeXls: icon('table_chart'),
  fileZip: icon('folder_zip'),
  media: icon('image'),
  music: icon('music_note'),
  add: icon('add'),
  edit: icon('edit'),
  upload: icon('upload'),
  share: icon('share'),
  logout: icon('logout'),
  gripVertical: icon('drag_indicator'),
  circle: icon('radio_button_unchecked'),
  circleX: icon('cancel'),
  plusCircle: icon('add_circle'),
  xCircle: icon('cancel'),
  minus: icon('remove'),
  sun: icon('light_mode'),
  moon: icon('dark_mode'),
  brightness: icon('contrast'),
  laptop: icon('computer'),
  palette: icon('palette'),
  creditCard: icon('credit_card'),
  exclusive: icon('star'),
  sparkles: icon('auto_awesome'),
  lock: icon('lock'),
  trendingDown: icon('trending_down'),
  trendingUp: icon('trending_up'),
  eyeOff: icon('visibility_off'),
  adjustments: icon('tune'),
  bold: icon('format_bold'),
  italic: icon('format_italic'),
  underline: icon('format_underlined'),
  text: icon('text_fields'),
  toastSuccess: icon('check_circle'),
  toastInfo: icon('info'),
  toastWarning: icon('warning'),
  toastError: icon('cancel'),
  toastLoading: icon('progress_activity'),
  workspace: icon('folder'),
  slash: icon('block'),
  calendar: icon('calendar_today'),
  moreHorizontal: icon('more_horiz'),
  org: icon('domain'),
  projects: icon('folder'),
  agents: icon('smart_toy'),
  mainAgent: icon('psychology'),
  tools: icon('construction'),
  knowledgeBases: icon('menu_book'),
  models: icon('memory'),
  merge: icon('merge'),
  variables: icon('data_object'),
  apiKeys: icon('key'),
  sso: icon('shield_person'),
  auditLog: icon('history'),
  gitFork: icon('fork_right'),
  split: icon('call_split'),
  webhook: icon('webhook'),
  copy: icon('content_copy'),
  branch: icon('fork_right'),
  pullRequest: icon('merge'),
  commit: icon('commit'),
  braces: icon('data_object'),
  terminal: icon('terminal'),
  messages: icon('forum'),
  book: icon('menu_book'),
  hierarchy: icon('account_tree'),
  flask: icon('science'),
  world: icon('public'),
  filter: icon('filter_list'),
  bulb: icon('lightbulb'),
  shieldCheck: icon('verified_user'),
  arrowUp: icon('arrow_upward'),
  arrowDown: icon('arrow_downward'),
  arrowLeft: icon('arrow_back'),
  database: icon('database'),
  plug: icon('power'),
  list: icon('list'),
  bolt: icon('bolt'),
  timeline: icon('timeline'),
  route: icon('alt_route'),
  undo: icon('undo'),
  alertOctagon: icon('report'),
  circleDot: icon('radio_button_checked'),
  mail: icon('mail'),
  link: icon('link'),
  diff: icon('difference'),
  lockOpen: icon('lock_open'),
  wand: icon('auto_fix_high'),
  cloudUpload: icon('cloud_upload'),
  listDetails: icon('list_alt'),
  dot: icon('fiber_manual_record'),
  arrowUpRight: icon('arrow_outward'),
  download: icon('download'),
  chatbot: icon('support_agent'),
  activity: icon('monitoring'),
  flow: icon('account_tree'),
  arrowFork: icon('fork_right'),
  arrowMerge: icon('merge'),
  bookOpen: icon('menu_book'),
  toolsCrossed: icon('construction')
} satisfies Record<string, Icon>;
