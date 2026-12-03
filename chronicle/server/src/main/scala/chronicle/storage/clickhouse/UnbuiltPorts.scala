package chronicle.storage.clickhouse

import chronicle.*

/** The members of [[SessionArchive]] and [[SessionReads]] that Chronicle's storage on ClickHouse does not have yet,
  * each raising [[NotBuilt]] with the slice of the design's section 7 that builds it. A slice that builds a member
  * takes it out of here. None is left: slice A3 took out the publications with the passages a generation holds, and
  * slice A4a Find within a session and the context of a message. */
private[clickhouse] trait UnbuiltPorts extends SessionArchive with SessionReads {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
}
