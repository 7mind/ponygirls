package chronicle

import java.nio.file.{Files,Path}

/** Run with `Test/runMain chronicle.SearchFillMeasurement` on a disposable runner-owned database. The fixture
  * empties it before loading; the times include configuration, database wait, and the command's final report. */
object SearchFillMeasurement {
  private val Sessions = 2000
  private val ProductionSessions = 23700
  private val LoadLimit = 90.0

  def main(args: Array[String]): Unit = {
    Check(args.isEmpty,"test","search-fill measurement takes no arguments")
    SearchFillFixture.fixture { f =>
      (1 to Sessions).foreach(i => f.ingest("a",s"synthetic session $i"))
      f.db.transaction { c =>
        Sql.exec(c,"""TRUNCATE pony_retrieval_mf_lives,pony_retrieval_mf_versions,pony_retrieval_mf_stages,pony_retrieval_mf_parts,
          pony_retrieval_mf_verified,pony_retrieval_mf_descriptions,pony_retrieval_mf_pair_pages,pony_retrieval_mf_pairs,
          pony_retrieval_mf_heads,pony_retrieval_mf_queue,pony_retrieval_mf_checkpoint CASCADE""")
      }
      val config=IdentityCases.json(f.config,IdentityCases.declared(f.config))
      val memory=f.db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
      def load(): Double = Files.readString(Path.of("/proc/loadavg")).takeWhile(_!=' ').toDouble
      for (wanted <- List("installed","current")) {
        var observed=load()
        while(observed>LoadLimit) { Thread.sleep(5000); observed=load() }
        val start=System.nanoTime()
        val (exit,out,err)=SearchFillFixture.command(config)
        val seconds=(System.nanoTime()-start)/1e9
        Check(exit==0,"test",err.mkString("\n"))
        val counts=SearchFillFixture.counted(true,out.linesIterator.toList).values
        Check(counts(wanted)==Sessions && counts("examined")==Sessions,"test","measurement did not reconcile the corpus")
        println(out.linesIterator.toList.last)
        println(f"$wanted: $seconds%.3f s; work_mem=$memory; load=$observed%.2f; $ProductionSessions sessions projected ${seconds*ProductionSessions/Sessions}%.1f s")
      }
    }
  }
}
