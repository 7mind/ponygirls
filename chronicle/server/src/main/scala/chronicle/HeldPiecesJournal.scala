package chronicle

import java.util.UUID

/** One payload-free checkpoint per source, independent of ordinary preparation attempts and receipts.
  * The attempt is freshly allocated even when a replacement has the same bytes; sequence is a CAS fence,
  * not a piece count. A step commits its seek and rolling commitments together or neither. */
private[chronicle] object HeldPiecesJournal {
  enum Phase { case Intervals, Content, Attributes, Seal }
  final case class Cursor(session: UUID,attempt: UUID,sequence: Long,phase: Phase)
}
