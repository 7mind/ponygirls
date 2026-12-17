package blabber.application

import blabber.domain.Caller

/** What the live hints read of the chat state (design 7.2): who may be concerned with a commit, and what an account may
  * read now. Neither decides delivery alone: a hint is sent only for a room in [[readableRooms]] at the time it is sent. */
trait LiveReads[F[+_, +_]] {
  /** The accounts that are members of each of `rooms` now (a participant, active or left). */
  def members(rooms: Set[String]): F[ChatFailure, Map[String, Set[String]]]
  /** Every room `caller` may read now, with its head, one state of the store: the rooms of which its account is a
    * member, and every room when the caller is an administrator on a browser session ([[blabber.domain.Caller.administrator]]). */
  def readableRooms(caller: Caller): F[ChatFailure, Map[String, Int]]
}
