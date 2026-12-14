package chronicle.storage.clickhouse

import chronicle.{DomainError, ManifestArchiveDeadline, ProducerSession, ReadBudget, SessionScopePolicy}
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.*

/** Producer-name resolution for the dark Archive door; not MCP scope resolution. */
private[clickhouse] final class ManifestArchiveClickHouseLookup(storage: ClickHouseStorage, ticker: () => Long) {
  import ChronicleKinds.{MemberOf, Producer}

  def this(storage: ClickHouseStorage) = this(storage, () => System.nanoTime())

  def apply(reader: String, producer: String, budget: ReadBudget): List[ProducerSession] = {
    SessionScopePolicy.validateProducerId(producer)
    ManifestArchiveClickHouseJoined.notNested()
    val bound = budget match {
      case ReadBudget.Unrestricted => storage.limits.statement
      case _ => storage.limits.admittedStatement
    }
    val deadline = new ManifestArchiveDeadline(bound, ticker)
    val answer = storage.reading { view => ManifestArchiveClickHouseJoined.borrowed {
      // Account point and reader's membership prefix. No owner census or owner-count ceiling.
      if (!Users.get(view, reader).exists(_.enabled)) Nil
      else {
        val own = query(view, OwnerAccess.Relation(reader, shared = false, OwnerAccess.indexing(None, storage.indexingPolicy), storage.indexingPolicy),
          producer, deadline)
        if (own.nonEmpty || view.range(MemberOf.page(reader)(None, 1)).isEmpty) own
        else query(view, OwnerAccess.Relation(reader, shared = true, OwnerAccess.indexing(None, storage.indexingPolicy), storage.indexingPolicy),
          producer, deadline)
      }
    }}
    deadline.leftNanos
    SessionScopePolicy.lookupBounded(answer.size)
    answer
  }

  private def query(view: ReadView, access: OwnerAccess.Relation, producer: String, deadline: ManifestArchiveDeadline): List[ProducerSession] = {
    // Owner path: (owner, digest) prefix; shared path: whole Producer kind plus the relation's ACL
    // prefixes. LiveSources restricts the rows to the same snapshot's SrcBy (own or all owners).
    val prefix = if (access.shared) "" else ProducerRow.prefix(access.reader, producer)
    val digest = if (!access.shared) "1" else "splitByChar('/', key)[2] = {digest:String}"
    val text = s"""SELECT substring(key,-36) AS session, ${access.raw(access.encoded("key"))} AS owner, s2 AS subagent, n1 AS has_subagent
      FROM carrying WHERE s1 = {producer:String} AND $digest AND ${access.admission("key", indexed = false)}
      ORDER BY session ASC LIMIT {lookup_rows:UInt64}"""
    val parameters = List("producer" -> Parameter.Text(producer), "lookup_rows" -> Parameter.Whole(SessionScopePolicy.resolutionRows.toLong)) ++
      access.parameters ++ Option.when(access.shared)("digest" -> Parameter.Text(ProducerRow.digest(producer)))
    val millis = deadline.leftNanos.nanos.toMillis
    if (millis <= 0L) throw DomainError("deadline", "Archive producer lookup deadline exceeded")
    view.select(SnapshotQuery(text, SnapshotTable("carrying", Producer.name, prefix) :: access.tables(indexed = false),
      parameters, Some(millis.millis))) { row =>
      val id = Stored.id(Producer, row.text("session"))
      val subagent = row.whole("has_subagent") match {
        case 0L => None
        case 1L => Some(row.text("subagent"))
        case _ => Stored.broken(Producer)
      }
      ProducerSession(id, row.text("owner"), subagent)
    }.toList
  }
}
