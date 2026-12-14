package chronicle

import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.{Refusal, TransferFailure}
import PostgresFrozenTransferRead.{Ordered, Query, requireOrders}
import PostgresTransferFence.ReadSession
import java.sql.SQLException
import java.util.{HexFormat, UUID}

/** Read only, on the connection holding the freeze's table locks. A page is bounded, not the walk:
  * proving absence takes every object and tail, including finished IDs and still-readable prefixes.
  */
private[chronicle] object PostgresTransferRootObligations {
  private val Objects = "ch_file_objects"
  private val Tails = "ch_file_tails"
  private val Sources = "ch_file_sources"
  private val PageRows = 128
  private val orders = Vector(Ordered(Objects,Vector("object_id")),Ordered(Tails,Vector("tail")),Ordered(Sources,Vector("source")))

  private[chronicle] def objects(table: String,binding: String,after: Option[String]): Query = {
    val seek = if (after.isDefined) " WHERE o.object_id>pg_catalog.decode(?,'hex')" else ""
    Query(s"""SELECT pg_catalog.encode(o.object_id,'hex'),o.tail IS NULL,o.erased,o.ticket IS NOT NULL,
      o.reservation_binding=pg_catalog.decode(?,'hex') FROM ONLY $table o$seek ORDER BY o.object_id LIMIT ?""",
      Seq(binding) ++ after.toList :+ PageRows)
  }
  private[chronicle] def tails(table: String,sources: String,binding: String,after: Option[UUID]): Query = {
    val seek = if (after.isDefined) " WHERE t.tail>?" else ""
    // A scalar lookup on the unique source key. Never restrict the driving page by collectibility:
    // one hundred clean tails followed by a collectible one must not look like exhaustion.
    Query(s"""SELECT t.tail,t.state,t.clean<t.frontier,(SELECT CASE WHEN s.binding<>pg_catalog.decode(?,'hex') THEN -1 WHEN s.retired THEN 1 ELSE 0 END
      FROM ONLY $sources s WHERE s.source=t.source) FROM ONLY $table t$seek ORDER BY t.tail LIMIT ?""",
      Seq[Sql.Param](binding) ++ after.toList :+ PageRows)
  }

  def requireClear(s: ReadSession,root: RootBinding): Unit = try {
    // Never interpret a policy-filtered empty page as proof that no obligation exists.
    Sql.exec(s.connection,"SET LOCAL row_security TO off")
    requireOrders(s,orders)
    val b = HexFormat.of().formatHex(root.encode)
    val o = s.table(Objects); val t = s.table(Tails); val src = s.table(Sources)
    // A unique seek order alone need not cover NULL: a null key beyond a full page never
    // satisfies key > last. Require the two driving keys to be the non-null primary keys.
    val covered = Sql.one(s.connection,"""SELECT NOT EXISTS (
      SELECT FROM (VALUES (?::pg_catalog.regclass,'object_id'),(?::pg_catalog.regclass,'tail')) AS k(rel,col)
      WHERE NOT EXISTS (SELECT FROM pg_catalog.pg_index i JOIN pg_catalog.pg_attribute a
        ON a.attrelid=i.indrelid AND a.attnum=i.indkey[0]
        WHERE i.indrelid=k.rel AND i.indisprimary AND i.indisvalid AND i.indisready AND i.indnkeyatts=1
          AND a.attname=k.col::pg_catalog.name AND a.attnotnull AND NOT a.attisdropped))""",o,t)(_.getBoolean(1))
    if (!covered.contains(true)) throw TransferFailure(Refusal.SourceLayout)
    def walk[A](page: Option[A] => List[A]): Unit = {
      var after = Option.empty[A]
      var done = false
      while (!done) {
        after = page(after).lastOption
        done = after.isEmpty
      }
    }
    walk[String] { after =>
      val q = objects(o,b,after)
      Sql.rows(s.connection,q.sql,q.args*) { r =>
        val unnamed = r.getBoolean(2)
        if (unnamed && !r.getBoolean(5)) throw TransferFailure(Refusal.Placement)
        if (!r.getBoolean(3)) {
          if (unnamed) throw TransferFailure(Refusal.UnnamedErasePending)
          if (r.getBoolean(4)) throw TransferFailure(Refusal.NamedErasePending)
        }
        r.getString(1)
      }
    }
    walk[UUID] { after =>
      val q = tails(t,src,b,after)
      Sql.rows(s.connection,q.sql,q.args*) { r =>
        val source = r.getInt(4)
        val missing = r.wasNull()
        if (source < 0) throw TransferFailure(Refusal.Placement)
        r.getString(2) match {
          case "private" => throw TransferFailure(Refusal.PrivateFileTail)
          case state @ ("published" | "retired") =>
            if (missing) throw TransferFailure(Refusal.SourceLayout)
            if (r.getBoolean(3) && (source == 1 || state == "retired")) throw TransferFailure(Refusal.RetiredFileRange)
          case _ => throw TransferFailure(Refusal.SourceLayout)
        }
        r.getObject(1,classOf[UUID])
      }
    }
  } catch {
    case e: SQLException if Set("42501","42703","42804","42883")(e.getSQLState) => throw TransferFailure(Refusal.SourceLayout)
  }
}
