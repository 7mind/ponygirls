import type { PresentationLinks } from './router.ts';

type Presentation = keyof PresentationLinks;
const PRESENTATIONS: readonly { readonly presentation: Presentation; readonly label: string }[] = [{ presentation: 'list', label: 'List' }, { presentation: 'cards', label: 'Cards' }];
/** The List / Cards switch of Archive (list) and Search (cards): links that carry the applied expression (router presentationLinks). */
export function PresentationSwitch({ current, links }: { current: Presentation; links: PresentationLinks }) {
  return <div className="segmented" role="group" aria-label="Presentation">{PRESENTATIONS.map(({ presentation, label }) => <a key={presentation} href={links[presentation]} aria-current={presentation === current ? 'true' : undefined}>{label}</a>)}</div>;
}
