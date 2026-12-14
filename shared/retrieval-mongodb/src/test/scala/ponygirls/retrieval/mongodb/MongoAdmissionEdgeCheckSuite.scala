package ponygirls.retrieval.mongodb

import com.mongodb.client.MongoClients
import org.bson.{BsonArray, BsonDocument, BsonInt32, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.StagePart.Chunks
import ponygirls.retrieval.contract.ControlledFixtures.{provenance, query, source}
import ponygirls.retrieval.lexical.LexicalRule
import scala.jdk.CollectionConverters.*

/** An admission edge authorizes a read only where both ends are bound to the account, group and key the writer
  * states: the contributing owner's edge and the matched reader's edge. Damage is planted in the store's own stored
  * form, read back by a client of the fixture's own, and then both layouts and the inventory are asked. */
final class MongoAdmissionEdgeCheckSuite extends ServerSuite {
  import MongoRetrieval.{AdmissionAccounts, AdmissionEdges}

  private val Auth = ManifestAuthority("writer", None)
  private val Lexical = query(RetrievalMode.Lexical)
  private val Layouts = Vector(RetrievalLayout.Direct, RetrievalLayout.Manifest)
  // Direct serving refuses on the server (a conversion failure, code 241 as the driver reports it); the rest say stored-row.
  private def refused(layout: RetrievalLayout): Outcome[Nothing] =
    if (layout == RetrievalLayout.Direct) Left(MongoFailure.Kind.Fault -> Some(241)) else Left(MongoFailure.Kind.StoredRow -> None)
  private type Outcome[A] = Either[(MongoFailure.Kind, Option[Int]), A]
  private def attempt[A](work: => A): Outcome[A] = try Right(work) catch { case failure: MongoFailure => Left(failure.kind -> failure.server) }

  private def prepared(db: TestDatabase): MongoStore = { val store = db.store(); MongoRetrieval.prepare(store); store }

  private final class World(val db: TestDatabase, val store: MongoStore, val layout: RetrievalLayout, val namespace: String, limits: SearchLimits = SearchLimits.production) {
    val index = new MongoRetrieval(namespace, None, CandidatePolicy.candidatesPerLeg, None, RetrievalLimits.production, limits, layout)
    def write[A](op: RetrievalUnit => A): A = store.write(unit => op(index.on(unit)))
    def enable(accounts: String*): Unit = write(view => accounts.foreach(view.setAdmissionEnabled(_, true)))
    def join(account: String, group: String): Unit = write(_.setAdmissionMembership(account, group, true))
    def leave(account: String, group: String): Unit = write(_.setAdmissionMembership(account, group, false))
    def key(account: String, group: String): String = Keys.source(index.ns, account) + "/" + Keys.base64(group)
    def accountKey(account: String): String = Keys.source(index.ns, account)

    def own(id: String, owner: String): Unit = layout match {
      case RetrievalLayout.Direct => write(_.put(source(id, "alpha", Set.empty).copy(admissionOwner = Some(owner))))
      case RetrievalLayout.Manifest =>
        val chunks = Vector(InputChunk("piece", "alpha", provenance))
        val content = chunks.foldLeft(StageProgress.Empty)(StageProgress.append(_, _, None))
        val life = write(_.createIncarnation(id, Incarnation.Initial)(true))
        val draft = write(_.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install("v1", None, Set.empty), "v1",
          ManifestDescription(Vector.empty, Set("reader"), true, false, None), 0)))
        val token = write(_.beginStage(StageSpec(id, life, "v1", None, Auth, LexicalRule.id, ManifestMode.WordsOnly, content.next, draft,
          Set.empty, Some(owner), None, content.digest, None))(Some(Auth)))
        write(_.stagePart(token, Chunks(0, chunks, Vector(None)))(Some(Auth)))
        var state = SealProgress(0, false)
        (0 until 8).iterator.takeWhile(_ => !state.sealedVersion).foreach(_ => state = write(_.sealStage(token, content, state.checked)(Some(Auth))))
        assert(state.sealedVersion)
        write(_.installStage(token)(Some(Auth)))
        ()
    }

    /** One change of the stored edge, declared to the unit as the fixture's own operation. */
    def change(edge: String, update: BsonDocument): Unit = store.write { unit =>
      unit.admit(1L, 2L)
      assertEquals(unit.in(AdmissionEdges).updateAll(Doc("_id" -> Doc.text(edge)), update), 1L)
    }
    /** One field of the stored edge set to `value`, or removed for None; the field is then read back as the server
      * holds it, by a client of the fixture's own, and its type and content are compared with what was planted. */
    def put(edge: String, field: String, value: Option[BsonValue]): Unit = {
      change(edge, value.fold(Doc("$unset" -> Doc(field -> Doc.int(1))))(planted => Doc("$set" -> Doc(field -> planted))))
      assertEquals(Option(stored(edge).get(field)), value, s"$field of $edge as stored")
    }
    def rewrite(edge: String, field: String, value: BsonValue): Unit = put(edge, field, Some(value))
    /** `count` edges of an account no read here names, each damaged field by field through `put`, so each is read back as stored. */
    def strays(count: Int, damage: Vector[(String, Option[BsonValue])]): Unit = (0 until count).foreach { i =>
      val group = f"stray$i%03d"
      join("stray", group)
      damage.foreach((field, planted) => put(key("stray", group), field, planted))
    }
    /** The stored edge as a client of the fixture's own reads it. */
    def stored(edge: String): BsonDocument = db.rows(AdmissionEdges).find(_.get("_id") == Doc.text(edge)).getOrElse(fail(s"no stored edge $edge"))

    def inventory(after: Option[AdmissionEdge], limit: Int): Outcome[AdmissionPage[AdmissionEdge]] =
      attempt(store.read(unit => index.reads(unit).admissionMemberships(after, limit)))
    /** What the reader's visibility and search of the source answer, each call in a unit of its own. */
    def asks(id: String, reader: String): (Outcome[Boolean], Outcome[Boolean]) = {
      val q = Lexical.withReader(reader)
      (attempt(store.read(unit => index.reads(unit).visible(q, id))), attempt(store.read(unit => index.reads(unit).search(q, None).hits.exists(_.id == id))))
    }
    def seen(id: String, reader: String = "reader"): Outcome[Boolean] = {
      val (visible, searched) = asks(id, reader)
      assertEquals(searched, visible, s"visible and search of $id")
      visible
    }
    def hits(reader: String = "reader"): Set[String] = store.read(unit => index.reads(unit).search(Lexical.withReader(reader), None).hits.map(_.id).toSet)
  }

  private def layouts(name: String)(body: (TestDatabase, RetrievalLayout) => Unit): Unit =
    Layouts.foreach(layout => database.test(s"$name ($layout)")(db => body(db, layout)))
  private def world(db: TestDatabase, layout: RetrievalLayout, namespace: String = "edges"): World = new World(db, prepared(db), layout, namespace)

  layouts("honest sharing, no common group, self-access and disabled accounts keep their answers") { (db, layout) =>
    val w = world(db, layout)
    w.enable("reader", "owner", "stranger")
    w.own("shared", "owner"); w.own("mine", "reader"); w.own("private", "stranger")
    w.join("owner", "g"); w.join("reader", "g"); w.join("stranger", "other")
    assertEquals(w.hits(), Set("shared", "mine"))
    assertEquals((w.seen("shared"), w.seen("mine"), w.seen("private")), (Right(true), Right(true), Right(false)))
    w.write(_.setAdmissionEnabled("owner", false))
    assertEquals(w.hits(), Set("mine"))
    w.write(_.setAdmissionEnabled("owner", true))
    w.leave("reader", "g")
    assertEquals(w.hits(), Set("mine"))
    w.join("reader", "g")
    w.write(_.setAdmissionEnabled("reader", false))
    assertEquals(w.hits(), Set.empty[String])
  }

  layouts("an owner edge whose group disagrees with its key is no authority and is refused") { (db, layout) =>
    val w = world(db, layout)
    w.enable("reader", "owner")
    w.own("item", "owner")
    w.join("owner", "g1"); w.join("reader", "g2") // the reader shares no group with the owner
    assertEquals(w.seen("item"), Right(false))
    w.rewrite(w.key("owner", "g1"), "group", Doc.text(Keys.base64("g2")))
    val row = w.stored(w.key("owner", "g1"))
    assertEquals((row.getString("_id").getValue, row.getString("group").getValue), (w.key("owner", "g1"), Keys.base64("g2")))
    assertEquals(w.asks("item", "reader"), (refused(layout), refused(layout)))
  }

  layouts("an owner edge whose account names another account is refused where it would contribute, and grants nothing") { (db, layout) =>
    val w = world(db, layout)
    w.enable("reader", "owner", "other")
    w.own("item", "owner"); w.own("beside", "other")
    w.join("owner", "g"); w.join("reader", "g")
    assertEquals((w.seen("item"), w.seen("beside")), (Right(true), Right(false)))
    w.rewrite(w.key("owner", "g"), "account", Doc.text(w.accountKey("other")))
    assertEquals(w.stored(w.key("owner", "g")).getString("account").getValue, w.accountKey("other"))
    // Direct finds an edge by its account field, Manifest by its key: each refuses where its own walk meets the row.
    val (reached, passed) = if (layout == RetrievalLayout.Direct) ("beside", "item") else ("item", "beside")
    assertEquals(w.asks(reached, "reader"), (refused(layout), refused(layout)))
    // A search reads every source of the namespace and so meets the damaged row; the other source's own visibility does not.
    assertEquals(w.asks(passed, "reader")._1, Right(false))
  }

  layouts("a reader edge whose group or account disagrees with its key is no authority and is refused") { (db, layout) =>
    val w = world(db, layout)
    w.enable("reader", "owner", "other")
    w.own("item", "owner")
    w.join("owner", "g"); w.join("reader", "g")
    assertEquals(w.seen("item"), Right(true))
    val edge = w.key("reader", "g")
    w.rewrite(edge, "group", Doc.text(Keys.base64("elsewhere")))
    assertEquals(w.stored(edge).getString("group").getValue, Keys.base64("elsewhere"))
    assertEquals(w.asks("item", "reader"), (refused(layout), refused(layout)))
    w.rewrite(edge, "group", Doc.text(Keys.base64("g")))
    assertEquals(w.seen("item"), Right(true))
    w.rewrite(edge, "account", Doc.text(w.accountKey("other")))
    assertEquals(w.stored(edge).getString("account").getValue, w.accountKey("other"))
    assertEquals(w.asks("item", "reader"), (refused(layout), refused(layout)))
  }

  layouts("a malformed edge the read would not use leaves the honest answer unchanged") { (db, layout) =>
    val w = world(db, layout)
    w.enable("reader", "owner", "nobody")
    w.own("item", "owner")
    w.join("owner", "g"); w.join("reader", "g")
    w.join("owner", "unheld"); w.join("reader", "unused"); w.join("nobody", "g")
    // The owner's other group, rewritten to one the reader does not hold; the reader's group no owner edge names;
    // and an owner outside the scope: none is evidence of this read.
    w.rewrite(w.key("owner", "unheld"), "group", Doc.text(Keys.base64("zzz")))
    w.rewrite(w.key("reader", "unused"), "group", Doc.text(Keys.base64("zzz")))
    w.rewrite(w.key("nobody", "g"), "group", Doc.text(Keys.base64("g2")))
    assertEquals(w.stored(w.key("owner", "unheld")).getString("group").getValue, Keys.base64("zzz"))
    assertEquals(w.asks("item", "reader"), (Right(true), Right(true)))
    assertEquals(w.hits(), Set("item"))
  }

  // What a `group` field can be where it cannot name a group: absent, not text, or text that is no canonical encoding.
  private val UnnamedGroups: Vector[(String, Option[BsonValue])] = Vector(
    "missing" -> None, "null" -> Some(BsonNull.VALUE), "integer" -> Some(new BsonInt32(7)),
    "padded" -> Some(Doc.text(Keys.base64("g") + "=")), "not base64" -> Some(Doc.text("g!")), "stray bits" -> Some(Doc.text("Zx")))

  layouts("an owner edge the read examines whose group cannot name a group refuses the read, and the repaired edge shares again") { (db, layout) =>
    val w = world(db, layout)
    w.enable("reader", "owner")
    w.own("item", "owner")
    w.join("owner", "g"); w.join("reader", "g")
    val edge = w.key("owner", "g")
    assertEquals(w.seen("item"), Right(true))
    UnnamedGroups.foreach { (name, damaged) =>
      w.put(edge, "group", damaged)
      assertEquals(w.asks("item", "reader"), (refused(layout), refused(layout)), name)
      w.put(edge, "group", Some(Doc.text(Keys.base64("g"))))
      assertEquals(w.seen("item"), Right(true), s"$name, repaired")
    }
  }

  layouts("an owner edge whose group cannot name a group refuses the read even where the owner shares nothing with the reader") { (db, layout) =>
    val w = world(db, layout)
    w.enable("reader", "owner")
    w.own("item", "owner")
    w.join("owner", "g"); w.join("reader", "other")
    assertEquals(w.seen("item"), Right(false))
    w.put(w.key("owner", "g"), "group", None)
    assertEquals(w.asks("item", "reader"), (refused(layout), refused(layout)))
  }

  database.test("an edge stored with a null key beside an honest reader edge refuses the Direct read instead of being dropped") { db =>
    val w = world(db, RetrievalLayout.Direct)
    w.enable("reader", "owner")
    w.own("item", "owner")
    w.join("owner", "h"); w.join("reader", "g")
    assertEquals(w.seen("item"), Right(false))
    val foreign = Doc("_id" -> BsonNull.VALUE, "account" -> Doc.text(w.accountKey("owner")), "group" -> Doc.text(Keys.base64("g")))
    w.store.write { unit => unit.admit(1L, 2L); unit.in(AdmissionEdges).insert(foreign) }
    assertEquals(db.rows(AdmissionEdges).filter(_.get("_id") == BsonNull.VALUE), Vector(foreign))
    assertEquals(w.asks("item", "reader"), (refused(RetrievalLayout.Direct), refused(RetrievalLayout.Direct)))
  }

  layouts("the inventory names a membership whose fields disagree with its key, and never reports it as a complete inventory") { (db, layout) =>
    val w = world(db, layout)
    w.enable("owner", "other")
    w.join("owner", "g"); w.join("owner", "h"); w.join("other", "g")
    val honest = Vector(AdmissionEdge("other", "g"), AdmissionEdge("owner", "g"), AdmissionEdge("owner", "h")).sortBy(e => w.key(e.account, e.group))
    assertEquals(w.inventory(None, 10), Right(AdmissionPage(honest, None)))
    val edge = w.key("owner", "h")
    val owner = Doc.text(w.accountKey("owner"))
    val groupH = Doc.text(Keys.base64("h"))
    // (name, field, the planted value or None for a removed field, the honest value put back)
    val damage: Vector[(String, String, Option[BsonValue], BsonValue)] = Vector(
      ("group", "group", Some(Doc.text(Keys.base64("g"))), groupH),
      ("account", "account", Some(Doc.text(w.accountKey("other"))), owner),
      ("missing account", "account", None, owner),
      ("missing group", "group", None, groupH),
      ("integer group", "group", Some(new BsonInt32(7)), groupH),
      ("array account", "account", Some(new BsonArray(java.util.List.of(owner))), owner),
      ("padded group", "group", Some(Doc.text(Keys.base64("h") + "=")), groupH))
    damage.foreach { (name, field, planted, repaired) =>
      w.put(edge, field, planted)
      assertEquals(w.inventory(None, 10), Left(MongoFailure.Kind.StoredRow -> None), name)
      assertEquals(w.inventory(None, 1).map(_.rows), Right(Vector(honest.head)), name) // the page before the row is honest
      assertEquals(w.inventory(Some(honest(1)), 1), Left(MongoFailure.Kind.StoredRow -> None), name)
      assertEquals(attempt(w.store.read(_.in(AdmissionAccounts).all(ponygirls.mongodb.Query.all).size)), Right(2), name)
      w.put(edge, field, Some(repaired))
      assertEquals(w.inventory(None, 10), Right(AdmissionPage(honest, None)), name)
    }
  }

  layouts("keys with a common encoded prefix page through the inventory, and a damaged row stops the walk") { (db, layout) =>
    val w = world(db, layout)
    val accounts = Vector("abc", "abcd", "abcde", "abcdef")
    w.write(view => accounts.foreach(a => view.setAdmissionMembership(a, "g", true)))
    val edges = accounts.map(AdmissionEdge(_, "g"))
    def walk(): Outcome[Vector[AdmissionEdge]] = attempt {
      var rows = Vector.empty[AdmissionEdge]
      var after = Option.empty[AdmissionEdge]
      var more = true
      while (more) {
        val page = w.store.read(unit => w.index.reads(unit).admissionMemberships(after, 1))
        rows ++= page.rows
        after = page.next
        more = page.next.nonEmpty
      }
      rows
    }
    assertEquals(walk(), Right(edges))
    w.rewrite(w.key("abcde", "g"), "group", Doc.text(Keys.base64("h")))
    assertEquals(walk(), Left(MongoFailure.Kind.StoredRow -> None))
    assertEquals(w.inventory(Some(edges(1)), 1), Left(MongoFailure.Kind.StoredRow -> None))
    assertEquals(w.inventory(Some(edges(0)), 1), Right(AdmissionPage(Vector(edges(1)), Some(edges(1)))))
  }

  layouts("an edge keyed in one namespace that names an account of a prefix-related namespace is no authority in either") { (db, layout) =>
    val store = prepared(db)
    val near = new World(db, store, layout, "abc")
    val far = new World(db, store, layout, "abcd")
    far.enable("reader", "owner"); far.own("item", "owner"); far.join("reader", "g")
    near.enable("owner"); near.join("owner", "h")
    near.write(_.setAdmissionMembership("owner", "g", true))
    assertEquals(far.seen("item"), Right(false))
    // The row is keyed under "abc" but its account field names the owner of "abcd", whose reader holds g.
    near.rewrite(near.key("owner", "g"), "account", Doc.text(far.accountKey("owner")))
    assertEquals(near.stored(near.key("owner", "g")).getString("account").getValue, far.accountKey("owner"))
    // Direct finds the row through its account field and refuses; Manifest walks the keys of "abcd" and never meets it.
    assertEquals(far.seen("item"), if (layout == RetrievalLayout.Direct) refused(layout) else Right(false))
    val farHonest = Vector(AdmissionEdge("reader", "g"))
    assertEquals(far.inventory(None, 10), Right(AdmissionPage(farHonest, None)))
    assertEquals(near.inventory(None, 10), Left(MongoFailure.Kind.StoredRow -> None))
  }

  layouts("a read keeps the state of its snapshot across a later change of either edge, and the next read sees the change") { (db, layout) =>
    val w = world(db, layout)
    val other = new World(db, db.store(), layout, "edges")
    w.enable("reader", "owner")
    w.own("item", "owner")
    w.join("owner", "g"); w.join("reader", "g"); w.join("reader", "g2")
    val q = Lexical.withReader("reader")
    def visible(unit: ponygirls.mongodb.ReadUnit): Boolean = w.index.reads(unit).visible(q, "item")
    w.store.read { unit =>
      assert(visible(unit))
      other.rewrite(other.key("owner", "g"), "group", Doc.text(Keys.base64("g2")))
      assert(visible(unit), "the unit's snapshot still holds the edge as it was")
    }
    assertEquals(attempt(w.store.read(visible)), refused(layout))
    other.rewrite(other.key("owner", "g"), "group", Doc.text(Keys.base64("g")))
    w.store.read { unit =>
      assert(visible(unit))
      other.leave("reader", "g")
      assert(visible(unit))
    }
    assertEquals(w.seen("item"), Right(false))
  }

  database.test("the inventory page at the byte bound carries the widened projection within half the statement deadline") { db =>
    val w = world(db, RetrievalLayout.Direct)
    val keyBytes = RetrievalChecks.MaxSourceIdBytes
    val account = "a" * keyBytes
    val groups = Vector.tabulate(70)(i => f"$i%04d" + "g" * (keyBytes - 4))
    w.write(view => groups.foreach(view.setAdmissionMembership(account, _, true)))
    val edges = groups.map(AdmissionEdge(account, _)).sortBy(e => w.key(e.account, e.group))
    val perPage = AdmissionPage.MaxKeyBytesPerPage / (2 * keyBytes)
    val started = System.nanoTime()
    val first = w.inventory(None, AdmissionPage.MaxLimit)
    val elapsed = (System.nanoTime() - started) / 1000000L
    assertEquals(first, Right(AdmissionPage(edges.take(perPage), Some(edges(perPage - 1)))))
    val half = w.store.read(_.statementLimit).toMillis / 2
    println(s"m9d inventory page of $perPage edges at ${keyBytes}-byte keys: $elapsed ms, load ${java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage}")
    assert(elapsed < half, s"$elapsed ms against half of the statement deadline, $half ms")
    val next = first.toOption.flatMap(_.next)
    assertEquals(w.inventory(next, AdmissionPage.MaxLimit), Right(AdmissionPage(edges.drop(perPage), None)))
    // A row damaged beyond the byte cut is not part of the first page, which stays honest; the continuation names it.
    val damaged = edges(perPage + 2)
    w.rewrite(w.key(damaged.account, damaged.group), "group", Doc.text(Keys.base64("elsewhere")))
    assertEquals(w.inventory(None, AdmissionPage.MaxLimit), first)
    assertEquals(w.inventory(next, AdmissionPage.MaxLimit), Left(MongoFailure.Kind.StoredRow -> None))
  }

  // Edges a read of a source its reader owns has no use for: an account-less document is what a lookup on a null owner joins.
  private val Strays: Vector[(String, Vector[(String, Option[BsonValue])])] = Vector(
    "neither account nor group" -> Vector("account" -> None, "group" -> None),
    "null account, integer group" -> Vector("account" -> Some(BsonNull.VALUE), "group" -> Some(new BsonInt32(7))),
    "missing account, non-canonical group" -> Vector("account" -> None, "group" -> Some(Doc.text("g!"))))

  for ((plant, damage) <- Strays; count <- Vector(1, 200)) {
    database.test(s"a read of a source its reader owns ignores $count stray admission edge(s): $plant (Direct)") { db =>
      val w = world(db, RetrievalLayout.Direct)
      w.enable("reader", "solo", "owner")
      w.own("item", "owner"); w.own("mine", "reader"); w.own("alone", "solo")
      w.join("owner", "g"); w.join("reader", "g") // "solo" holds no group at all
      def answers = (w.asks("mine", "reader"), w.asks("alone", "solo"), w.asks("item", "reader"))
      val honest = ((Right(true), Right(true)), (Right(true), Right(true)), (Right(true), Right(true)))
      assertEquals(answers, honest)
      w.strays(count, damage)
      assertEquals(answers, honest)
      assertEquals(attempt(w.hits("reader")), Right(Set("mine", "item")))
      assertEquals(attempt(w.hits("solo")), Right(Set("alone")))
    }
  }

  database.test("a read of a source its reader owns examines the same with none and with 200 stray edges (Direct)") { db =>
    val w = world(db, RetrievalLayout.Direct)
    w.enable("reader", "owner"); w.own("mine", "reader"); w.own("item", "owner")
    w.join("owner", "g"); w.join("reader", "g")
    val q = Lexical.withReader("reader")
    val self = w.store.read(unit => new RetrievalScopePlan(w.index.queries, w.index.ns, q.scope, None, unit, () => None)
      .pipeline(Vector(w.index.queries.keyed(Vector(Keys.source(w.index.ns, "mine"))))))
    val client = MongoClients.create(db.server.uri)
    try {
      val none = examined(client, db, self)
      w.strays(200, Strays.head._2)
      val many = examined(client, db, self)
      println(s"m9f self-access read examined with no stray edge=$none with 200=$many")
      assert(none.exists(_._2 > 0L), s"the explain reports what was examined: $none")
      assertEquals(many, none)
      // The last counted stage is the edge lookup: a self-access read examines no edge document and no index key of it.
      assertEquals(none.takeRight(2).map(_._2), Vector(0L, 0L), s"$none")
    } finally client.close()
  }

  /** What the server reports as examined, documents and index keys, for the pipeline over the sources, as it runs it. */
  private def examined(client: com.mongodb.client.MongoClient, db: TestDatabase, stages: Vector[BsonDocument]): Vector[(String, Long)] = {
    val plan = client.getDatabase(db.name).runCommand(Doc("explain" -> Doc("aggregate" -> Doc.text(MongoRetrieval.Sources),
      "pipeline" -> Doc.array(stages), "cursor" -> Doc()), "verbosity" -> Doc.text("executionStats")), classOf[BsonDocument])
    def walk(value: BsonValue): Vector[(String, Long)] = value match {
      case document: BsonDocument => document.entrySet.asScala.toVector.flatMap { entry =>
        if (entry.getKey == "totalDocsExamined" || entry.getKey == "totalKeysExamined") Vector(entry.getKey -> entry.getValue.asNumber.longValue)
        else walk(entry.getValue)
      }
      case array: BsonArray => array.getValues.asScala.toVector.flatMap(walk)
      case _ => Vector.empty
    }
    walk(plan)
  }

  database.test("the Direct join examines the documents and index entries it examined before, within half the statement deadline") { db =>
    val w = world(db, RetrievalLayout.Direct)
    w.enable("reader", "owner"); w.own("item", "owner")
    val groups = Vector.tabulate(200)(i => f"g$i%03d")
    w.write(view => groups.foreach(view.setAdmissionMembership("owner", _, true)))
    w.join("reader", groups.last) // the witness is the last of the owner's edges that the account index yields
    val q = Lexical.withReader("reader")
    val current = w.store.read(unit => new RetrievalScopePlan(w.index.queries, w.index.ns, q.scope, None, unit, () => None).pipeline(Vector.empty))
    // The join as it was before the edges were bound: the same lookups, no check.
    val reader = w.accountKey("reader")
    val exists = Doc("$exists" -> Doc.flag(true))
    def lookup(from: String, local: String, foreign: String, as: String, pipeline: Vector[BsonDocument]): BsonDocument =
      Doc("$lookup" -> Doc("from" -> Doc.text(from), "localField" -> Doc.text(local), "foreignField" -> Doc.text(foreign), "as" -> Doc.text(as), "pipeline" -> Doc.array(pipeline)))
    val witness = Vector(Doc("$set" -> Doc("readerEdge" -> Doc("$concat" -> Doc.array(Vector(Doc.text(reader + "/"), Doc.text("$group")))))),
      lookup(AdmissionEdges, "readerEdge", "_id", "shared", Vector.empty), Doc("$match" -> Doc("shared.0" -> exists)), Doc("$limit" -> Doc.int(1)), Doc("$project" -> Doc("_id" -> Doc.int(1))))
    val before = current.dropRight(6) ++ Vector(Doc("$match" -> Doc("admissionOwner" -> Doc("$type" -> Doc.text("string")))),
      lookup(AdmissionAccounts, "admissionOwner", "_id", "enabledOwner", Vector.empty), Doc("$match" -> Doc("enabledOwner.0" -> exists)),
      Doc("$set" -> Doc("otherOwner" -> Doc("$cond" -> Doc.array(Vector(Doc("$ne" -> Doc.array(Vector(Doc.text("$admissionOwner"), Doc("$literal" -> Doc.text(reader))))), Doc.text("$admissionOwner"), BsonNull.VALUE))))),
      lookup(AdmissionEdges, "otherOwner", "account", "commonGroup", witness),
      Doc("$match" -> Doc("$or" -> Doc.array(Vector(Doc("admissionOwner" -> Doc.text(reader)), Doc("commonGroup.0" -> exists))))))
    val client = MongoClients.create(db.server.uri)
    try {
      val (was, is) = (examined(client, db, before), examined(client, db, current))
      println(s"m9d Direct join examined before=$was now=$is")
      assert(is.exists(_._2 > 0L), s"the explain reports what was examined: $is")
      assertEquals(is, was)
    } finally client.close()
    val started = System.nanoTime()
    val granted = w.store.read(_.in(MongoRetrieval.Sources).aggregate(current :+ RetrievalScopePlan.keep("_id"), None).map(_.getString("_id").getValue))
    val elapsed = (System.nanoTime() - started) / 1000000L
    assertEquals(granted, Vector(Keys.source(w.index.ns, "item")))
    println(s"m9d Direct join over 200 owner edges: $elapsed ms")
    assert(elapsed < w.store.read(_.statementLimit).toMillis / 2)
  }

  database.test("the owner walk of a Manifest read refuses whole where the search byte budget binds") { db =>
    val keyBytes = RetrievalChecks.MaxSourceIdBytes
    val groups = Vector.tabulate(40)(i => f"$i%04d" + "g" * (keyBytes - 4))
    val store = prepared(db)
    def build(budget: Long, namespace: String): World = {
      val w = new World(db, store, RetrievalLayout.Manifest, namespace, SearchLimits(SearchLimits.MaxCandidates, budget))
      w.enable("reader", "owner"); w.own("item", "owner")
      w.write(view => groups.foreach(view.setAdmissionMembership("owner", _, true)))
      w
    }
    assertEquals(build(SearchLimits.MaxBytes, "ample").seen("item"), Right(false))
    val tight = build(256L * 1024, "tight")
    val refusal = intercept[RetrievalError](tight.store.read(unit => tight.index.reads(unit).visible(Lexical.withReader("reader"), "item")))
    assertEquals(refusal.reason, Some(UnavailableReason.CapacityExceeded))
  }
}
