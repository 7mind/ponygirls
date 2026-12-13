package chronicle.storage.mongodb

import chronicle.{Check, DomainError, IndexProfileCatalog, PiecesFill, PublicationPieces, SearchFill, SearchUnits, SearchVerify}
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import ponygirls.mongodb.{MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.{AdmissionEdge, RetrievalChecks, RetrievalError, RetrievalReads, RetrievalUnit, UnavailableReason}
import scala.collection.mutable.PriorityQueue

/** Dark, read-only verifier of the ordinary publication and search installation. */
private[mongodb] final class MongoSearchVerify(storage: MongoStorage, catalog: IndexProfileCatalog,
    requireCurrent: ReadUnit => Unit = _ => ()) extends SearchVerify.Lane {
  import MongoSearchVerify.*
  import SearchVerify.{Namespace, Reading}

  private val search = storage.searchUnits.getOrElse(throw new NotBuilt("search verify", None))
  private val preparation = storage.joinedPublication.get._1
  private val profile = search.publicationProfile
  require(profile == SearchUnits.profile(catalog.preferred) && catalog.knownProfiles == storage.knownProfiles,
    "search verify requires the dark assembly's executable catalog")

  def preflight(): Unit = search.readForVerify { (unit, _, pieces, heads) =>
    requireCurrent(unit)
    Layout.require(unit)
    MongoTransferJournal.guard(unit)
    val _ = unit.head
    catalog.profiles.foreach { expected =>
      val held = StoredProfile(expected.profile, expected.embedding.id, expected.policy.toString, expected.descriptor)
      val space = Registry.spaces.in(unit).get(expected.embedding.id).map(Registry.decodeSpace(_)._3)
      Check(Registry.get(unit, expected.profile).contains(held) && space.contains(expected.embedding.json),
        "config", "search verify requires the registered executable profiles")
    }
    // Low-level verifier fixtures may not use joined startup. The command separately requires explicit rules
    // and its exact installation on every read through requireCurrent.
    try {
      val _ = pieces.collectionCheckpoint
      val _ = heads.collectionCheckpoint
    } catch { case e: RetrievalError if e.code == "config" =>
      throw DomainError("migration-required", "search verify requires prepared Manifest retrieval")
    }
  }

  val accountOrder: Ordering[String] = Ordering.String.on(accountKey)
  override val edgeOrder: Ordering[AdmissionEdge] = Ordering.String.on(edgeKey)

  def read[A](work: Reading => A): A = search.readForVerify { (unit, native, pieces, heads) =>
    requireCurrent(unit)
    val journal = MongoPiecesJournal.read(native)
    work(new Reading {
      val publication: PublicationPieces = preparation.reader(unit)
      def sources(after: Option[UUID]): List[SearchFill.Source] = MongoSearchVerify.sources(unit, after)
      def source(id: UUID): Option[SearchFill.Source] = MongoSearchVerify.source(unit, id)
      def headDiffers(row: SearchFill.Source): Boolean = SearchFill.differs(row, pieces, heads)
      def expected(row: SearchFill.Source): PiecesFill.Expectation = {
        val live = MongoPublishedPiecesAuthority.read(storage, unit, row.id)
        PiecesFill.expected(row.id, PiecesFill.Authority(live, publication, profile, catalog, journal.history), RetrievalUnit.MaxManifestPieces)
      }
      def index(namespace: Namespace): RetrievalReads = namespace match {
        case Namespace.Heads => heads
        case Namespace.Pieces => pieces
      }
      def enabled(after: Option[String], limit: Int): Vector[String] =
        admissionPage(native, Users.collection, Seq("_id", "enabled"), after, limit, accountKey) { row =>
          val account = checkedAccount(Users.collection, "_id", row.id)
          Option.when(row.flag("enabled"))(account)
        }
      def memberships(after: Option[AdmissionEdge], limit: Int): Vector[AdmissionEdge] =
        admissionPage(native, Sharing.members, Seq("_id", "user", "group"), after, limit, edgeKey) { row =>
          val account = checkedAccount(Sharing.members, "user", row.text("user"))
          val group = StoredKeys.id(Sharing.members, "group", row.text("group"))
          if (row.id != Sharing.memberKey(group, account)) throw MongoFailure.stored(Sharing.members.name, "_id")
          Some(AdmissionEdge(account, group.toString))
        }
    })
  }
}

private[mongodb] object MongoSearchVerify {
  /** Per authority table, per snapshot, including disabled users and rows before the encoded cursor. */
  val AdmissionCensusRows = 2048

  private val base64 = Base64.getUrlEncoder.withoutPadding()
  private def accountKey(account: String): String = base64.encodeToString(account.getBytes(UTF_8))
  // Match AdmissionRead's whole _id suffix in simple collation. A prefix is not a tuple component:
  // '-' can sort before the separator '/', and therefore before the shorter account's edge.
  private def edgeKey(edge: AdmissionEdge): String = s"${accountKey(edge.account)}/${accountKey(edge.group)}"

  def sources(unit: ReadUnit, after: Option[UUID]): List[SearchFill.Source] = {
    val seek = after.fold(Filters.empty())(id => Filters.gt("_id", id.toString))
    Sources.collection.in(unit).all(Query(seek).sorted(ContentRows.ascending).hinted(ContentRows.ascending)
      .limited(SearchVerify.SourcePage)).iterator.map(Sources.source).map(toSource).toList
  }
  def source(unit: ReadUnit, id: UUID): Option[SearchFill.Source] = Sources.get(unit, id).map(toSource)

  private def toSource(row: StoredSource): SearchFill.Source =
    SearchFill.Source(row.id, row.owner, row.key, row.head, row.tombstone, row.published.map(_.generation))

  private def checkedAccount(collection: Collection, field: String, account: String): String = {
    if (account.isEmpty || !RetrievalChecks.idWithinBound(account)) throw MongoFailure.stored(collection.name, field)
    account
  }

  /** Neither authority table's native index orders by the adapter's encoded cursor. Scan a bounded census
    * on this page's snapshot; retain just the least `limit` keys past the seek. The extra native row proves
    * overflow, never EOF, even if none of the rows is eligible past the seek. */
  private def admissionPage[A](native: SearchNative.Reading, collection: Collection, fields: Seq[String], after: Option[A],
      limit: Int, key: A => String)(decode: Stored => Option[A]): Vector[A] = {
    require(limit > 0 && limit <= SearchVerify.AdmissionRows)
    val past = after.map(key)
    val least = PriorityQueue.empty[(String, A)](using Ordering.String.on[(String, A)](_._1))
    val query = Query.all.projected(ContentRows.only(fields*)).hinted(ContentRows.ascending).limited(AdmissionCensusRows + 1)
    var seen = 0
    native.in(collection.name).foreach(query) { doc =>
      seen += 1
      if (seen > AdmissionCensusRows) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      decode(Stored(collection.name, doc)).foreach { fact =>
        val encoded = key(fact)
        if (past.forall(_ < encoded)) {
          if (least.size < limit) least.enqueue((encoded, fact))
          else if (encoded < least.head._1) {
            least.dequeue()
            least.enqueue((encoded, fact))
          }
        }
      }
    }
    least.dequeueAll.reverseIterator.map(_._2).toVector
  }
}
