package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import ponygirls.mongodb.{Doc, Stored, WriteUnit}

final class MongoPublicationPiecesTest extends PublicationPiecesContract(MongoPublicationPiecesTest.Backend)

private object MongoPublicationPiecesTest {
  object Backend extends PublicationPiecesContract.Backend {
    val forms = List(SpaceForm.Piece)
    def use(config: Config, form: SpaceForm)(work: PublicationPiecesContract.Fixture => Unit): Unit = MongoFixture { fixture =>
      require(form == SpaceForm.Piece)
      var refuse = false
      val seam = new UnitSeam {
        def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
          if (refuse && name == Units.PublishSwitch) throw new Publication.Lapsed
          work(unit)
        }
        def left(name: String): Unit = ()
        def part(part: StagedPart): Unit = ()
      }
      val storage = fixture.storage(fixture.store(), config, Limits.production, seam)
      storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
      work(new PublicationPiecesContract.Fixture {
        def archive: SessionArchive & SessionReads = storage
        def read[A](work: PublicationPieces => A): A = storage.reading(unit => work(new MongoPublicationPieces(unit, storage.standing(unit, _))))
        def stop(claim: Claim, rows: ProblemRows): Boolean = {
          refuse = true
          try archive.publishProblems(claim, rows) finally refuse = false
        }
        def sweep(): Unit = storage.maintenance.sweepStaged.unsafeRunSync()
        def legacy(plan: PublicationPieces.Plan): Vector[PublicationPieces.Piece] = storage.reading { unit =>
          val gen = Generations.get(unit, plan.publication.generation).get
          Runs.ordinals(gen.holds.piece, 0, gen.pieces).flatMap { run =>
            Generations.members(unit, gen, run.lo._2, run.hi._2).map { piece =>
              val vector = piece.vector.get.iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector
              PublicationPieces.piece(piece.ordinal, run.origin, piece.ordinal, Some(piece.ordinal), piece.chunk, PublicationPieces.VectorBits.Piece(vector))
            }
          }
        }
        def damaged[A](absent: UUID, zero: UUID)(work: PublicationPieces => A): A = {
          val collection = SearchDocs.vectors
          val words = fixture.db.rows(SearchDocs.words.name).map(Stored(SearchDocs.words.name, _))
          def key(id: UUID): String = words.find(_.text(SearchEntry.Id) == id.toString).get.id
          val saved = storage.writing { unit =>
            val a = collection.in(unit).get(key(absent)).get
            val z = collection.in(unit).get(key(zero)).get
            collection.in(unit).delete(key(absent))
            val changed = z.clone()
            changed.put(SearchDocs.Embedding, Doc.vector(Array.fill(config.embedding.dimensions)(0.0f)))
            collection.in(unit).put(changed)
            Vector(a, z)
          }
          try read(work) finally storage.writing(unit => saved.foreach(collection.in(unit).put))
        }
      })
    }
  }
}
