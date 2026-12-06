// The stored form of a vector: unit length, 2-byte floats, the bytes in little-endian order.
import { VectorRefusal } from './errors.ts';

const BYTES_OF_COMPONENT = Float16Array.BYTES_PER_ELEMENT;

/** `vector` at unit length, or the refusal of one that has no direction to keep: a component that is not finite,
 *  or nothing but zeros. The norm is the square root of the sum of the squares, added in the order of the
 *  components in double precision; each quotient is rounded to a 4-byte float. `at` names the vector in a refusal. */
export function unit(vector: Float32Array, dimensions: number, at: number): Float32Array {
  if (vector.length !== dimensions) throw new VectorRefusal({ kind: 'wrong-dimensions', at, dimensions: vector.length, expected: dimensions });
  let squares = 0;
  for (let component = 0; component < vector.length; component++) {
    const value = vector[component];
    if (!Number.isFinite(value)) throw new VectorRefusal({ kind: 'not-finite', at, component });
    squares += value * value;
  }
  if (squares === 0) throw new VectorRefusal({ kind: 'zero-vector', at });
  const norm = Math.sqrt(squares);
  return vector.map((value) => value / norm);
}

/** The bytes that are stored for a vector of unit length: each component rounded to the nearest 2-byte float. */
export function storedBytes(unitVector: Float32Array): Uint8Array {
  const halves = Float16Array.from(unitVector);
  return new Uint8Array(halves.buffer);
}

/** The components of stored bytes. The copy puts them at an even address, which a view of 2-byte floats needs. */
export function storedComponents(bytes: Uint8Array, dimensions: number): Float16Array {
  if (bytes.byteLength !== dimensions * BYTES_OF_COMPONENT) throw new Error(`a stored vector has ${bytes.byteLength} bytes, not those of ${dimensions} components`);
  return new Float16Array(bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength));
}

/** The score of a stored vector for a query of unit length: the sum of the products of their components, added in
 *  the order of the components in double precision. */
export function dot(query: Float32Array, stored: Float16Array): number {
  let sum = 0;
  for (let component = 0; component < query.length; component++) sum += query[component] * stored[component];
  return sum;
}

/** The stored form is the memory of a typed array, which is little-endian on every platform this package is built
 *  for; on another one the stored bytes would mean other numbers. */
export function requireLittleEndian(): void {
  if (new Uint8Array(Uint16Array.of(1).buffer)[0] !== 1) throw new Error('the stored form of a vector needs a little-endian platform');
}
