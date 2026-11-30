package ponygirls.clickhouse

/** The chain of headers (invariant I3): each header names as `prev` the slot of the header before it, void or not. A
  * slot whose token is used up has no header, so the slot numbers may have gaps and the chain has none. */
private[clickhouse] object Chain {
  final case class Link(slot: Long, prev: Long)
  final case class Break(slot: Long, prev: Long, expected: Long)

  /** Checks headers in slot order. `after` is the last header already checked: the next link must name it. `None`: the
    * check starts at the first header that is there (the log may be shortened from its beginning, design 5.8), whose
    * `prev` is taken as it is. Right: the last slot of the chain, `after` when there is no link. */
  def check(after: Option[Long], links: Iterable[Link]): Either[Break, Option[Long]] =
    links.foldLeft[Either[Break, Option[Long]]](Right(after)) {
      case (Right(Some(expected)), link) if link.prev != expected || link.slot <= expected => Left(Break(link.slot, link.prev, expected))
      case (Right(None), link) if link.slot <= link.prev => Left(Break(link.slot, link.prev, link.prev))
      case (Right(_), link) => Right(Some(link.slot))
      case (broken, _) => broken
    }
}
