package chronicle

import java.sql.Connection
import ponygirls.auth.{IndexingPolicy,IndexingService}
import ponygirls.retrieval.{RetrievalReads,RetrievalUnit}
import ponygirls.retrieval.postgres.{ManifestNamespace,PostgresRetrieval}

private[chronicle] final class PostgresSearchUnits(db: Database,indexing: IndexingPolicy,afterMutation: (String,String) => Unit) extends SearchUnits {
  def this(db: Database,indexing: IndexingPolicy) = this(db,indexing,(_,_) => ())
  private val accounts=new PostgresAccountUnits(db)
  private val control=Some(IndexingService.Chronicle -> indexing)
  private[chronicle] val publicationProfile=SearchUnits.profile(db.profiles.preferred)
  private val pieces=PostgresRetrieval.manifest(SessionProjection.piecesNamespace,Some(publicationProfile),SearchPolicy.candidatesPerLeg,control)
  private val heads=PostgresRetrieval.manifest(SessionProjection.headsNamespace,None,SearchPolicy.candidatesPerLeg,control)

  /** Explicit setup on a caller's transaction; constructing the seam opens no connection. */
  private[chronicle] def initialize(c: Connection): Unit = {
    pieces.initialize(c)
    heads.initialize(c)
    // Profileless initialization only checks the rule; don't leave the namespace guard to the first ingest.
    ManifestNamespace.bind(c,heads)
  }

  def read[A](work: (AccountReading,RetrievalReads,RetrievalReads) => A): A =
    readJoined((_,account,pieces,heads) => work(account,pieces,heads))
  private[chronicle] def readJoined[A](work: (Connection,AccountReading,RetrievalReads,RetrievalReads) => A): A = {
    val (answer,observed)=db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      // Setting the isolation level does not establish a PostgreSQL snapshot; the epoch query does.
      val observed=IndexedRead.epoch(c)
      val answer=SearchUnitsViews.scoped(scope => work(c,scope.readAccount(accounts.reading(c)),scope.reads(pieces.reads(c)),scope.reads(heads.reads(c))))
      (answer,observed)
    }
    IndexedRead.verify(db,observed)
    answer
  }

  def write[A](work: (AccountUnit,RetrievalUnit,RetrievalUnit) => A): A =
    writeJoined((_,account,pieces,heads) => work(account,pieces,heads))
  /** When switching a head or publication, take owner target and preference locks before Chronicle's source and job
    * locks, and those before retrieval guards. The caller knows the owner and takes the locks in this order. */
  private[chronicle] def writeJoined[A](work: (Connection,AccountUnit,RetrievalUnit,RetrievalUnit) => A): A =
    db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
      jointWrite(c) { (views,scope) =>
        val (pieces,heads)=views()
        val account=accounts.joined(c,fact => scope.mutate { fact.write(pieces); fact.write(heads) })
        work(c,scope.writeAccount(account),pieces,heads)
      }
    }

  private[chronicle] def writePublicationJoined[A](work: (Connection,AccountReading,RetrievalUnit,RetrievalUnit) => A): A =
    // The pool starts in READ COMMITTED; the extended lane has already set its local timeout. The JDBC driver
    // cannot set the isolation again once that statement has started the transaction.
    db.publication(c => jointWrite(c) { (views,scope) =>
      val (pieces,heads)=views()
      work(c,scope.readAccount(accounts.reading(c)),pieces,heads)
    })

  private[chronicle] def writeAdmission[A](work: (Connection,AccountAdmission.Pending) => A): A = AccountAdmission.boundary {
    db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
      jointWrite(c) { (views,_) =>
        val pending=new AccountAdmission.Pending
        val answer=work(c,pending)
        pending.flush(views())
        answer
      }
    }
  }

  private def jointWrite[A](c: Connection)(work: (() => (RetrievalUnit,RetrievalUnit),SearchUnitsViews.Scope) => A): A = {
    PostgresRetrieval.joint(c,List(pieces,heads)) { joint =>
      SearchUnitsViews.scoped { scope =>
        def views() = (scope.writes(joint.view(pieces),op => afterMutation(SessionProjection.piecesNamespace,op)),
          scope.writes(joint.view(heads),op => afterMutation(SessionProjection.headsNamespace,op)))
        work(() => views(),scope)
      }
    }
  }
}
