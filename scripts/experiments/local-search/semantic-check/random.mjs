/** A deterministic stream of numbers (mulberry32), as the other experiment scripts of this campaign have it. */
export class Random {
  #state;
  constructor(seed) { this.#state = seed >>> 0; }
  /** A whole number from 0 below `bound`. */
  below(bound) {
    this.#state = (this.#state + 0x6d2b79f5) >>> 0;
    let mixed = this.#state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  }
  /** A copy of `values` in a drawn order. */
  shuffled(values) {
    const copy = [...values];
    for (let last = copy.length - 1; last > 0; last--) {
      const other = this.below(last + 1);
      [copy[last], copy[other]] = [copy[other], copy[last]];
    }
    return copy;
  }
}

/** A seed of its own for one named use of the protocol's seed (FNV-1a over the name, mixed with the seed). */
export function seedFor(seed, name) {
  let hash = (0x811c9dc5 ^ seed) >>> 0;
  for (const unit of Buffer.from(name, 'utf8')) hash = Math.imul(hash ^ unit, 0x01000193) >>> 0;
  return hash;
}
