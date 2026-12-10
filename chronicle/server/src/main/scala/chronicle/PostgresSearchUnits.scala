package chronicle

import java.sql.Connection
import ponygirls.auth.{IndexingPolicy,IndexingService}
import ponygirls.retrieval.{RetrievalReads,RetrievalUnit}
import ponygirls.retrieval.postgres.PostgresRetrieval

private[chronicle] final class PostgresSearchUnits(db: Database,indexing: IndexingPolicy) extends SearchUnits {
  private val accounts=new PostgresAccountUnits(db)
  private val control=Some(IndexingService.Chronicle -> indexing)
  private val pieces=PostgresRetrieval.manifest(SessionProjection.piecesNamespace,Some(SearchUnits.profile(db.profiles.preferred)),SearchPolicy.candidatesPerLeg,control)
  private val heads=PostgresRetrieval.manifest(SessionProjection.headsNamespace,None,SearchPolicy.candidatesPerLeg,control)

  /** Explicit setup on a caller's transaction; constructing the seam opens no connection. */
  private[chronicle] def initialize(c: Connection): Unit = {
    pieces.initialize(c)
    heads.initialize(c)
  }

  def read[A](work: (AccountReading,RetrievalReads,RetrievalReads) => A): A =
    readJoined((_,account,pieces,heads) => work(account,pieces,heads))
  private[chronicle] def readJoined[A](work: (Connection,AccountReading,RetrievalReads,RetrievalReads) => A): A =
    IndexedRead.transaction(db) { c =>
      SearchUnitsViews.scoped(scope => work(c,accounts.reading(c),scope.reads(pieces.reads(c)),scope.reads(heads.reads(c))))
    }

  def write[A](work: (AccountUnit,RetrievalUnit,RetrievalUnit) => A): A =
    writeJoined((_,account,pieces,heads) => work(account,pieces,heads))
  private[chronicle] def writeJoined[A](work: (Connection,AccountUnit,RetrievalUnit,RetrievalUnit) => A): A = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
    PostgresRetrieval.joint(c,List(pieces,heads)) { joint =>
      SearchUnitsViews.scoped(scope => work(c,accounts.joined(c),scope.writes(joint.view(pieces)),scope.writes(joint.view(heads))))
    }
  }
}
