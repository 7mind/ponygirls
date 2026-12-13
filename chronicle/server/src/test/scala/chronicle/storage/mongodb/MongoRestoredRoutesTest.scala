package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import PiecesPreparationContract.{Marker, Owner}

final class MongoRestoredRoutesTest extends munit.FunSuite with ClauseSearchFixtures {
  private def coded[A](read: => A): Either[String, A] = try Right(read) catch { case e: DomainError => Left(e.code) }
  private def query(word: String) = SearchQuery(word, SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)

  test("the installed earlier-space receipt serves through all three routes") {
    MongoHeldSwitchFixture.planted("serving three routes", 1) { (c, _) =>
      import MongoHeldFixture.{catalog, newer}
      import MongoHeldSwitchFixture.{lane, prepared}
      val storage = c.storage
      val view = storage.session(Owner, c.id).view
      val restore = lane(c)
      val receipt = new HeldRestoreSwitch(restore).install(prepared(restore, c.id))
      assertEquals(MongoHeldSwitchFixture.head(c), Some(receipt.head))
      val search = storage.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock)
      val archive = ManifestArchiveMongoDoorAdapter.door(storage, newer, catalog.preferred)
      val asked = card(s"mode:lexical $Marker")
      def views(result: ArchiveResult): List[Option[ContentView]] = result.rows.map(_.matchedView)
      assertEquals(
        (coded(search.search(Owner, query(Marker), None).hits.map(_.session.view)),
          coded(views(listed(archive, asked, Owner))), coded(views(searched(archive, asked, Owner).page))),
        (Right(List(view)), Right(List(Some(view))), Right(List(Some(view)))))
    }
  }
}
