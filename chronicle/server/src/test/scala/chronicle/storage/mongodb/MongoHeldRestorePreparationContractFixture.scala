package chronicle.storage.mongodb

import chronicle.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import java.util.concurrent.ConcurrentHashMap
import ponygirls.mongodb.{Doc, Query, ReadUnit, ServerSuite, Stored}
import ponygirls.retrieval.StageToken
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.collection.mutable.ArrayBuffer
import scala.util.Using

private[mongodb] object MongoHeldRestorePreparationContractFixture extends munit.Assertions {
  import PiecesPreparationContract.{Fixture, Owner}

  final class Backend extends PiecesPreparationContract.Backend {
    export MongoPiecesFixture.{forms, pieceCountSealCursor}

    private val lanes = new ConcurrentHashMap[SessionArchive, MongoHeldRestorePreparation]()

    def lane(archive: SessionArchive): MongoHeldRestorePreparation =
      Option(lanes.get(archive)).getOrElse(fail("no joined restore lane for this archive"))

    def use(config: Config, form: SpaceForm)(work: Fixture => Unit): Unit = {
      require(forms.contains(form))
      withAlternate(config, IndexProfileCatalog.current(config))(work)
    }

    def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: Fixture => Unit): Unit = MongoFixture { db =>
      Using.Manager { manager =>
        val real = new MongoPiecesFixture.Case(db, config, catalog)
        val bound = ArrayBuffer.empty[MongoStorage]

        def start(settings: Config): (MongoSearchStartup, MongoSearchStartup.Resolved) = {
          val startup = manager(MongoSearchStartup.open(db.db.endpoint, settings, ServerSuite.Limits))
          def resolve() = {
            val saved = startup.saved()
            saved.resolve(EmbeddingResolution.declared(settings, saved.adoption))
          }
          val witness = startup.start(resolve(), _ => ())
          val kept = resolve()
          assertEquals(startup.reopen(kept), witness)
          startup.storage.direct { direct =>
            for (c <- Vector(MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection)) direct.ensure(c.name, c.indexes)
          }
          (startup, kept)
        }
        def bind(storage: MongoStorage, profiles: IndexProfileCatalog, kept: MongoSearchStartup.Resolved): Unit = {
          val _ = storage.reading(MongoSearchStartup.reopenOn(_, kept, profiles))
          assert(lanes.putIfAbsent(storage, new MongoHeldRestorePreparation(storage, profiles, kept)) == null)
          bound += storage
          ()
        }

        try {
          // Keep the publication fixture's native hooks and alternate registry, but establish the real
          // joined startup receipt before using either its old writer or a restarted deployment.
          val (_, kept) = start(config)
          bind(real.archive, catalog, kept)
          work(new Fixture {
            export real.{startTransitionProfile as _, abortFillBeforeSubmit as _, verifyJoined as _, verifyPlantHead as _,
              verifyDescriptionRequest as _, abortPublicationBeforeSubmit as _, *}
            def startTransitionProfile(settings: Config): (SessionArchive, Auth) = {
              val (startup, kept) = start(settings)
              val storage = startup.storage
              bind(storage, startup.catalog, kept)
              storage -> Auth.over(storage.accounts, storage.mutations, settings,
                new JobBudget(JobLimits.production, storage.accountClock), storage.accountClock)
            }
          })
        } finally bound.foreach(a => { val _ = lanes.remove(a) })
      }.get
    }
  }

  // These are the native ordered keys of StagedDocuments. Only the initial lookup uses the range.
  private def number(slot: Int): String = {
    val digits = slot.toString
    "0" * (Long.MaxValue.toString.length - digits.length) + digits
  }
  private final case class PayloadAddress(namespace: String, origin: String, slot: Int) {
    private val key = s"b/$namespace/$origin/${number(slot)}"
    def present(unit: ReadUnit): Boolean = unit.in(MongoRetrieval.Staged).get(key).exists { doc =>
      assertEquals(Stored(MongoRetrieval.Staged, doc).int("slot"), slot)
      true
    }
  }

  def firstPart(storage: MongoStorage, token: StageToken): () => Boolean = {
    val namespace = Base64.getUrlEncoder.withoutPadding().encodeToString(token.namespace.getBytes(UTF_8))
    val address = storage.reading { unit =>
      val key = s"r/$namespace/${token.id}/${number(0)}"
      val row = Stored(MongoRetrieval.Staged, unit.in(MongoRetrieval.Staged).get(key).getOrElse(fail(s"missing first range $key")))
      assertEquals(row.int("first"), 0)
      PayloadAddress(namespace, row.text("origin"), row.int("offset"))
    }
    () => storage.reading(address.present)
  }

  private def postingKey(storage: MongoStorage, chunk: UUID): String = storage.reading { unit =>
    val docs = SearchDocs.words.in(unit).all(Query(Doc(SearchEntry.Id -> Doc.text(chunk.toString))).limited(2))
    assertEquals(docs.size, 1)
    val row = Stored(SearchDocs.words.name, docs.head)
    val key = PieceDocs.key(UUID.fromString(row.text(SearchEntry.Generation)), row.int(SearchEntry.Ordinal))
    assertEquals(row.id, key)
    val piece = Stored(PieceDocs.collection.name, PieceDocs.collection.in(unit).get(key).get)
    assertEquals(PieceDocs.chunk(piece).id, chunk)
    key
  }

  def damagePosting(storage: MongoStorage, chunk: UUID): Unit = {
    val key = postingKey(storage, chunk)
    val _ = MongoHeldServingFixture.removePosting(storage, key)
  }

  def changeHeldLeaf(storage: MongoStorage, chunk: UUID): () => (() => Unit) = {
    val key = postingKey(storage, chunk)
    val replacement = Doc.vector(Array(-1f, 0f, 0f))
    () => {
      val before = MongoHeldServingFixture.update(storage, SearchDocs.vectors, key)(_.put(SearchDocs.Embedding, replacement))
      assertNotEquals(before.get(SearchDocs.Embedding), replacement)
      () => MongoHeldServingFixture.put(storage, SearchDocs.vectors, before)
    }
  }

  def ordinals(storage: MongoStorage, generation: UUID, count: Int): Vector[Option[Int]] = {
    val ranks = Map[Int, Option[Int]](1 -> None, 2 -> Some(31))
    storage.writing { unit =>
      for ((slot, tie) <- ranks.toVector.sortBy(_._1)) {
        val key = PieceDocs.key(generation, slot)
        val words = SearchDocs.words.in(unit)
        val vectors = SearchDocs.vectors.in(unit)
        val word = words.get(key).get
        val vector = vectors.get(key).get
        val id = Stored(SearchDocs.words.name, word).text(SearchEntry.Id)
        val rank = Doc.optional(tie)(Doc.int)
        words.put(word.clone().append(SearchDocs.Rank, rank).append(SearchDocs.HasVector, Doc.flag(true)))
        vectors.put(vector.clone().append(SearchDocs.Rank, rank).append(SearchEntry.Id, Doc.text(id)))
      }
    }
    val expected = Vector.tabulate(count)(i => ranks.getOrElse(i, Some(i)))
    storage.reading { unit =>
      for (slot <- expected.indices) {
        val key = PieceDocs.key(generation, slot)
        def rank(collection: Collection) = {
          val row = Stored(collection.name, collection.in(unit).get(key).get)
          if (row.document.containsKey(SearchDocs.Rank)) row.intOption(SearchDocs.Rank) else Some(row.int(SearchEntry.Ordinal))
        }
        assertEquals(rank(SearchDocs.words), expected(slot))
        assertEquals(rank(SearchDocs.vectors), expected(slot))
      }
    }
    expected
  }

  def clearDisabledTarget(storage: MongoStorage): Unit = {
    assert(storage.writing(unit => Targets.collection.in(unit).delete(Owner)))
    assertEquals(storage.reading(Targets.get(_, Owner)), None)
  }
}
