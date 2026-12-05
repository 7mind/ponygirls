/** Why a call on a graph was refused. */
export type GraphRefusalReason =
  | { readonly kind: 'in-transaction'; readonly operation: 'open' | 'advance' | 'save' }
  | { readonly kind: 'budget-out-of-range'; readonly vectors: number; readonly milliseconds: number }
  | { readonly kind: 'closed' };

export class VectorGraphRefusal extends Error {
  readonly reason: GraphRefusalReason;
  constructor(reason: GraphRefusalReason) {
    super(`vector graph refused: ${describe(reason)}`);
    this.name = 'VectorGraphRefusal';
    this.reason = reason;
  }
}

function describe(reason: GraphRefusalReason): string {
  switch (reason.kind) {
    case 'in-transaction': return `${reason.operation} reads committed state and cannot run inside a transaction of the index`;
    case 'budget-out-of-range': return `a budget of ${reason.vectors} vectors and ${reason.milliseconds} milliseconds is not a whole number of vectors from 1 and a time above 0`;
    case 'closed': return 'the graph is closed';
  }
}

/** The USearch addon could not be loaded, so no graph can be opened. The text half and the stored vectors of the
 *  package do not need it. */
export class VectorGraphUnavailable extends Error {
  constructor(cause: unknown) {
    super('the USearch addon could not be loaded: no vector graph can be opened', { cause });
    this.name = 'VectorGraphUnavailable';
  }
}
