import './styles.css';
import { Anchored, dismissPopoverOnExternalFocus } from './Popover.tsx';
import { memo, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import type { ComponentProps, ReactNode } from 'react';
import { ThemeControl } from './ThemeControl.tsx';
import type { ThemeController } from './theme.ts';
import { ActivityCollectorSort, ActivityQuery, ArchiveSort_values, ContentView, Operation_Activity, Operation_Whoami, Result_Activity, Result_Whoami, Scope, SortDirection, type ActivityResult, type UserInfo } from './api.ts';
import type { ChronicleConnection } from './client.ts';
import { read } from './client.ts';
import { useConnection, useResource } from './hooks.ts';
import { useSessionRenewal } from './use-session-renewal.ts';
import { ConnectionHealth } from './ConnectionHealth.tsx';
import { Search } from './Search.tsx';
import { Archive, emptyArchive } from './Archive.tsx';
import type { ArchiveState } from './Archive.tsx';
import { SessionPage, type ParentList, type SourceRevocation, type SourceUnavailableReport } from './Conversation.tsx';
import { listenSourceUnavailable, reportSourceUnavailable, sourcePin } from './source-authority.ts';
import { Icon } from './Icon.tsx';
import { DEFAULT_ROUTE, EXPRESSION_PARAM, HashRouter, NO_PARAMS, RouteParams, RouteStateCache, RouteStateContext, formatRoute, presentationLinks, routeSlot, sessionIdOf, useRouteState, useRouteSync, useRouter, viewRoute, viewRouteWith, type PresentationLinks, type Route, type View } from './router.ts';
import type { ManagerStats } from './transport/types.ts';
import { ArchiveReadLane } from './archive-requests.ts';
import { SessionFindReadGate } from './session-find.ts';
import { MassRetryProgress, ReindexProgress, useRebuildProgress } from './ReindexProgress.tsx';
import { rebuildCohort } from './reindex-status.ts';
import { massRetryCohort } from './mass-retry.ts';
import { Access } from './Access.tsx';
import { McpTester, useMcpTester } from './McpTester.tsx';
import { Activity } from './activity/Activity.tsx';
import { retainedActivityRoute } from './activity/state.ts';
import { useMutations } from './mutations.ts';
import { MutationNotice } from './MutationNotice.tsx';
import { askModelsView } from './models-view.ts';
import { MODELS_REQUEST_TIMEOUT_MS } from 'models-web/models-client.js';
import { decodeAccountResponse } from 'account-web/account-ueba.js';
import { acceptUeba, responseBytes } from './transport/http.ts';
export function ErrorNotice({ children }: { children: React.ReactNode }) { return <div className="notice error" role="alert">{children}</div>; }
export function formatDate(value: string | undefined): string { if (!value) return 'date unavailable'; const date = new Date(value); return Number.isNaN(date.getTime()) ? value : date.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }); }
type NavView = Exclude<View, 'session'>;
const NAV_ITEMS: readonly { readonly view: NavView; readonly label: string }[] = [
  { view: 'archive', label: 'Archive' }, { view: 'search', label: 'Search' }, { view: 'activity', label: 'Activity' }, { view: 'access', label: 'Access' }, { view: 'mcp', label: 'MCP' },
];
// Document-like views sit on the canvas; list views are full-bleed on the surface (spec §2.2 Layout).
const CANVAS_VIEWS: readonly View[] = ['access', 'mcp'];
// The brand links to the default route (router DEFAULT_ROUTE) with its retained parameters.
const HOME_VIEW: NavView = 'search';
const MAIN_CONTENT_ID = 'main-content';
const ARCHIVE_STATE = routeSlot<ArchiveState>('archive', emptyArchive);
const ARCHIVE_DRAFT = routeSlot<string>('archive-draft', () => '');
const ARCHIVE_INSTANCE = 'archive';
const SEARCH_SUBMITTED = routeSlot<string | null>('search', () => null);
const SEARCH_DRAFT = routeSlot<string>('search-draft', () => '');
const SEARCH_INSTANCE = 'search';
// One collector page is enough to see stale collectors next to the owner-wide failure and lease counts.
const ATTENTION_COLLECTOR_LIMIT = 50;
const ACCOUNT_PROFILE_URL = '/api/account/v1/profile';
// The list a session page belongs to when it was not opened from one (an address, a reload).
const SESSION_PARENT_DEFAULT: NavView = 'archive';
const WITHDRAWN_MESSAGE = 'The Archive no longer lists this conversation for you';
const NO_REVOCATIONS: readonly SourceRevocation[] = [];
interface OwnerScope { readonly owner: string | null; readonly cache: RouteStateCache }
function newOwnerScope(owner: string | null): OwnerScope { return { owner, cache: new RouteStateCache() }; }

function plural(count: bigint, noun: string): string { return `${count} ${noun}${count === 1n ? '' : 's'}`; }
/** The Activity nav dot: failed current jobs, expired leases or stale collectors (null: nothing needs attention). */
export function activityAttention(activity: ActivityResult): string | null {
  const stale = BigInt(activity.collectors.filter(collector => collector.status !== undefined && collector.status.stale).length);
  const parts = [[activity.current.failed, 'failed job'], [activity.current.expiredRunning, 'expired lease'], [stale, 'stale collector']] as const;
  const shown = parts.filter(([count]) => count > 0n).map(([count, noun]) => plural(count, noun));
  return shown.length === 0 ? null : `${shown.join(', ')} need attention`;
}
// Users is offered to administrators only; servers without GET /profile (404) have no administrators to offer it to.
function useAccountAdmin(userId: string | null): boolean {
  const [admin, setAdmin] = useState<{ userId: string; admin: boolean } | null>(null);
  useEffect(() => {
    if (userId === null) return;
    const controller = new AbortController();
    // Like the account module, prove same origin on opted-in HTTP where Fetch Metadata is absent.
    void window.fetch(ACCOUNT_PROFILE_URL, { credentials: 'same-origin', cache: 'no-store', redirect: 'error', headers: { ...acceptUeba, 'X-Account-Request': '1' }, signal: controller.signal })
      .then(async response => response.ok ? decodeAccountResponse('GET', ACCOUNT_PROFILE_URL, response.status, await responseBytes(response)) : null)
      .then(profile => {
        const value = profile !== null && typeof profile === 'object' ? profile as { user?: { id?: unknown }; admin?: unknown } : null;
        setAdmin({ userId, admin: value !== null && value.user !== undefined && value.user.id === userId && value.admin === true });
      }, () => { if (!controller.signal.aborted) setAdmin({ userId, admin: false }); });
    return () => controller.abort();
  }, [userId]);
  return admin !== null && admin.userId === userId && admin.admin;
}
/**
 * Whether Activity's section Models shows the shared Models view. The page has one answered question for the user that it
 * shows (models-view.ts), asked with the view module's own deadline of a request: an answer stands for as long as the page
 * shows that user, also across the socket's reconnection, after which the page reads who is signed in again. A question in
 * flight when the page stops showing that user (the socket's connection is lost, or the user signs out) is given up, its
 * request ended; when the same user is shown again after a reconnection it is asked again, once. Until the server has said
 * that it has no such view the section shows it: the view then says itself what it could read, also of a server that never
 * answered.
 */
function useModelsView(userId: string | null): boolean {
  const [answer, setAnswer] = useState<{ userId: string; view: boolean } | null>(null);
  const answered = answer !== null && answer.userId === userId;
  useEffect(() => {
    if (userId === null || answered) return;
    let current = true;
    const question = askModelsView(window, MODELS_REQUEST_TIMEOUT_MS);
    void question.answer.then(view => { if (current) setAnswer({ userId, view }); });
    return () => { current = false; question.cancel(); };
  }, [userId, answered]);
  return !answered || answer.view;
}
function UserMenu({ user, admin }: { user: UserInfo; admin: boolean }) {
  return <Anchored className="user-menu" buttonClassName="user-button" buttonState={undefined} ariaLabel={user.login} describedBy={undefined} panel="menu" panelClassName="menu" panelLabel={undefined}
    label={<><span className="avatar" aria-hidden="true">{user.login.charAt(0)}</span><span className="user-name">{user.login}</span><Icon name="chevron-down" small={true}/></>}>
    <div className="menu-label">Signed in as <strong>{user.login}</strong>{admin ? ' · admin' : ''}</div>
    <button type="button" role="menuitem" className="menu-item" data-account-settings=""><Icon name="user" small={false}/>Account settings</button>
    <button type="button" role="menuitem" className="menu-item" data-account-settings="tokens"><Icon name="key" small={false}/>Access tokens</button>
    {admin && <button type="button" role="menuitem" className="menu-item" data-account-settings="users"><Icon name="users" small={false}/>Users</button>}
    <div className="menu-sep" role="separator"/>
    <button type="button" role="menuitem" className="menu-item" data-account-logout=""><Icon name="arrow-right" small={false}/>Sign out</button>
  </Anchored>;
}
// Route parameters of the list views (spec §5): the submitted query and order, never the draft.
const SORT_PARAM = 'sort', DIRECTION_PARAM = 'dir', RELEVANCE_PARAM = 'rel', RELEVANCE_OFF = '0';
function archiveParams(state: ArchiveState): RouteParams {
  const defaults = emptyArchive(), entries: [string, string][] = [];
  if (state.submitted !== '') entries.push([EXPRESSION_PARAM, state.submitted]);
  if (state.sort !== defaults.sort) entries.push([SORT_PARAM, state.sort]);
  if (state.direction !== defaults.direction) entries.push([DIRECTION_PARAM, state.direction]);
  if (state.preferRelevance !== defaults.preferRelevance) entries.push([RELEVANCE_PARAM, RELEVANCE_OFF]);
  return new RouteParams(entries);
}
// Unknown or malformed values fall back to the defaults; the URL is then rewritten from the state.
function archiveFromParams(params: RouteParams): Pick<ArchiveState, 'submitted' | 'sort' | 'direction' | 'preferRelevance'> {
  const defaults = emptyArchive(), sort = params.get(SORT_PARAM), direction = params.get(DIRECTION_PARAM);
  return {
    submitted: params.get(EXPRESSION_PARAM) ?? defaults.submitted,
    sort: ArchiveSort_values.find(value => value === sort) ?? defaults.sort,
    direction: direction === SortDirection.Asc || direction === SortDirection.Desc ? direction : defaults.direction,
    preferRelevance: params.get(RELEVANCE_PARAM) !== RELEVANCE_OFF,
  };
}
function searchParams(submitted: string | null): RouteParams { return new RouteParams(submitted === null || submitted === '' ? [] : [[EXPRESSION_PARAM, submitted]]); }
// A hidden view keeps its state and its own subscriptions but is not re-rendered for the shell's updates (transport
// statistics, other routes) until it is shown again, so retained views add no rendering work.
const RetainedView = memo(function RetainedView({ render }: { active: boolean; render: () => ReactNode }) { return render(); }, (previous, next) => !previous.active && !next.active);
// In-app links carry a list view's retained submitted state, so following one never changes it; addresses that
// arrive otherwise (history, deep links, edits) are authoritative (useRouteSync).
function retainedRoute(view: NavView, cache: RouteStateCache): Route {
  switch (view) {
    case 'archive': return viewRouteWith('archive', archiveParams(cache.read(ARCHIVE_STATE, ARCHIVE_INSTANCE)));
    case 'search': return viewRouteWith('search', searchParams(cache.read(SEARCH_SUBMITTED, SEARCH_INSTANCE)));
    case 'activity': return retainedActivityRoute(cache);
    default: return viewRoute(view);
  }
}
function useRetainedHref(view: NavView): string {
  const cache = useContext(RouteStateContext);
  if (cache === null) throw new Error('useRetainedHref requires a RouteStateContext provider');
  return useSyncExternalStore(cache.subscribe, () => formatRoute(retainedRoute(view, cache)), () => formatRoute(retainedRoute(view, cache)));
}
function NavLink({ view, label, current, attention }: { view: NavView; label: string; current: boolean; attention: string | null }) {
  return <a href={useRetainedHref(view)} aria-current={current ? 'page' : undefined} title={attention ?? undefined}>{label}{attention !== null && <span className="nav-dot" title={attention} aria-hidden="true"/>}</a>;
}
/** Scrolls the navigation strip, and only the strip, as far as it takes for its current entry to stand inside the part that shows (`scrollIntoView` scrolls the document as well, wherever a wide table has let the reader scroll it sideways). */
function showCurrentEntry(strip: HTMLElement): void {
  const entry = strip.querySelector('[aria-current="page"]');
  if (entry === null) return;
  const shownFrom = strip.getBoundingClientRect().left + strip.clientLeft, box = entry.getBoundingClientRect();
  // How far the entry starts before the shown part (negative) and ends beyond it (positive), in the whole pixels of a scroll offset.
  const before = Math.floor(box.left - shownFrom), beyond = Math.ceil(box.right - shownFrom - strip.clientWidth);
  // An entry wider than the strip shows its start.
  strip.scrollLeft += Math.min(before, Math.max(beyond, 0));
}
function MainNavigation({ current, attention }: { current: NavView | null; attention: string | null }) {
  const strip = useRef<HTMLElement>(null), dot = attention !== null;
  // Where the navigation does not fit it is a strip that scrolls sideways (components.css). Its current entry is brought into view
  // when the strip is rendered, when another entry becomes current and when the dot beside Activity moves the entries behind it.
  // The address is not followed: a navigation that keeps the entry current, and an address a view rewrites (a transcript's
  // reading place), leave the strip where the reader scrolled it.
  useLayoutEffect(() => showCurrentEntry(strip.current!), [current, dot]);
  // Also when the strip's own box changes: a window that becomes narrow (a phone turned) makes the strip scroll without a navigation.
  useLayoutEffect(() => {
    const shown = strip.current!, resized = new ResizeObserver(() => showCurrentEntry(shown));
    resized.observe(shown);
    return () => resized.disconnect();
  }, []);
  return <nav ref={strip} className="nav" aria-label="Main navigation">{NAV_ITEMS.map(item => <NavLink key={item.view} view={item.view} label={item.label} current={current === item.view} attention={item.view === 'activity' ? attention : null}/>)}</nav>;
}
function Brand() {
  return <a href={useRetainedHref(HOME_VIEW)} className="brand" aria-label="Chronicle home"><span className="brand-mark"><Icon name="book" small={false}/></span><span className="brand-name">chronicle</span></a>;
}
// The session page's link to its parent list follows that list's retained route, as the masthead's links do (the list's
// state can change while the page covers it); `back` reads the same route when it is used.
function ListSessionPage({ parentView, ...page }: Omit<ComponentProps<typeof SessionPage>, 'parent'> & { parentView: NavView }) {
  const parent: ParentList = { href: useRetainedHref(parentView), label: NAV_ITEMS.find(item => item.view === parentView)!.label };
  return <SessionPage {...page} parent={parent}/>;
}
interface ViewRouting { readonly active: boolean; readonly route: Route; readonly router: HashRouter }
function ArchiveView({ routing, ...props }: { connection: ChronicleConnection; requests: ArchiveReadLane; stats: ManagerStats; user: UserInfo; routing: ViewRouting; withdrawn: (sessionId: string) => void }) {
  const [archive, setArchive] = useRouteState(ARCHIVE_STATE, ARCHIVE_INSTANCE), [draft, setDraft] = useRouteState(ARCHIVE_DRAFT, ARCHIVE_INSTANCE);
  const fromUrl = archiveParams({ ...archive, ...archiveFromParams(routing.route.params) }).toString(), fromState = archiveParams(archive).toString();
  useRouteSync('archive', routing.active && routing.route.view === 'archive', 'address-wins', fromUrl, fromState, () => {
    const applied = archiveFromParams(routing.route.params);
    props.requests.invalidate(); setArchive(value => ({ ...value, ...applied, selection: null })); setDraft(applied.submitted);
  }, () => routing.router.navigate(viewRouteWith('archive', archiveParams(archive)), 'replace'));
  return <Archive {...props} draft={draft} setDraft={setDraft} archive={archive} setArchive={setArchive} presentation={presentationLinks(archiveParams(archive), archive.submitted)} openSession={route => routing.router.navigate(route, 'push')}/>;
}
// Search's List / Cards links: Archive's retained order with Search's submitted expression. The snapshot is the List address, so
// a hidden Search renders again only when that address changes, not with every change of Archive's state.
function useSearchPresentation(submitted: string | null): PresentationLinks {
  const cache = useContext(RouteStateContext);
  if (cache === null) throw new Error('useSearchPresentation requires a RouteStateContext provider');
  const list = () => presentationLinks(archiveParams(cache.read(ARCHIVE_STATE, ARCHIVE_INSTANCE)), submitted).list;
  return { list: useSyncExternalStore(cache.subscribe, list, list), cards: presentationLinks(NO_PARAMS, submitted).cards };
}
function SearchView({ routing, ...props }: { connection: ChronicleConnection; stats: ManagerStats; user: UserInfo; routing: ViewRouting }) {
  const [submitted, setSubmitted] = useRouteState(SEARCH_SUBMITTED, SEARCH_INSTANCE), [draft, setDraft] = useRouteState(SEARCH_DRAFT, SEARCH_INSTANCE);
  const query = routing.route.params.get(EXPRESSION_PARAM), presentation = useSearchPresentation(submitted);
  useRouteSync('search', routing.active, 'state-wins', searchParams(query).toString(), searchParams(submitted).toString(), () => { setSubmitted(query); setDraft(query ?? ''); },
    () => routing.router.navigate(viewRouteWith('search', searchParams(submitted)), 'replace'));
  return <Search key={JSON.stringify([props.user.id, props.stats.generation, props.stats.activeId])} {...props} query={{ draft, setDraft, submitted, setSubmitted }} presentation={presentation}/>;
}
export function App({ connection, theme }: { connection: ChronicleConnection; theme: ThemeController }) {
  const stats = useConnection(connection);
  const router = useMemo(() => new HashRouter(window), []), location = useRouter(router), route = location.route;
  // The router's snapshot is its default route until it has read the address.
  const [routerStarted, setRouterStarted] = useState(false);
  useEffect(() => { const stop = router.start(); setRouterStarted(true); return stop; }, [router]);
  useLayoutEffect(() => router.rendered(), [router, location]);
  // Register transport lifecycle verification before renewal's return/focus listener.
  useEffect(() => { connection.start(); return () => connection.dispose(); }, [connection]);
  const archiveRequests = useMemo(() => new ArchiveReadLane(), [connection]);
  const findReads = useMemo(() => new SessionFindReadGate(), [connection]);
  useEffect(() => {
    const unsubscribe = connection.onInvalidate(() => { archiveRequests.invalidate(); document.dispatchEvent(new Event('account:invalidate')); });
    return () => { unsubscribe(); archiveRequests.invalidate(); };
  }, [connection, archiveRequests]);
  const [scope, setScope] = useState<OwnerScope>(() => newOwnerScope(null));
  // A new owner gets a new per-route cache; switching from one account to another also leaves its route.
  function resetOwner(owner: string | null) {
    archiveRequests.invalidate();
    if (scope.owner !== null && owner !== null) router.navigate(DEFAULT_ROUTE, 'replace');
    router.forgetRoutePositions();
    setScope(newOwnerScope(owner));
  }
  const identity = useResource(connection, stats, 'identity', '', true, () => read(connection, new Operation_Whoami(), r => r instanceof Result_Whoami ? r.user : null));
  useEffect(() => {
    // Expired or revoked credentials: the next sign-in starts at the default route like a new session.
    if (stats.terminal === 'unauthorized') { if (scope.owner !== null) { resetOwner(null); router.navigate(DEFAULT_ROUTE, 'replace'); } return; }
    if (identity.data !== null && identity.data.id !== scope.owner) resetOwner(identity.data.id);
  }, [identity.data?.id, scope.owner, stats.terminal]);
  const user = identity.data !== null && identity.data.id === scope.owner ? identity.data : null;
  const [logoutGeneration, setLogoutGeneration] = useState<number | null>(null);
  const renewal = useSessionRenewal(connection, stats, logoutGeneration === stats.generation ? null : user?.id ?? null);
  const tester = useMcpTester(connection, stats, user === null ? null : user.id, route.view === 'mcp');
  const actions = useMutations(connection, identity.data?.id ?? null);
  const canRead = user !== null && user.scopes.includes(Scope.Read);
  const rebuildAccepted = useMemo(() => actions.ownerReindexed === null ? null : rebuildCohort(actions.ownerReindexed), [actions.ownerReindexed]);
  const rebuild = useRebuildProgress(connection, stats, user === null ? null : user.id, canRead, rebuildAccepted);
  // The conversations that an accepted mass retry renewed are a cohort as a rebuild's HEADs are: the same observation reads it.
  const massRetryAccepted = useMemo(() => actions.massRetried === null ? null : massRetryCohort(actions.massRetried), [actions.massRetried]);
  const massRetry = useRebuildProgress(connection, stats, user === null ? null : user.id, canRead, massRetryAccepted);
  const attention = useResource(connection, stats, `attention:${user === null ? '' : user.id}`, '', canRead, () => read(connection, new Operation_Activity(new ActivityQuery('', ActivityCollectorSort.CollectorId, SortDirection.Asc, undefined, ATTENTION_COLLECTOR_LIMIT)), r => r instanceof Result_Activity ? r.result : null));
  const attentionText = attention.data === null ? null : activityAttention(attention.data);
  const admin = useAccountAdmin(user === null ? null : user.id);
  const modelsView = useModelsView(user === null ? null : user.id);
  // The account module signs out and reports another owner or a teardown; the identity is then read again.
  const renewalSuspend = renewal.suspend;
  useEffect(() => {
    const changed = () => { renewalSuspend(); setLogoutGeneration(stats.generation); resetOwner(null); router.navigate(DEFAULT_ROUTE, 'replace'); connection.retry(); };
    document.addEventListener('account:changed', changed);
    return () => document.removeEventListener('account:changed', changed);
  });
  // The account module reports its routed page (`account:route`); it covers the view, which stays mounted, and no
  // main navigation item is current meanwhile. Registered before the module can route the outlet of this commit.
  const [accountSection, setAccountSection] = useState<string | null>(null);
  useLayoutEffect(() => {
    const routed = (event: Event) => {
      const detail: unknown = event instanceof CustomEvent ? event.detail : null;
      const section = detail !== null && typeof detail === 'object' && 'section' in detail ? detail.section : null;
      if (section !== null && typeof section !== 'string') throw new Error('account:route carries an invalid section');
      setAccountSection(section);
    };
    document.addEventListener('account:route', routed);
    return () => document.removeEventListener('account:route', routed);
  }, []);
  const accountShown = user !== null && accountSection !== null;
  const canvas = user === null || CANVAS_VIEWS.includes(route.view);
  useEffect(() => { document.body.classList.toggle('on-canvas', canvas); }, [canvas]);
  const split = user !== null && !accountShown && route.view === 'session';
  useEffect(() => { document.body.classList.toggle('split-shell', split); }, [split]);
  function skipToContent(event: React.MouseEvent) {
    event.preventDefault();
    const target = document.getElementById(MAIN_CONTENT_ID);
    if (target === null) throw new Error('Missing main content');
    target.focus();
  }
  // The session is a routed page (scroll model B): it covers the list it was opened from (its parent), which stays mounted
  // with its state and stays the current navigation item; Back and the page's crumb lead to it.
  const [sessionParent, setSessionParent] = useState<NavView>(SESSION_PARENT_DEFAULT);
  useLayoutEffect(() => { if (routerStarted && route.view !== 'session') setSessionParent(route.view); }, [routerStarted, route.view]);
  const current: NavView = route.view === 'session' ? sessionParent : route.view;
  const sessionShown = route.view === 'session', openSession = sessionShown ? sessionIdOf(route) : null;
  // The session host's half of the source-authority contract (source-authority.ts): the page's denials are published as
  // notices of origin 'session'; Search's notices about the open session, and the opening list's withdrawal of it, reach
  // the page as revocations, which the page applies when they concern the shown view. Revocations belong to the page
  // instance they were given to: they are dropped when another session (or no session) is shown, and for another owner.
  const [revocations, setRevocations] = useState<{ owner: string | null; sessionId: string; items: readonly SourceRevocation[] } | null>(null);
  // Revocations a page has applied or found not to concern it: a remounted page (reconnect, new arrival) does not apply them again.
  const settledRevocations = useRef(new WeakSet<SourceRevocation>());
  useEffect(() => { setRevocations(previous => previous !== null && previous.sessionId !== openSession ? null : previous); }, [openSession]);
  const revoke = useCallback((owner: string | null, sessionId: string, revocation: SourceRevocation) => setRevocations(previous =>
    previous !== null && previous.owner === owner && previous.sessionId === sessionId ? { ...previous, items: [...previous.items, revocation] } : { owner, sessionId, items: [revocation] }), []);
  useEffect(() => {
    if (openSession === null) return;
    return listenSourceUnavailable(document, notice => {
      if (notice.origin !== 'search' || notice.sessionId !== openSession) return;
      const pin = notice.view === null ? null : new ContentView(notice.view.revision, notice.view.generationId ?? undefined);
      revoke(scope.owner, openSession, { kind: 'source-failure', pin, code: notice.code, message: notice.message });
    });
  }, [openSession, scope.owner, revoke]);
  // Read through a ref: the hidden Archive keeps the props of its last shown render (RetainedView).
  const shownSession = useRef({ sessionId: openSession, parent: sessionParent, owner: scope.owner }); shownSession.current = { sessionId: openSession, parent: sessionParent, owner: scope.owner };
  const withdrawn = useCallback((sessionId: string) => {
    const shown = shownSession.current;
    if (sessionId === shown.sessionId && shown.parent === 'archive') revoke(shown.owner, sessionId, { kind: 'withdrawn', message: WITHDRAWN_MESSAGE });
  }, [revoke]);
  function reportSession(report: SourceUnavailableReport) {
    reportSourceUnavailable(document, { origin: 'session', sessionId: report.sessionId, view: report.pin === null ? null : sourcePin(report.pin), code: report.code, message: report.message });
  }
  // Visited views stay mounted (hidden) for the owner, so their loaded lists, drafts, selection and scroll survive
  // tab switches and Back/Forward (spec §5 rule 2); a new owner starts with none.
  const [visited, setVisited] = useState<{ owner: string | null; views: ReadonlySet<NavView> }>({ owner: null, views: new Set() });
  const mounted = visited.owner === scope.owner && visited.views.has(current) ? visited.views : new Set([...(visited.owner === scope.owner ? visited.views : []), current]);
  useEffect(() => { if (mounted !== visited.views) setVisited({ owner: scope.owner, views: mounted }); });
  // A hidden view must not keep a modal open: leaving a view cancels its dialogs as Escape would.
  const panels = useRef(new Map<NavView, HTMLDivElement>()), shown = useRef<NavView>(current);
  useLayoutEffect(() => {
    const left = shown.current; shown.current = current;
    if (left === current) return;
    for (const dialog of panels.current.get(left)?.querySelectorAll('dialog[open]') ?? []) dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
  }, [current]);
  // Every mounted view registers Ctrl/⌘ K for its own editor; only the visible shown view's combobox gets it.
  useEffect(() => {
    const shortcut = (event: KeyboardEvent) => {
      if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== 'k' || event.altKey || document.querySelector('dialog[open]') !== null) return;
      if (sessionShown || accountShown) return;
      const panel = panels.current.get(current);
      if (panel === undefined || panel.hidden) return;
      const candidates = [...panel.querySelectorAll<HTMLInputElement>('input[role="combobox"]')];
      const target = candidates.find(el => el.closest('[hidden]') === null && el.getClientRects().length > 0) ?? null;
      if (target === null) return;
      event.stopImmediatePropagation();
      event.preventDefault(); target.focus(); target.select();
    };
    window.addEventListener('keydown', shortcut, true);
    return () => window.removeEventListener('keydown', shortcut, true);
  }, [current, sessionShown, accountShown]);
  function view(item: NavView, user: UserInfo) {
    const routing: ViewRouting = { active: item === current && !sessionShown, route, router };
    switch (item) {
      case 'archive': return <ArchiveView connection={connection} requests={archiveRequests} stats={stats} user={user} routing={routing} withdrawn={withdrawn}/>;
      case 'search': return <SearchView connection={connection} stats={stats} user={user} routing={routing}/>;
      case 'activity': return <Activity connection={connection} stats={stats} user={user} actions={actions} routing={routing} modelsView={modelsView}/>;
      case 'mcp': return <McpTester tester={tester}/>;
      case 'access': return <Access connection={connection} stats={stats} user={user} actions={actions}/>;
    }
  }
  function views(user: UserInfo) {
    return NAV_ITEMS.filter(item => mounted.has(item.view)).map(item => <div key={`${scope.owner ?? ''}:${item.view}`} className="app-route" data-view={item.view} hidden={item.view !== current || sessionShown} ref={element => { if (element === null) panels.current.delete(item.view); else panels.current.set(item.view, element); }}><RetainedView active={item.view === current && !sessionShown} render={() => view(item.view, user)}/></div>);
  }
  function sessionPage(user: UserInfo) {
    if (openSession === null) return null;
    const shownRevocations = revocations !== null && revocations.owner === scope.owner && revocations.sessionId === openSession ? revocations.items : NO_REVOCATIONS;
    return <ListSessionPage key={`${scope.owner ?? ""}:${openSession}`} connection={connection} stats={stats} user={user} findReads={findReads} route={route} router={router} parentView={sessionParent} back={() => router.back(retainedRoute(sessionParent, scope.cache))} onSourceUnavailable={reportSession} revocations={shownRevocations} settledRevocations={settledRevocations.current}/>;
  }
  return <RouteStateContext.Provider value={scope.cache}><div className="app-shell" onFocusCapture={dismissPopoverOnExternalFocus}><a className="skip-link" href={`#${MAIN_CONTENT_ID}`} onClick={skipToContent}>Skip to content</a>
    <header className="masthead"><Brand/>
      {user && <MainNavigation current={accountShown ? null : current} attention={attentionText}/>}
      <div className="masthead-end">{stats.terminal !== 'unauthorized' && <ConnectionHealth connection={connection} stats={stats}/>}<ThemeControl controller={theme}/>{user && <UserMenu user={user} admin={admin}/>}</div></header>
    <div id={MAIN_CONTENT_ID} className="app-views" tabIndex={-1}><div className="global-mutation-notices"><MutationNotice actions={actions}/><MassRetryProgress progress={massRetry}/><ReindexProgress progress={rebuild}/></div>
      {identity.error && stats.terminal !== 'unauthorized' && <div className="page shell-notice"><div className="notice notice-danger" role="alert">{identity.error}</div></div>}
      {renewal.error && <div className="page shell-notice"><div className="notice notice-danger" role="alert"><div>{renewal.error}. Your credentials have not been rejected. <div className="notice-actions"><button type="button" className="btn btn-sm" onClick={renewal.retry}>Retry session renewal</button></div></div></div></div>}
      {stats.terminal === 'unauthorized' ? <main data-account-auth=""/> : stats.terminal === 'update-required' ? <ShellState title="Dashboard update required" status="This dashboard version is no longer supported. Reload to update before checking your session." action="Reload dashboard" run={() => window.location.reload()}/> : identity.data === null ? <ShellState title={identity.error || stats.terminal !== null ? 'Session unavailable' : stats.activeId === null ? 'Reconnecting' : 'Checking session'} status={identity.error || stats.terminal !== null ? 'Session unavailable. Retry without entering credentials.' : stats.activeId === null ? 'Reconnecting and checking your existing session…' : 'Checking your existing session…'} action="Retry session" run={() => connection.retry()}/> : user === null ? <main className="page shell-state"><p className="muted" role="status">Preparing an account-scoped archive…</p></main> : <><div className="app-view" hidden={accountShown}>{views(user)}{sessionPage(user)}</div><div data-account-outlet="" data-account-user-id={user.id} hidden/></>}</div>
  </div></RouteStateContext.Provider>;
}
function ShellState({ title, status, action, run }: { title: string; status: string; action: string; run: () => void }) {
  return <main className="page shell-state"><div className="empty"><h2>{title}</h2><p role="status">{status}</p><div className="row"><button type="button" className="btn" onClick={run}>{action}</button></div></div></main>;
}
