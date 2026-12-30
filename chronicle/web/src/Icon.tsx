// Icons of the shared sprite (shared/ui-web/icons.js, served as /ui/icons.svg); decorative, never the only label.
import { UiIcon } from 'ui-web/react/UiIcon.tsx';
export type IconName = 'book' | 'sun' | 'moon' | 'monitor' | 'user' | 'users' | 'key' | 'arrow-right' | 'chevron-down' | 'refresh' | 'search' | 'x' | 'columns' | 'alert' | 'arrow-up' | 'arrow-left' | 'arrow-down' | 'chevron-up' | 'panel' | 'more' | 'copy' | 'link' | 'info' | 'hash' | 'check';
export function Icon({ name, small }: { name: IconName; small: boolean }) {
  return <UiIcon name={name} small={small} />;
}
