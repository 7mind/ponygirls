package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import io.circe.Json
import java.nio.file.{Files, Path}
import ponygirls.retrieval.ProjectionAttribute
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.*
import PostgresTransferFenceFixture.*

final class PostgresTransferReopenedStreamedBlocksTest extends munit.FunSuite {
  // The suite's one case plants 166 product messages (2,656 tags of 64 scalars each), prepares them in full,
  // closes, reopens and scans both attribute streams to the end of data. It completed in 22.780 s at a host
  // load of 62 to 70 (plant 5.3 s, prepare 16.7 s, reopen and scan 0.6 s). About three times that: 90 seconds
  // (owner decisions Q618 and Q619 of 13 December 2026).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(90, java.util.concurrent.TimeUnit.SECONDS)
  private val wide = Bounds.Production
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def withBase[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-preparation")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private def opened(db: Database, config: Config, fence: PostgresTransferFence, f: Frozen, base: Path): Resource[IO,PostgresTransferPreparation] =
    PostgresTransferPreparation.open(fence,f,base,db.profiles,config.indexingPolicy.defaultEnabled,None)
  private def scan(p: PostgresTransferPreparation,k: Kind,b: Bounds,after: Option[Cursor] = None): Vector[Record] = {
    val got = Vector.newBuilder[Record]
    var next = after
    var finished = false
    var pages = 0
    while (!finished) {
      val page = run(p.page(k,next,b))
      got ++= page.records
      next = page.next.map(c => decodeCursor(encodeCursor(c)))
      finished = next.isEmpty
      pages += 1
      assert(pages < 300,"fixture scan did not terminate")
    }
    got.result()
  }
  private def blockBytes(rows: Vector[Record], parent: Key, field: ValueField): Bytes =
    rows.collect { case b: Record.ValueBlock if b.parent == parent && b.field == field => b.bytes }.flatten

  test("the expected and independently installed attribute streams materialize the product pairs on the value grid") {
    val started = System.nanoTime()
    owned { f =>
      import ProblemPassages.{Decision, Part, Point}
      f.db.initialize()
      val archive = new PostgresArchive(f.db,f.config)
      // Each scalar expands to six canonical bytes; use distinct tags near the product's tag bound
      // rather than paying for extra pieces. The parent comparison doesn't need singleton framing.
      val count = 166
      val input = PublicationFixtures.request(List.tabulate(count)(i => PublicationFixtures.message(s"m$i",i,"x")))
      val session = archive.ingest("a",input).sessionId
      val claim = archive.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
      def tags(position: Int): List[String] = List.tabulate(ProblemPassages.maximumTags) { j =>
        val number = position*ProblemPassages.maximumTags+j
        val digits = Iterator.iterate(number)(_ / 7).take(5).map(n => (1 + n % 7).toChar).mkString
        digits + "\u0001"*(ProblemPassages.tagScalars-digits.length)
      }
      val rows = ProblemPublicationFixtures.build(claim,(window,_) => Decision(window.fragments.zipWithIndex.map { (part,i) =>
        Part(Point(i,0),Point(i+1,0),false,"recorded observation",tags(part.messagePosition))
      }))
      assert(archive.publishProblems(claim,ProblemsPublication.rows(rows)))
      val generation = archive.session("a",session).view.generationId.get
      val attrs = SessionProjection.publishedAttributes(SessionProjection.Publication(generation,1,None,input.metadata,
        List.tabulate(count)(tags).flatten)).sorted(using ProjectionAttribute.ordering)
      val expected = canonicalJson(Json.fromValues(attrs.map(p => Json.arr(Json.fromString(p.key.value),Json.fromString(p.value.value)))))
      assert(expected.size > BlockBytes)
      val fence = current(f.db)
      val frozen = run(fence.freeze(request()))
      val planted = System.nanoTime()
      withBase { base =>
        val kinds = Vector(Kind.IndexExpectation,Kind.IndexInstallation)
        val reference = Value.Blocked(ValueForm.SemanticJson,ValueRef(expected.size,Digest.hash(expected)))
        val use = opened(f.db,f.config,fence,frozen,base)
        val parents = run(use.use { p =>
          def record(k: Kind): IO[Vector[Record]] = p.recordParentsStep(k,wide).flatMap {
            case Some(page) if page.next.nonEmpty => record(k).map(page.records ++ _)
            case Some(page) => IO.pure(page.records)
            case None => IO.pure(Vector.empty)
          }
          p.prepareOrder *> record(kinds.head).flatMap { expectedRows =>
            record(kinds.last).flatMap { installedRows =>
              p.prepareForSeal(wide,wide).as((expectedRows ++ installedRows).filter { row =>
                values(row).contains(ValueField.Attributes -> reference)
              })
            }
          }
        })
        assertEquals(parents.map(_.kind),kinds)
        val prepared = System.nanoTime()
        run(use.use { p => IO {
          val blocks = scan(p,Kind.ValueBlock,wide)
          parents.foreach(r => assert(blockBytes(blocks,key(r),ValueField.Attributes) == expected))
        }})
        println(s"streamed transfer fixture ms: plant=${(planted-started)/1000000L} prepare=${(prepared-planted)/1000000L} reopen and blocks=${(System.nanoTime()-prepared)/1000000L}")
      }
    }
  }
}
