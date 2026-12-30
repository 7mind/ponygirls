# Shared dashboard design system (shared/ui-web): the files Chronicle, Haystack and Manure ship under /ui/.
{ lib }:
lib.fileset.toSource {
  root = ../../shared/ui-web;
  fileset = lib.fileset.unions [
    ../../shared/ui-web/tokens.css
    ../../shared/ui-web/components.css
    ../../shared/ui-web/theme-init.js
    ../../shared/ui-web/icons.js
    ../../shared/ui-web/query-combobox.js
    ../../shared/ui-web/query-combobox.d.ts
    ../../shared/ui-web/overlay-menu.js
    ../../shared/ui-web/overlay-menu.d.ts
    ../../shared/ui-web/react
    ../../shared/ui-web/fonts
  ];
}
