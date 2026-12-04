/** A session manager that counts the walks of the branch, the copies of the journal and the entries looked up. */
export function counting(manager) {
  const counts = { getBranch: 0, getEntries: 0, getEntry: 0 };
  const counted = new Proxy(manager, { get(target, name) {
    const value = Reflect.get(target, name);
    if (typeof value !== 'function') return value;
    return (...args) => { if (Object.hasOwn(counts, name)) counts[name]++; return value.apply(target, args); };
  } });
  return { counted, counts };
}
