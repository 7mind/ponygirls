// Sprite icons of the shared design system (/ui/icons.svg) beyond the shell's Icon.tsx names; decorative, never the only label.
import { UiIcon } from 'ui-web/react/UiIcon.tsx';
export type GlyphName = 'plus' | 'alert' | 'check' | 'x' | 'play' | 'info' | 'chevron-down' | 'check-circle' | 'more';
export function Glyph({ name }: { name: GlyphName }) {
  return <UiIcon name={name} />;
}
