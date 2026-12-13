package chronicle

import java.nio.file.{Files,Path}
import java.sql.DriverManager
import scala.util.Using

/** Run `Test/runMain chronicle.SearchFillMeasurement` on a disposable runner-owned PostgreSQL cluster
  * with `pg_stat_statements` preloaded; no other suite should use the cluster during measurement. */
object SearchFillMeasurement {
  private val Dimensions=768
  private val LoadLimit=90.0

  def main(arguments: Array[String]): Unit = {
    Check(arguments.isEmpty,"test","search-fill measurement takes no arguments")
    val base=Fixtures.config()
    val config=base.copy(embedding=base.embedding.copy(dimensions=Dimensions))
    PostgresAdapter.database(config) { store =>
      val f=new SearchFillFixture.Fixture(store)
      val sizes=Vector.fill(250)(64)++Vector.fill(220)(160)++Vector.fill(30)(1024)
      println(s"MEASURE setup: ${sizes.size} sessions, ${sizes.sum} pieces")
      sizes.zipWithIndex.foreach { (count,session) =>
        val request=PublicationFixtures.request(List.tabulate(count)(i =>
          PublicationFixtures.message(s"n$i",i,s"original synthetic finding $session at slot $i")))
        val id=store.postgres.ingest("a",request).sessionId
        val claim=store.postgres.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
        require(claim.sessionId==id)
        val rows=PiecesPreparationContract.rows(claim,1,List.fill(Dimensions)(0.25))
        val varied=new ProblemRows {
          def parent: Option[PublicationParent]=rows.parent
          def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed=rows.passages(from)(write)
          def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit =
            rows.pieces(from,stored) { (step,parts) =>
              write(step,parts.map { part =>
                val rng=new java.util.Random((session.toLong<<32)|part.ordinal.toLong)
                part.copy(embedded=ProblemRows.Embedded.Accepted(Vector.fill(Dimensions)(rng.nextDouble()*2-1)))
              })
            }
        }
        require(f.legacy.publishProblems(claim,varied))
        f.drop(id)
        if((session+1)%25==0) println(s"MEASURE seeded ${session+1}")
      }
      Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Fixtures.databasePassword)) { c =>
        Using.resource(c.createStatement()) { sql =>
          sql.execute("CREATE EXTENSION pg_stat_statements")
          sql.execute("ANALYZE ch_lineage_segments; ANALYZE ch_sources; ANALYZE ch_generations")
          def row[A](query: String)(read: java.sql.ResultSet => A): A = Using.resource(sql.executeQuery(query)) { r => require(r.next()); read(r) }
          def wal(): String=row("SELECT pg_current_wal_insert_lsn()::text")(_.getString(1))
          def load(): Double=Files.readString(Path.of("/proc/loadavg")).takeWhile(_!=' ').toDouble
          val workMem=row("SHOW work_mem")(_.getString(1))
          val pieces=row("SELECT sum(pieces) FROM ch_generation_lineage l JOIN ch_sources s ON s.published=l.generation")(_.getLong(1))
          val intervals=row("SELECT count(*) FROM ch_lineage_segments")(_.getLong(1))
          val intervalPieces=row("SELECT count(*) FROM ch_lineage_segments WHERE kind='piece'")(_.getLong(1))
          println(s"MEASURE work_mem=$workMem pieces=$pieces intervals=$intervals intervalPieces=$intervalPieces load=${load()}")
          require(pieces==sizes.sum)
          Using.resource(sql.executeQuery("EXPLAIN (ANALYZE, BUFFERS) "+SearchFill.UnsafeLineages)) { r =>
            while(r.next()) println("MEASURE GATE "+r.getString(1))
          }
          val fixture=IdentityCases.json(config,IdentityCases.declared(config))
          IdentityCases.written(fixture) { path =>
            for((label,wanted) <- List("fill" -> "installed","rerun" -> "current")) {
              var startedLoad=load()
              while(startedLoad>LoadLimit) { Thread.sleep(5000); startedLoad=load() }
              sql.execute("SELECT pg_stat_statements_reset(dbid => (SELECT oid FROM pg_database WHERE datname=current_database()))")
              val from=wal()
              val started=System.nanoTime()
              val (exit,out,err)=IdentityCases.command("search-fill",path)
              val duration=(System.nanoTime()-started)/1e9
              val endLoad=load()
              val to=wal()
              Check(exit==0,"test",err.mkString("\n")+out)
              val result=SearchFillFixture.counted(true,out.linesIterator.toList)
              Check(result.values(wanted)==sizes.size && result.pieces(wanted)==sizes.size,"test","measurement did not reconcile the corpus")
              val bytes=Sql.one(c,"SELECT pg_wal_lsn_diff(?::pg_lsn,?::pg_lsn)",to,from)(_.getLong(1)).get
              val counts=row("""SELECT sum(calls) FILTER (WHERE upper(query) !~ '^(BEGIN|COMMIT|ROLLBACK|END)($| )'),
                sum(calls) FILTER (WHERE upper(query)='COMMIT'), sum(calls) FILTER (WHERE upper(query)='ROLLBACK')
                FROM pg_stat_statements WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database())
                AND query NOT LIKE '%pg_stat_statements%' AND query NOT LIKE '%pg_current_wal_insert_lsn%' AND query NOT LIKE '%pg_wal_lsn_diff%'""")(r =>
                (r.getLong(1),r.getLong(2),r.getLong(3)))
              println(s"MEASURE $label seconds=$duration statements=${counts._1} commits=${counts._2} rollbacks=${counts._3} walBytes=$bytes load=$startedLoad->$endLoad")
              println(out)
            }
          }
        }
      }
    }
  }
}
