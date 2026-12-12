package ponygirls.retrieval.postgres

import cats.effect.IO
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection, ResultSet}
import ponygirls.retrieval.{RetrievalChecks, RetrievalError}
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.Using

/** Offline adoption of the lexical rule by a pre-v6 namespace. Does not alter any of the legacy evidence. */
object PostgresLexicalRebuild {
  import Jdbc.*

  private[postgres] val BatchRows = 256
  private[postgres] val BatchBodyBytes = 4 * 1024 * 1024
  // A larger legacy body is admitted alone, up to PostgreSQL's one-GiB varlena limit (less its header).
  private val MaxLegacyBodyBytes = (1 << 30) - 5

  final case class Progress(done: Long, total: Long, complete: Boolean)

  /** Call after schema migration commits and before serving, on transactions of READ COMMITTED isolation.
    * Stop all earlier binaries and workers first: they do not recognize the namespace marker. The marker's
    * row lock serializes concurrent rebuild batches. Committed lex_build values are the durable resume marks;
    * a keyset cursor avoids rescanning completed rows within one run. Callbacks run after transaction commit.
    * Progress is for the work outstanding at entry; competing starts may advance it to the total at completion. */
  def run(namespace: String, transactions: RetrievalTransactions)(progress: Progress => IO[Unit]): IO[Unit] = IO.defer {
    RetrievalChecks.text(namespace,128)
    val build = new Build(namespace)
    def loop(todo: Long, done: Long, tables: List[ChunkTable], after: Option[Key]): IO[Unit] = tables match {
      case Nil => transactions.transaction(build.finish).flatMap(_ => progress(Progress(todo,todo,true)))
      case table :: rest => transactions.transaction(c => build.batch(c,table,after)).flatMap {
        case None => loop(todo,done,rest,None)
        case Some((last,n)) => progress(Progress(done+n,todo,false)) *> loop(todo,done+n,tables,Some(last))
      }
    }
    transactions.transaction(build.begin).flatMap {
      case None => progress(Progress(0,0,true))
      case Some(todo) => loop(todo,0,Tables,None)
    }
  }

  /** One startup line, sent only once the namespace can serve. */
  def atStartup(namespace: String, transactions: RetrievalTransactions, reportEmpty: Boolean)(line: String => IO[Unit]): IO[Unit] =
    run(namespace,transactions) { p =>
      if(!p.complete) IO.unit
      else if(p.total==0) IO.whenA(reportEmpty)(line(s"$namespace lexical rebuild: no chunks to rebuild"))
      else line(s"$namespace lexical rebuild: ${p.done} of ${p.total} remaining chunks rebuilt")
    }

  private final case class Key(id: String, ordinal: Int)
  private final case class ChunkTable(name: String, publication: Boolean) {
    val keys = if(publication) "id" else "source_id,ordinal"
    private val slots = if(publication) "?" else "?,?"
    val pending = s"namespace=? AND lex_build IS NULL"
    def range(operator: String): String = s"AND ($keys) $operator ($slots)"
    def readKey(r: ResultSet): Key = Key(r.getString(1),if(publication) 0 else r.getInt(2))
    def args(key: Key): List[Value] = if(publication) List(key.id) else List(key.id,key.ordinal)
  }
  private val Tables = List(ChunkTable("pony_retrieval_head_chunks",false),ChunkTable("pony_retrieval_parked_chunks",false),ChunkTable("pony_retrieval_chunks",true))

  private final case class Marker(build: String, ready: Boolean)
  private final class Build(namespace: String) {
    private val ns = key(namespace)
    private val rule = LexicalRule.id
    private val missing = Tables.map(t => s"EXISTS(SELECT 1 FROM ${t.name} WHERE ${t.pending})").mkString(" OR ")
    private val params = Tables.map(_ => ns)
    private def covered(c: Connection): Boolean = one(c,s"SELECT NOT ($missing)",params*)(_.getBoolean(1)).contains(true)
    private def refusal = RetrievalError("config",s"cannot complete lexical rebuild in namespace $namespace: incompatible rule or incomplete coverage")
    private def consistent(ok: Boolean): Unit = if(!ok) throw refusal
    private def lock(c: Connection): Option[Marker] = {
      RetrievalChecks(!c.getAutoCommit && c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,
        "config","lexical rebuild requires read-committed caller transactions")
      one(c,"""SELECT build::text,ready,name=? AND revision=? AND spec_sha256=?
        FROM pony_retrieval_lex_rules WHERE namespace=? FOR UPDATE""",rule.name,rule.revision,rule.specSha256,ns) { r =>
        consistent(r.getBoolean(3)); Marker(r.getString(1),r.getBoolean(2))
      }
    }
    def begin(c: Connection): Option[Long] = {
      val held = lock(c).orElse {
        exec(c,s"""INSERT INTO pony_retrieval_lex_rules(namespace,name,revision,spec_sha256,ready)
          SELECT ?,?,?,?,false WHERE EXISTS(SELECT 1 FROM pony_retrieval_sources WHERE namespace=?) OR
            EXISTS(SELECT 1 FROM pony_retrieval_profiles WHERE namespace=?) OR $missing
          ON CONFLICT(namespace) DO NOTHING""",(List[Value](ns,rule.name,rule.revision,rule.specSha256,ns,ns)++params)*)
        lock(c)
      }
      held.flatMap { marker =>
        if(marker.ready) { consistent(covered(c)); None }
        else Some(Tables.map(t => one(c,s"SELECT count(*) FROM ${t.name} WHERE ${t.pending}",ns)(_.getLong(1)).get).sum)
      }
    }
    def batch(c: Connection, table: ChunkTable, after: Option[Key]): Option[(Key,Int)] = {
      val marker = lock(c).getOrElse(throw refusal)
      if(marker.ready) None
      else {
        val lower = after.fold("")(_ => table.range(">"))
        val args = ns :: after.toList.flatMap(table.args)
        // Counts and keys only: never transfer bodies outside the byte budget to the JVM.
        val candidates = rows(c,s"""SELECT ${table.keys},octet_length(body) AS size FROM ${table.name}
          WHERE ${table.pending} $lower ORDER BY ${table.keys} LIMIT ?""",(args :+ BatchRows)*) { r =>
          table.readKey(r) -> r.getInt("size")
        }
        var size = 0L
        val selected = candidates.iterator.zipWithIndex.takeWhile { case ((_,n),i) =>
          size += n
          n<=MaxLegacyBodyBytes && (i==0 || size<=BatchBodyBytes)
        }.map(_._1).toList
        consistent(candidates.isEmpty || selected.nonEmpty)
        selected.lastOption.map { (last,_) =>
          val read = s"SELECT ${table.keys},body FROM ${table.name} WHERE ${table.pending} $lower ${table.range("<=")} ORDER BY ${table.keys}"
          val sql = s"UPDATE ${table.name} SET (${LexicalColumns.columns})=(?::uuid,?,?,?,?,?,?,?,?) WHERE ${table.pending} ${table.range("=")}"
          val touched = Using.resource(c.prepareStatement(sql)) { update =>
            Using.resource(c.prepareStatement(read)) { body =>
              bind(body,args++table.args(last))
              Using.resource(body.executeQuery()) { result =>
                while(result.next()) {
                  val fields = Vector(UTF_8.newDecoder().decode(ByteBuffer.wrap(result.getBytes("body"))).toString)
                  bind(update,List[Value](marker.build)++LexicalColumns.values(fields)++List(ns)++table.args(table.readKey(result)))
                  update.addBatch()
                }
              }
            }
            update.executeBatch()
          }
          consistent(touched.length==selected.length && touched.forall(_==1))
          (last,touched.length)
        }
      }
    }
    def finish(c: Connection): Unit = {
      val held = lock(c)
      consistent(held.nonEmpty && covered(c))
      if(held.exists(!_.ready)) consistent(exec(c,"UPDATE pony_retrieval_lex_rules SET ready=true WHERE namespace=?",ns)==1)
    }
  }
}
