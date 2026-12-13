package chronicle.storage.mongodb

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.*
import scala.util.Using

private[mongodb] object MongoHeldFillFixture {
  def timed[A](name: String)(work: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try work finally println(f"MongoDB held fill $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  def joined[A](db: MongoFixture, configured: Config = Fixtures.config(), seam: UnitSeam = UnitSeam.none)
      (work: (MongoSearchStartup, MongoSearchStartup.Resolved) => A): A = {
    db.storage(configured).start(ArchiveDeclaration.of(configured, IndexProfileCatalog.current(configured)), _ => ())
    Using.resource(MongoSearchStartup.open(db.db.endpoint, configured, ServerSuite.Limits, seam = seam)) { startup =>
      def resolve(): MongoSearchStartup.Resolved = {
        val saved = startup.saved()
        saved.resolve(EmbeddingResolution.declared(configured, saved.adoption))
      }
      val _ = startup.start(resolve(), _ => ())
      ensure(startup.storage)
      work(startup, resolve())
    }
  }

  def earlierPair[A](work: (MongoHeldFixture.Case, MongoHeldFixture.Case) => A): A = MongoFixture { db =>
    import MongoHeldFixture.{config, vector}
    import PiecesPreparationContract.{Owner, claim, request, rows}
    val old = new MongoPiecesFixture.Case(db, config, IndexProfileCatalog.current(config))
    val ids = Vector(3, 2).map { count =>
      val id = old.archive.ingest(Owner, request(count, None, 0)).sessionId
      val held = claim(old, config)
      require(id == held.sessionId && old.withoutPreparation(old.archive.publishProblems(held, rows(held, 1, vector))))
      id -> old.archive.session(Owner, id).view.generationId.get
    }.sortBy(_._1.toString)
    transitioned(db, old, ids)(cases => work(cases.head, cases.last))
  }

  def carriedAppend[A](work: MongoHeldFixture.Case => A): A = timed("resumed carried append") { MongoFixture { db =>
    import MongoHeldFixture.{config, vector}
    val old = new MongoPiecesFixture.Case(db, config, IndexProfileCatalog.current(config))
    val line = new PiecesCarryFixture.Line(old, config, vector, Vector(126, 129), faithful = true)
    val root = line.next(1)
    require(old.withoutPreparation(old.archive.publishProblems(root, line.root(root, 126, Vector(0, 125)))))
    val next = line.next(2)
    require(old.withoutPreparation(old.archive.publishProblems(next, line.child(next, 129, Vector(0, 127), Vector.empty))))
    transitioned(db, old, Vector(line.session -> line.key.candidate))(cases => work(cases.head))
  }}

  private def transitioned[A](db: MongoFixture, old: MongoPiecesFixture.Case, ids: Vector[(UUID, UUID)])
      (work: Vector[MongoHeldFixture.Case] => A): A = {
    import MongoHeldFixture.{AfterCommit, Case, newer}
    val seam = new AfterCommit
    Using.resource(MongoSearchStartup.open(db.db.endpoint, newer, ServerSuite.Limits, seam = seam)) { startup =>
      def resolve(): MongoSearchStartup.Resolved = {
        val saved = startup.saved()
        saved.resolve(EmbeddingResolution.declared(newer, saved.adoption))
      }
      val _ = startup.start(resolve(), _ => ())
      ensure(startup.storage)
      val kept = resolve()
      val cases = ids.map((id, generation) => new Case(db.db.endpoint, old, startup, kept, seam, id, generation))
      work(cases)
    }
  }

  def ensure(storage: MongoStorage): Unit = storage.direct { native =>
    Vector(MongoPiecesJournalDocs.collection, MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)
      .foreach(c => native.ensure(c.name, c.indexes))
  }

  final case class Header(row: Option[SearchFill.Source], subject: HeldPiecesWork.Subject,
      proof: Option[HeldPiecesWork.Row], restore: Option[HeldRestoreJournal.Row], anchor: Option[StageToken],
      ordinary: Vector[PiecesPreparationJournal.Attempt] = Vector.empty)

  /** Header scripts only; no verifier steps or reads of legacy payload. The index point is from the real port. */
  def script(headers: () => Map[UUID, Header]): MongoHeldReading = new MongoHeldReading {
    def open(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved): HeldSearchVerify.Lane =
      new HeldSearchVerify.Lane {
        def read[A](step: HeldSearchVerify.Step)(work: HeldSearchVerify.Reading => A): A = {
          require(step == HeldSearchVerify.Step.Header)
          val snapshot = headers()
          storage.searchUnits.get.readForVerify { (unit, _, pieces, _) =>
            val _ = MongoSearchStartup.reopenOn(unit, resolution, catalog)
            work(new HeldSearchVerify.Reading {
              def index: RetrievalReads = pieces
              def sources(after: Option[UUID]): List[SearchFill.Source] = unexpected()
              def source(id: UUID): Option[SearchFill.Source] = snapshot(id).row
              def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] = unexpected()
              def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] =
                snapshot(key.session).ordinary.filter(_.key == key)
              def borrow[B](id: UUID)(use: (HeldPiecesWork.View, HeldRestoreJournal.Reader) => B): B = {
                val frame = snapshot(id)
                use(new HeldPiecesWork.View {
                  def subject(): HeldPiecesWork.Subject = frame.subject
                  def checkpoint(): Option[HeldPiecesWork.Row] = frame.proof
                  def erase(): Unit = unexpected()
                  def save(row: HeldPiecesWork.Row): Unit = unexpected()
                  def intervals(b: HeldPiecesProof.Binding, after: Long, limit: Int): Option[Long] = unexpected()
                  def pieces(b: HeldPiecesProof.Binding, first: Int, limit: Int): Vector[RestorePiece] = unexpected()
                  def tags(b: HeldPiecesProof.Binding, locator: String, limit: Int): Vector[(ProjectionAttribute, String)] = unexpected()
                  def afterTag(b: HeldPiecesProof.Binding, after: Option[String], limit: Int): Vector[ProjectionAttribute] = unexpected()
                }, new HeldRestoreJournal.Reader {
                  def current: Option[HeldRestoreJournal.Row] = frame.restore
                  def anchor(life: Incarnation, version: String): Option[StageToken] =
                    frame.anchor.filter(t => t.incarnation == life && t.version == version)
                })
              }
            })
          }
        }
      }
  }

  private def unexpected(): Nothing = throw new AssertionError("unexpected held reader call in Header script")
}
