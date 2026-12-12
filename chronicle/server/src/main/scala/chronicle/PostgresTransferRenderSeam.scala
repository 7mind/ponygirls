package chronicle

import chronicle.storage.transfer.Manifest.*
import io.circe.Json

/** Checked rendering of one indivisible semantic datum. Opaque raw fields and streamed multi-row
  * values need nothing from this renderer: their readers supply and validate their own byte windows. */
private[chronicle] object PostgresTransferRenderSeam {
  final case class NativeCharge(storedBytes: Long, expandedBytes: Long, textBytes: Long)
  final case class Proof(json: Json, ref: ValueRef)

  trait Renderer {
    /** The reader's qualified, parameterized SELECT returns exactly one column of type jsonb and at most one
      * row, by checked native coordinates. Never take SQL from a locator. The supplied query must itself
      * have bounded examination and extraction: for example a legacy message is a server-side selection,
      * not the containing snapshot. Admission probes scalars, charging before detoast and text production;
      * an unprovable allocation bound raises TransferFailure with Refusal.Limit and the parent kind. */
    def admit(session: PostgresTransferFence.ReadSession, kind: Kind, datum: PostgresFrozenTransferRead.Query): Admitted
  }

  /** Use only inside the same checked read that admitted it. Neither the handle nor its payload is a cache. */
  trait Admitted {
    def nativeCharge: NativeCharge
    /** Charge parse, sort and canonical emission before allocating them. The digest covers all exact canonical
      * bytes; json is available for parent validation and inline use, including exactly one block. */
    def prove(): Proof
    /** Render afresh and validate exact total length and whole SHA-256, then return the exact grid window.
      * A mismatch raises TransferFailure with Refusal.InvalidBytes; insufficient charge raises Refusal.Limit. */
    def window(expected: ValueRef, offset: Long): Bytes
  }
}
