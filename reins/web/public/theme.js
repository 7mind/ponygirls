/* Blocking theme bootstrap for Reins: the attribute contract and the 'ui:theme-choice' event of
 * shared/ui-web/theme-init.js, which accepts only the four older applications. Replace this file by the shared
 * script once that knows data-app="reins". The only writer of the three theme attributes. */
(() => {
  'use strict';
  const CHOICES = ['system', 'light', 'dark'];
  const KEY = 'reins.theme.preference';
  const root = document.documentElement;
  const media = window.matchMedia('(prefers-color-scheme: dark)');
  let persistence = 'available';
  let choice = 'system';
  try {
    const saved = window.localStorage.getItem(KEY);
    if (saved !== null) { if (CHOICES.includes(saved)) choice = saved; else persistence = 'invalid'; }
  } catch { persistence = 'unavailable'; }
  const apply = () => {
    root.dataset.theme = choice === 'system' ? (media.matches ? 'dark' : 'light') : choice;
    root.dataset.themeChoice = choice;
    root.dataset.themePersistence = persistence;
  };
  apply();
  media.addEventListener('change', apply);
  document.addEventListener('ui:theme-choice', (event) => {
    if (!CHOICES.includes(event.detail)) return;
    choice = event.detail;
    try { window.localStorage.setItem(KEY, choice); persistence = 'available'; } catch { persistence = 'unavailable'; }
    apply();
  });
})();
