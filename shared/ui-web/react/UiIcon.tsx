/** Shared design-system SVG sprite icon (`/ui/icons.svg`, emitted from `shared/ui-web/icons.js`). Decorative; never the only label. */
export function UiIcon({ name, small }: { name: string; small?: boolean | undefined }) {
  return (
    <svg className={small === true ? 'icon icon-sm' : 'icon'} viewBox="0 0 24 24" aria-hidden="true" focusable="false">
      <use href={`/ui/icons.svg#${name}`} />
    </svg>
  );
}
