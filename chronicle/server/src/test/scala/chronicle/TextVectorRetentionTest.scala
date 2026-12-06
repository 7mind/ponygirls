package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import scala.util.Using

/** The retirement of search rows by the form of the retired generation's space
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R16, SV.R18): of the form `text` a unit deletes
  * the references of the chunks that it frees, each of which leaves its key in the queue; of the form `piece` it is
  * the unit of the release before the unit of the stored vectors (SV.R22, N7). On the suite's database, by the
  * worker's own retirement and by the maintenance's. */
final class TextVectorRetentionTest extends munit.FunSuite {
  import VectorRetentionFixtures.*

  test("N7: the retirements of a space of the form piece send the statements of the release before the unit: the unit of a superseded range and the unit of a replaced generation") { archive { f =>
    val recorded=new RecordedStatements
    Using.resource(Database.withFactory(f.config,IndexProfileCatalog.current(f.config),recorded)) { db =>
      val session=f.first("a",twoPassages(200,100)); drain(f.workerOver(new PostgresArchive(db,f.config)))
      f.revise("a",session,twoPassages(260,100)); drain(f.workerOver(new PostgresArchive(db,f.config)))
      val version=f.published("a",session)
      // A root replaces the lineage: every generation of it is retired.
      f.archive.retry("a",f.job(session)); drain(ModelFixtures.worker(new PostgresArchive(db,f.full),new Scripted,new Vectors,f.full,logstage.IzLogger()))
      assertNotEquals(f.published("a",session),version)
      val units=recorded.taken().map(PieceStatements.text).distinct.filter(_.contains("holding AS MATERIALIZED"))
      assertEquals(units.toSet,Set(PieceStatements.retireRange,PieceStatements.retireGeneration))
      assertEquals((f.queued,f.broken),(f.nothingQueued,Nil))
    }
  }}
}
