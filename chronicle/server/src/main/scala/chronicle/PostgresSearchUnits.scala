package chronicle

import java.sql.Connection
import ponygirls.auth.{IndexingPolicy,IndexingService}
import ponygirls.retrieval.{AdmissionEdge,CollectionBacklog,ManifestCollection,RetrievalReads,RetrievalUnit}
import ponygirls.retrieval.postgres.{ManifestNamespace,ManifestRankScan,PostgresRetrieval}

private[chronicle] final class PostgresSearchUnits(db: Database,indexing: IndexingPolicy,afterMutation: (String,String) => Unit) extends SearchUnits {
  def this(db: Database,indexing: IndexingPolicy) = this(db,indexing,(_,_) => ())
  private val accounts=new PostgresAccountUnits(db)
  private val control=Some(IndexingService.Chronicle -> indexing)
  private[chronicle] val publicationProfile=SearchUnits.profile(db.profiles.preferred)
  private val pieces=PostgresRetrieval.manifest(SessionProjection.piecesNamespace,Some(publicationProfile),SearchPolicy.candidatesPerLeg,control)
  private lazy val approximatePieces=PostgresRetrieval.manifest(SessionProjection.piecesNamespace,Some(publicationProfile),
    SearchPolicy.candidatesPerLeg,control,ManifestRankScan.Approximate)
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
  private[chronicle] def readJoined[A](work: (Connection,AccountReading,RetrievalReads,RetrievalReads) => A): A =
    readAfter(pieces,_ => ())(work)

  private[chronicle] def readSearchJoined[A](scan: SearchDoor.Scan)(work: (Connection,AccountReading,RetrievalReads,RetrievalReads) => A): A = {
    val selected=scan match {
      case SearchDoor.Scan.Exact => pieces
      case SearchDoor.Scan.Approximate => approximatePieces
    }
    readAfter(selected,_ => ())(work)
  }

  private[chronicle] def observePublicationSwitch[A](work: (Connection,RetrievalReads) => A): A =
    readAfter(pieces,c => {
      // Startup upgrades the jobs relation before locking sources or the security epoch. Take both relations
      // before the epoch snapshot, and do not wait if startup is already holding either of them.
      Sql.exec(c,"LOCK TABLE ch_jobs IN ACCESS SHARE MODE NOWAIT")
      Sql.exec(c,"LOCK TABLE ch_sources IN ROW SHARE MODE NOWAIT")
      ()
    })((c,_,pieces,_) => work(c,pieces))

  private def readAfter[A](readPieces: PostgresRetrieval,beforeSnapshot: Connection => Unit)(work: (Connection,AccountReading,RetrievalReads,RetrievalReads) => A): A = {
    val (answer,observed)=db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      beforeSnapshot(c)
      // Neither setting isolation nor acquiring relation locks establishes the snapshot; the epoch query does.
      val observed=IndexedRead.epoch(c)
      val answer=SearchUnitsViews.scoped(scope => work(c,scope.readAccount(accounts.reading(c)),scope.reads(readPieces.reads(c)),scope.reads(heads.reads(c))))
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
    jointWrite { (c,views,scope) =>
      val (pieces,heads)=views()
      val account=accounts.joined(c,fact => scope.mutate { fact.write(pieces); fact.write(heads) })
      work(c,scope.writeAccount(account),pieces,heads)
    }

  /** The fill compares Chronicle and Manifest from the same snapshot. It is not a reader-authorized delivery. */
  private[chronicle] def readForFill[A](work: (Connection,RetrievalReads,RetrievalReads) => A): A = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    c.setReadOnly(true)
    SearchUnitsViews.scoped(scope => work(c,scope.reads(pieces.reads(c)),scope.reads(heads.reads(c))))
  }

  private[chronicle] def writePublicationJoined[A](work: (Connection,AccountReading,RetrievalUnit,RetrievalUnit) => A): A =
    // The pool starts in READ COMMITTED; the extended lane has already set its local timeout. The JDBC driver
    // cannot set the isolation again once that statement has started the transaction.
    db.publication(c => jointOn(c) { (connection,views,scope) =>
      val (pieces,heads)=views()
      work(connection,scope.readAccount(accounts.reading(connection)),pieces,heads)
    })

  private[chronicle] def writeAdmission[A](work: (Connection,AccountAdmission.Pending) => A): A =
    writeOwner((c,pending) => work(c,pending.admission))

  private[chronicle] def writeOwner[A](work: (Connection,PiecesPurge.Pending) => A): A = AccountAdmission.boundary {
    jointWrite { (c,views,_) =>
      val pending=new PiecesPurge.Pending
      val answer=work(c,pending)
      pending.flush(views())
      answer
    }
  }

  /** Last action in the start's first transaction, after installation of the directory. */
  private[chronicle] def reconcileAdmission(c: Connection): Unit = AccountAdmission.boundary {
    jointOn(c) { (_,views,_) =>
      val enabled=Sql.rows(c,"SELECT id FROM ch_users WHERE enabled")(_.getString(1)).toSet
      val edges=Sql.rows(c,"SELECT user_id,group_id::text FROM ch_members")(r => AdmissionEdge(r.getString(1),r.getString(2))).toSet
      val (pieces,heads)=views()
      AccountAdmission.reconcile(enabled,edges,pieces,heads)
    }
  }

  private[chronicle] def writeSweepJoined[A](lockWait: scala.concurrent.duration.FiniteDuration)(work: (Connection,RetrievalUnit) => A): Option[A] =
    db.trySweepTransaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
      import ponygirls.runtime.ServerTimeout
      Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Lock),lockWait.toMillis)
      jointOn(c) { (_,views,_) =>
        val (pieces,_)=views()
        work(c,pieces)
      }
    }

  private[chronicle] def writePrune[A](lockWait: scala.concurrent.duration.FiniteDuration)(work: Connection => A): Option[A] =
    db.trySweepTransaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
      import ponygirls.runtime.ServerTimeout
      Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Lock),lockWait.toMillis)
      work(c)
    }

  private[chronicle] def collectIndexStep(namespace: PiecesCollection.Namespace): ManifestCollection = jointWrite { (c,views,_) =>
    // Only collectors take this namespace lock. Take it before reading the cursor so replicas cannot
    // count a replay twice. The adapter may then take a source gate; take no Chronicle lock after that.
    Sql.one(c,"SELECT pg_advisory_xact_lock(hashtextextended(?,0))",s"chronicle:index-collection:${namespace.label}")(_ => ())
    val (pieces,heads)=views()
    val index=namespace match {
      case PiecesCollection.Namespace.Pieces => pieces
      case PiecesCollection.Namespace.Heads => heads
    }
    index.collectManifest(index.collectionCheckpoint)
  }

  private[chronicle] def collectionBacklog(namespace: PiecesCollection.Namespace): CollectionBacklog = db.transaction { c =>
    c.setReadOnly(true)
    val index=namespace match {
      case PiecesCollection.Namespace.Pieces => pieces
      case PiecesCollection.Namespace.Heads => heads
    }
    index.reads(c).collectionBacklog
  }

  private def jointWrite[A](work: (Connection,() => (RetrievalUnit,RetrievalUnit),SearchUnitsViews.Scope) => A): A = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
    jointOn(c)(work)
  }

  private def jointOn[A](c: Connection)(work: (Connection,() => (RetrievalUnit,RetrievalUnit),SearchUnitsViews.Scope) => A): A =
    PostgresRetrieval.joint(c,List(pieces,heads)) { joint =>
      SearchUnitsViews.scoped { scope =>
        def views() = (scope.writes(joint.view(pieces),op => afterMutation(SessionProjection.piecesNamespace,op)),
          scope.writes(joint.view(heads),op => afterMutation(SessionProjection.headsNamespace,op)))
        work(c,() => views(),scope)
      }
    }

  private[chronicle] def readCandidate[A](work: (Connection,PublicationPieces,RetrievalReads,
    PiecesPreparationJournal.Key => Option[PiecesPreparationJournal.Attempt]) => A): A = db.maintenance.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    c.setReadOnly(true)
    Sql.exec(c,"LOCK TABLE ch_jobs IN ACCESS SHARE MODE")
    val reader=new PostgresPublicationPieces(c)
    reader.lockTables()
    SearchUnitsViews.scoped(scope => work(c,reader,scope.reads(pieces.reads(c)),new PostgresPiecesPreparation(c).latest))
  }

  private[chronicle] def readPiecesFill[A](work: (Connection,PostgresPublicationPieces,RetrievalReads) => A): A = db.transaction { c =>
    c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    val reader=new PostgresPublicationPieces(c)
    reader.lockTables()
    // This maintenance read delivers no indexed content. The write units recheck authority under their own locks.
    SearchUnitsViews.scoped(scope => work(c,reader,scope.reads(pieces.reads(c))))
  }
}
