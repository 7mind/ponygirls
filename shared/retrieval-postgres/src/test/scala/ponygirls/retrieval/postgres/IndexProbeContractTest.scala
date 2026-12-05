package ponygirls.retrieval.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.sql.{Connection,DriverManager,SQLException}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*
import scala.util.Using

/** The probe's contract on PostgreSQL (`PostgresRetrieval.probe`), and what only PostgreSQL has of it: the statement
  * timeout of the probe's transaction, a statement that the database ends at the probe's deadline, and a source
  * whose job's row is not there. */
class PostgresIndexProbeContract extends IndexProbeContract with OnPostgres {
  import ControlledFixtures.{profile,refusal,source}
  private val At=Instant.parse("2100-01-01T00:00:00Z")
  private def tx[A](run: Connection => A): A = PostgresBackend.tx(run)
  /** SQLSTATE `query_canceled`: what PostgreSQL answers a statement that ran out of its statement timeout. */
  private val QueryCancelled = "57014"
  /** How long the transaction that holds a table may stay open: far beyond the deadline the case is about. */
  private val HolderBackstopMillis = 60000
  /** An index in a schema of its own, first on the search path of its transactions and dropped afterwards: its
    * tables are no other suite's, so a case can hold one of them. */
  private final class Scoped(val schema: String) {
    def tx[A](run: Connection => A): A = PostgresBackend.tx { c => Jdbc.exec(c,s"SET LOCAL search_path TO $schema,public"); run(c) }
    val transactions: RetrievalTransactions = new RetrievalTransactions {
      def transaction[A](run: Connection => A): IO[A] = IO.uncancelable(_ => IO.blocking(tx(run)))
    }
    val index=new PostgresRetrieval("controlled",Some(profile))
    tx(index.initialize)
  }
  private def inSchema[A](body: Scoped => A): A = {
    // The vector extension is in `public` before a schema comes first on a search path, and stays when that schema is dropped.
    tx(PostgresRetrieval.migrate)
    val schema="retrieval_probe_"+UUID.randomUUID().toString.replace("-","")
    tx(c => Jdbc.exec(c,s"CREATE SCHEMA $schema"))
    try body(new Scoped(schema)) finally tx(c => Jdbc.exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  test("IP: the probe tightens its transaction's statement timeout to the deadline it was made with and never loosens it; a deadline below a millisecond is config, and so is the state of an index without a profile") {
    val f=fixture()
    val index=PostgresBackend.adapter(f.namespace,Some(profile),None)
    val seen=new AtomicReference("")
    /** The transactions of a service whose statement timeout is `already`, where one is given: what the probe left of it is kept. */
    def under(already: Option[String]): RetrievalTransactions = new RetrievalTransactions {
      def transaction[A](run: Connection => A): IO[A] = IO.blocking(tx { c =>
        already.foreach(timeout => Jdbc.exec(c,s"SET LOCAL statement_timeout='$timeout'"))
        val out=run(c)
        seen.set(Jdbc.one(c,"SHOW statement_timeout")(_.getString(1)).get)
        out
      })
    }
    def probed(already: Option[String],deadline: FiniteDuration): String = { index.probe(under(already),IO.pure(At),deadline).state.unsafeRunSync(); seen.get }
    assertEquals((probed(None,1500.millis),probed(Some("10s"),1500.millis),probed(Some("200ms"),1500.millis)),("1500ms","1500ms","200ms"))
    List(Duration.Zero,999.micros).foreach(deadline => assertEquals(refusal(intercept[RetrievalError](index.probe(PostgresBackend.transactions,IO.pure(At),deadline))),"config",deadline.toString))
    assertEquals(refusal(intercept[RetrievalError](tx(c => PostgresBackend.adapter(f.namespace,None,None).indexState(c,At)))),"config")
  }
  test("IP: the database ends the probe's statement at the bound the probe was made with: while another transaction holds a table of it, the statement is cancelled when the bound has passed and not before (how long after is not asserted), and the probe fails; once nothing holds the statement, the same probe answers") {
    inSchema { scoped =>
      scoped.tx(c => scoped.index.put(c,source("held","alpha held",Set("reader"))))
      val Short=300.millis
      val probe=scoped.index.probe(scoped.transactions,IO.pure(At),Short)
      Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { holder =>
        holder.setAutoCommit(false)
        // Another transaction holds the sources' table: the probe's statement waits for it, and its time runs. The
        // database ends that transaction by itself after a minute, so that a statement which nothing cancels is
        // answered and fails the case, where it would wait for ever.
        Jdbc.exec(holder,s"SET LOCAL idle_in_transaction_session_timeout=$HolderBackstopMillis")
        Jdbc.exec(holder,s"LOCK TABLE ${scoped.schema}.pony_retrieval_sources IN ACCESS EXCLUSIVE MODE")
        val began=System.nanoTime()
        val failure=intercept[SQLException](probe.state.unsafeRunSync())
        val lasted=(System.nanoTime()-began).nanos
        assertEquals(failure.getSQLState,QueryCancelled)
        assert(lasted>=Short,lasted)
        holder.rollback()
      }
      assertEquals(probe.state.unsafeRunSync(),Some(IndexState(1,0,1,0)))
    }
  }
  test("IP: a source whose job's row is not there, which no call of the port leaves, is pending: nothing was returned by a failed attempt") {
    val f=fixture()
    f.index.put(source("jobless","alpha jobless",Set("reader")))
    val probe=f.probe(Some(profile),None,IO.pure(At),15.seconds)
    assertEquals(probe.state.unsafeRunSync(),Some(IndexState(1,0,1,0)))
    assertEquals(tx(c => Jdbc.exec(c,"DELETE FROM pony_retrieval_jobs WHERE namespace=?",Jdbc.key(f.namespace))),1)
    assertEquals(probe.state.unsafeRunSync(),Some(IndexState(1,0,1,0)))
  }
}
