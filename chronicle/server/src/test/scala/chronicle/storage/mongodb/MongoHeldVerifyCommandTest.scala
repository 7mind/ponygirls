package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import ponygirls.auth.IndexingChoice
import ponygirls.mongodb.Doc
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoHeldVerifyCommandTest extends munit.FunSuite {
  import HeldSearchVerify.{Address, Finding, Step}
  import HeldSearchVerify.Result.*
  import MongoHeldVerifyFixture.*

  /** The width of one restore page: a publication of one slot more has a second stored range. */
  private val Page = 128
  /** The legacy census admits PostingRows words in the whole database, so the donor (Page + 1) leaves room for these. */
  private val Held = 100
  private val Ordinary = 20

  test("the held command does not certify a stored range past the count of an ordinary or a restored token") {
    timed("mixed command and tails") {
      planted(Held, Page + 1) { (on, ids) =>
        val Vector(held, donor) = ids: @unchecked
        val restored = install(on, held)
        // A donor one slot past a restore page has a native range that starts at the page's end, beyond the
        // count of the others. Transplant the BSON row under each destination's opaque token; the test does not
        // encode a range key or change either head.
        val additional = install(on, donor)
        val source = additional.head.pin.id
        val tails = on.db.db.rows(MongoRetrieval.Staged).filter(row => row.containsKey("summary") &&
          row.getString("_id").getValue.contains(source) && row.getInt32("first").getValue == Page)
        assertEquals(tails.size, 1)
        started(on.db, earlier) { back =>
          back.preference(IndexingChoice.Enable)
          val ordinary = publish(back.storage, earlier, Ordinary)(run => run())
          val normal = back.head(ordinary).get
          val headers = back.index(_.manifestRecords(None, 8))
          back.storage.writing { unit =>
            val rows = unit.in(MongoRetrieval.Staged)
            Vector(restored.head.pin.id, normal.pin.id).foreach { token =>
              val tail = tails.head.clone()
              tail.put("_id", Doc.text(tail.getString("_id").getValue.replace(source, token)))
              rows.insert(tail)
            }
          }
          assertEquals(back.index(_.manifestRecords(None, 8)), headers)
          val before = back.snapshot
          val (clean, findings) = checked(back.command.verifyHeld)
          assert(!clean)
          val heldAt = Address.Publication(held.toString, None, Some(Held))
          val ordinaryAt = Address.Publication(ordinary.toString, None, Some(Ordinary))
          assert(findings.contains(Finding(heldAt, HeldResolvedPrefix)), findings.toString)
          assert(findings.contains(Finding(ordinaryAt, OrdinaryInstalled)), findings.toString)
          def unproved(at: Address, step: Step): Unit = assert(findings.exists(f => f.address == at && (f.result match {
            case Unproved(s, _) => s == step
            case _ => false
          })), findings.toString)
          unproved(heldAt, Step.Ranges)
          unproved(ordinaryAt, Step.Ranges)
          unproved(Address.Manifest(None), Step.ManifestSeek)
          assertEquals(back.snapshot, before)
        }
      }
    }
  }

  test("strict held reopen refuses bare-only state without laying out, adopting, or moving the head") {
    timed("bare command refusal") {
      MongoFixture { db =>
        val target = settings(db, earlier)
        val bare = db.storage(earlier)
        bare.start(ArchiveDeclaration.of(earlier, IndexProfileCatalog.current(earlier)), _ => ())
        val before = image(db, bare)
        val saved = MongoSearchReady.saved(target.endpoint, target.runtime).unsafeRunSync()
        val resolution = saved.resolve(EmbeddingResolution.declared(earlier, saved.adoption))
        val result = new MongoSearchCommands(target, resolution).verifyHeld(_ => fail("unprepared held command produced a finding"))
          .attempt.unsafeRunSync()
        assertEquals(result.left.toOption.collect { case e: DomainError => e.code }, Some("migration-required"))
        assertEquals(image(db, bare), before)
      }
    }
  }

  test("returning to the same profile invalidates later pages of an earlier saved occurrence") {
    timed("saved occurrence movement") {
      planted(0) { (on, ids) =>
        val id = ids.head
        val _ = install(on, id)
        val stale = on.lane
        assert(stale.read(Step.SourceSeek)(_.sources(None)).exists(_.id == id))
        started(on.db, earlier)(_ => ())
        started(on.db, later) { current =>
          val before = current.snapshot
          val failure = intercept[DomainError](stale.read(Step.Header)(_ => fail("stale reading reached its callback")))
          assertEquals(failure.code, "config")
          assert(current.lane.read(Step.Header)(_.source(id)).nonEmpty)
          assertEquals(current.snapshot, before)
        }
      }
    }
  }
}
