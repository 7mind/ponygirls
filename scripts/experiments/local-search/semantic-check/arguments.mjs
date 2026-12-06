/** The named arguments of a script: `--name value` for each of `names`, all required, and nothing else. */
export function namedArguments(argv, names, usage) {
  const values = new Map();
  for (let at = 0; at < argv.length; at += 2) {
    const name = argv[at].startsWith('--') ? argv[at].slice(2) : null;
    if (name === null || !names.includes(name) || values.has(name) || at + 1 >= argv.length) throw new Error(usage);
    values.set(name, argv[at + 1]);
  }
  if (values.size !== names.length) throw new Error(usage);
  return Object.fromEntries(values);
}
