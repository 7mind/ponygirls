package ponygirls.retrieval.mongodb

import cats.effect.unsafe.implicits.global
import java.time.Instant
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.mongodb.{Doc, MongoFailure, ServerSuite, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{Claiming, ControlledFixtures, IndexUnderTest}

/** Account-controlled indexing over the preference documents ([[PreferenceDocuments]]), against the owned server:
  * what a document's choice, override and epoch decide, the service's default for an account without one, and that
  * the preferences are read in the unit that asks. The suites write the documents as an account adapter on MongoDB
  * would ([[TestPreferences]]). Each case has a database of its own. */
final class MongoAccountSuite extends ServerSuite {
  private given Claiming = Claiming.InUnit
  import ControlledFixtures.{modes, profile, query, source, vector}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val allowing = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val refusing = allowing.copy(defaultEnabled = false)
  private val (author, editor) = ("account\u0000/α", "account/editor")
  private def projected(id: String, version: String, text: String, owners: Set[String]): SourceProjection = source(id, text, Set("reader")).copy(version = version, owners = owners)
  private def found(index: IndexUnderTest, mode: RetrievalMode): (List[(String, String)], Long) = {
    val page = index.search(query(mode))
    (page.hits.map(hit => (hit.id, hit.version)), page.pending)
  }

  database.test("an account's choice hides and parks, and finds the parked head and makes its job due when it allows again; a change fences a claim; each owner of a source decides; the default decides for an account without a document; an administrator's override is before the account's own choice, and a document of two nulls leaves the default") { db =>
    val backend = new MongoBackend(db, db.store())
    val (index, strict) = (new IndexUnderTest(backend.index("preferences", Some(profile), Window, Some(allowing))), new IndexUnderTest(backend.index("preferences-default-off", Some(profile), Window, Some(refusing))))
    def set(policy: IndexingPolicy, owner: String, choice: IndexingChoice): Unit = backend.choose(policy, owner, choice)
    def overruled(policy: IndexingPolicy, owner: String, choice: IndexingChoice): Unit = backend.store.write(TestPreferences.change(_, policy, owner)(_.copy(overrideChoice = choice)))
    def item: SourceDoc = backend.sources("preferences").collectFirst { case ("item", held) => held }.get
    // An account without a document has the service's default: allowed here.
    index.put(projected("item", "version-1", "alpha first", Set(author)))
    index.publishAll()
    assertEquals(db.rows(TestPreferences.Collection), Vector.empty)
    assertEquals(item.owners, Vector(TestPreferences.Prefix + TestPreferences.key(author)))
    modes.foreach(mode => assertEquals(found(index, mode), (List("item" -> "version-1"), 0L), mode))
    // Its own document refuses: hidden in every mode, counted nowhere, and a new head is parked: what was indexed stays the chunks of the head before it.
    set(allowing, author, IndexingChoice.Disable)
    modes.foreach(mode => assertEquals(found(index, mode), (Nil, 0L), mode))
    index.put(projected("item", "version-2", "alpha second", Set(author)))
    assertEquals(index.claim(), None)
    assertEquals((item.parked, item.indexed.map(backend.bodies), item.head.map(backend.bodies)), (true, Some(Vector("alpha first")), Some(Vector("alpha second"))))
    // It allows again: the parked head is found by its words as it was written, its job is due, and its publication makes it the indexed one.
    set(allowing, author, IndexingChoice.Enable)
    assertEquals(found(index, RetrievalMode.Lexical), (List("item" -> "version-2"), 0L))
    assertEquals(found(index, RetrievalMode.Semantic), (List("item" -> "version-1"), 1L))
    assertEquals(item.parked, true)
    val claim = index.claim().get
    // The fence of a claim is the sum of its source's owners' epochs: two changes of the one owner.
    assertEquals((claim.sourceId, claim.preferenceEpoch), ("item", 2L))
    // A change of the preference, even back, ends the claim.
    set(allowing, author, IndexingChoice.Disable)
    set(allowing, author, IndexingChoice.Enable)
    assertEquals(intercept[RetrievalError](index.unit(_.accept(claim, 0, List(vector)))).code, "stale-claim")
    index.publishAll()
    assertEquals(found(index, RetrievalMode.Semantic), (List("item" -> "version-2"), 0L))
    assertEquals((item.parked, item.indexed, item.job.flatMap(_.preference)), (false, item.head, Some(4L)))
    // Every owner of a source decides: a second owner who refuses hides it.
    index.put(projected("shared", "version-1", "alpha shared", Set(author, editor)))
    set(allowing, editor, IndexingChoice.Disable)
    assertEquals(found(index, RetrievalMode.Lexical), (List("item" -> "version-2"), 0L))
    // Where the service's default refuses, only an account whose own document allows is indexed.
    strict.put(projected("cold", "version-1", "alpha cold", Set("account/quiet")))
    assertEquals((found(strict, RetrievalMode.Lexical), strict.claim()), ((Nil, 0L), None))
    set(refusing, "account/quiet", IndexingChoice.Enable)
    assertEquals(found(strict, RetrievalMode.Lexical), (List("cold" -> "version-1"), 0L))
    assertEquals(strict.claim().map(_.sourceId), Some("cold"))
    // An administrator's override is before the account's own choice, in either direction.
    overruled(allowing, author, IndexingChoice.Disable)
    assertEquals(found(index, RetrievalMode.Semantic), (Nil, 0L))
    overruled(allowing, author, IndexingChoice.Inherit)
    assertEquals(found(index, RetrievalMode.Semantic), (List("item" -> "version-2"), 0L))
    overruled(allowing, editor, IndexingChoice.Enable)
    assertEquals(found(index, RetrievalMode.Lexical)._1.toSet, Set("item" -> "version-2", "shared" -> "version-1"))
    // A document whose choice and override are both null leaves the choice to the default, under either default.
    set(refusing, "account/quiet", IndexingChoice.Inherit)
    assertEquals(db.rows(TestPreferences.Collection).map(Stored(TestPreferences.Collection, _)).collectFirst { case held if held.id.endsWith(TestPreferences.key("account/quiet")) => (Fields.flag(held, "choice"), Fields.flag(held, "override")) },
      Some((None, None)))
    assertEquals(found(strict, RetrievalMode.Lexical), (Nil, 0L))
    assertEquals(found(new IndexUnderTest(backend.index("preferences-default-off", Some(profile), Window, Some(allowing))), RetrievalMode.Lexical), (List("cold" -> "version-1"), 0L))
    backend.consistent()
  }

  database.test("the preferences are read in the unit that asks, at each call: a preference that the unit itself wrote decides its later calls, a unit that is not kept leaves the preference as it was, and a preference committed after a unit's state does not decide in that unit") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("asking", Some(profile), Window, Some(allowing))
    val index = new IndexUnderTest(adapter.units(backend.store))
    val lexical = query(RetrievalMode.Lexical)
    index.put(projected("item", "version-1", "alpha", Set(author)))
    final class NotKept extends RuntimeException
    // One unit: found, then the owner's preference is changed in the same unit, then not found, not claimable and parked anew.
    intercept[NotKept](backend.store.write { unit =>
      val view = adapter.on(unit)
      assertEquals((view.search(lexical, None).total, view.visible(lexical, "item")), (1L, true))
      TestPreferences.choose(unit, allowing, author, IndexingChoice.Disable)
      assertEquals((view.search(lexical, None).total, view.visible(lexical, "item"), view.claim(30, Instant.now())), (0L, false, None))
      view.put(projected("item", "version-2", "alpha newer", Set(author)))
      throw new NotKept
    })
    assertEquals((index.search(lexical).hits.map(_.version), backend.sources("asking").map(_._2.parked)), (List("version-1"), Vector(false)))
    // A unit that only reads holds its state: the preference that is committed beside it decides the next unit.
    val (first, again) = backend.store.read { unit =>
      val view = adapter.reads(unit)
      val first = view.search(lexical, None).total
      val beside = new Thread(() => backend.choose(allowing, author, IndexingChoice.Disable))
      beside.start(); beside.join()
      (first, view.search(lexical, None).total)
    }
    assertEquals((first, again, index.search(lexical).total), (1L, 1L, 0L))
  }

  database.test("a preference document is what PreferenceDocuments states or the call that reads it fails stored-row; an account's key that is not made of the characters of a key is refused before anything is written") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("documents", Some(profile), Window, Some(allowing)))
    index.put(projected("item", "version-1", "alpha", Set(author)))
    val id = TestPreferences.Prefix + TestPreferences.key(author)
    def written(fields: (String, org.bson.BsonValue)*): Unit = backend.store.write(_.in(TestPreferences.Collection).put(Doc((("_id" -> Doc.text(id)) +: fields)*)))
    def kind(work: => Any): Option[MongoFailure.Kind] = try { work; None } catch { case failure: MongoFailure => Some(failure.kind) }
    List(Seq("choice" -> Doc.text("no"), "override" -> org.bson.BsonNull.VALUE, "epoch" -> Doc.long(1L)), Seq("choice" -> Doc.flag(false), "epoch" -> Doc.long(1L)),
      Seq("choice" -> Doc.flag(false), "override" -> org.bson.BsonNull.VALUE, "epoch" -> Doc.int(1)), Seq("choice" -> Doc.flag(false), "override" -> org.bson.BsonNull.VALUE),
      Seq("choice" -> Doc.flag(false), "override" -> org.bson.BsonNull.VALUE, "epoch" -> Doc.long(-1L))).foreach { fields =>
      written(fields*)
      assertEquals(kind(index.read(_.visible(query(RetrievalMode.Lexical), "item"))), Some(MongoFailure.Kind.StoredRow), fields.map(_._1).toString)
    }
    written("choice" -> Doc.flag(false), "override" -> org.bson.BsonNull.VALUE, "epoch" -> Doc.long(1L))
    assertEquals(index.read(_.visible(query(RetrievalMode.Lexical), "item")), false)
    val unkeyed = new IndexUnderTest(new MongoRetrieval("documents", Some(profile), Window, Some(PreferenceDocuments(TestPreferences.Collection, TestPreferences.Prefix, owner => owner, defaultEnabled = true)),
      RetrievalLimits.production).units(backend.store))
    intercept[IllegalArgumentException](unkeyed.put(projected("other", "version-1", "alpha", Set("an owner / with other characters"))))
    assertEquals(backend.sources("documents").map(_._1), Vector("item"))
  }

  database.test("a statement over many sources reads the accounts' preferences as a call about one source does: a document that is not what PreferenceDocuments states fails a query in every mode, the state of the index, a claim and the look of the store's own claim stored-row, whether its account owns a source or none; it opens and hides nothing") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("scanned", Some(profile), Window, Some(allowing))
    val index = new IndexUnderTest(adapter.units(backend.store))
    index.put(projected("item", "version-1", "alpha", Set(author)))
    index.publishAll()
    index.put(projected("waiting", "version-1", "alpha", Set(editor)))
    val Null = org.bson.BsonNull.VALUE
    def written(owner: String, fields: (String, org.bson.BsonValue)*): Unit =
      backend.store.write(_.in(TestPreferences.Collection).put(Doc((("_id" -> Doc.text(TestPreferences.Prefix + TestPreferences.key(owner))) +: fields)*)))
    def kind(work: => Any): Option[MongoFailure.Kind] = try { work; None } catch { case failure: MongoFailure => Some(failure.kind) }
    def asked(): List[(String, Option[MongoFailure.Kind])] = modes.map(mode => mode.toString -> kind(index.search(query(mode)))) ++ List(
      "state" -> kind(backend.store.read(adapter.indexState(_, Instant.now()))), "claim" -> kind(index.unit(_.claim(30, Instant.now()))),
      "look" -> kind(index.store.claim(30, Instant.now()).unsafeRunSync()))
    val every = (modes.map(_.toString) ++ List("state", "claim", "look")).map(_ -> Some(MongoFailure.Kind.StoredRow))
    val shapes = List(
      Seq("choice" -> Doc.text("no"), "override" -> Null, "epoch" -> Doc.long(1L)), Seq("choice" -> Doc.flag(false), "epoch" -> Doc.long(1L)),
      Seq("choice" -> Doc.flag(false), "override" -> Null, "epoch" -> Doc.int(1)), Seq("choice" -> Doc.flag(false), "override" -> Null),
      Seq("choice" -> Null, "override" -> Doc.text("yes"), "epoch" -> Doc.long(1L)), Seq("choice" -> Doc.flag(false), "override" -> Null, "epoch" -> Doc.long(-1L)))
    // The document of an owner of a source, and of an account that owns nothing: the statement reads both.
    List(author, "account/stranger").foreach { owner =>
      shapes.foreach { fields =>
        written(owner, fields*)
        assertEquals(asked(), every, s"$owner ${fields.map((name, value) => s"$name: $value")}")
      }
      written(owner, "choice" -> Null, "override" -> Null, "epoch" -> Doc.long(0L))
    }
    // Documents as they are stated decide: the owner's refusal hides its source in every mode and the other source's job is claimed.
    written(author, "choice" -> Doc.flag(false), "override" -> Null, "epoch" -> Doc.long(1L))
    assertEquals(modes.map(mode => found(index, mode)), List((List("waiting" -> "version-1"), 0L), (Nil, 1L), (Nil, 1L)))
    assertEquals(index.unit(_.claim(30, Instant.now())).map(_.sourceId), Some("waiting"))
  }

  database.test("an attribution is written from what its source is after the callback: a callback that purges the source through the view it is asked by leaves it purged, one that removes it leaves it removed, and one that projects a new version leaves the new head beside the publication it attributes; no page is left that no document names, and none is named that does not exist") { db =>
    val backend = new MongoBackend(db, db.store())
    val plain = new IndexUnderTest(backend.index("callback", Some(profile), Window, None))
    val controlled = backend.adapter("callback", Some(profile), Window, Some(allowing))
    val owner = Vector(TestPreferences.Prefix + TestPreferences.key(author))
    def held(id: String): Option[SourceDoc] = backend.sources("callback").collectFirst { case (`id`, source) => source }
    /** Whether every page is named and every named page of chunks exists ([[MongoBackend.consistent]]). */
    def whole(): Boolean = try { backend.consistent(); true } catch { case _: AssertionError => false }
    List("purged", "removed", "renewed", "plain").foreach(id => plain.put(projected(id, "version-1", "alpha first", Set.empty)))
    plain.publishAll()
    backend.store.write { unit => val view = controlled.on(unit); view.backfillPublishedOwners("purged") { _ => view.purge("purged"); Set(author) } }
    val purged = (held("purged").map(_.version), whole())
    backend.store.write { unit => val view = controlled.on(unit); view.backfillPublishedOwners("removed") { _ => view.remove("removed"); Set(author) } }
    val removed = (held("removed").map(source => (source.eligible, source.head, source.pub)), whole())
    backend.store.write { unit =>
      val view = controlled.on(unit)
      view.backfillPublishedOwners("renewed") { version => view.put(projected("renewed", s"after-$version", "alpha second", Set(author))); Set(author) }
    }
    val renewed = (held("renewed").map(source => (source.version, source.pub.map(published => (published.version, published.owners)))), whole())
    assertEquals((purged, removed, renewed), ((None, true), (Some((false, None, None)), true), (Some(("after-version-1", Some(("version-1", owner)))), true)))
    // A callback that leaves its view alone attributes as before, by one write of the source's document.
    backend.store.write(controlled.on(_).backfillPublishedOwners("plain")(_ => Set(author)))
    assertEquals(held("plain").flatMap(_.pub).map(_.owners), Some(owner))
    backend.consistent()
  }
}
