/**
 * A deadline on an awaited event (never a wait for an outcome): `work`, or a failure with `message` once `ms` pass
 * first. The timer is cleared as soon as either settles, so that no lost race keeps the driver's process alive.
 */
export async function within<T>(work: Promise<T>, ms: number, message: string): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const expired = new Promise<never>((_, reject) => { timer = setTimeout(() => reject(new Error(message)), ms); });
  try { return await Promise.race([work, expired]); } finally { clearTimeout(timer); }
}
