package manure

import cats.effect.IO
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import manure.{api => wire}
import munit.FunSuite

/** The values of an artifact and their edits as the service states them, over either store and a real payload root:
  * who reads and writes them, what an edit does and what is kept of it, every limit, and what leaves with the
  * artifact. The rules that need no store are [[EditRulesSuite]]'s.
  */
abstract class ValuesContract(leg: StoreLeg) extends FunSuite:
  private def run(body: BackendFixture => IO[Unit]): Unit = leg.resource.use(body).unsafeRunSync()
  private val bytes = Exact.utf8("# form")
  private def request(visibility: Visibility): InitUpload =
    InitUpload("form.md",ArtifactKind.File,visibility,Vector(ManifestEntry("form.md",false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None)
  private def uploaded(f: BackendFixture,visibility: Visibility = Visibility.Public): IO[Artifact] = for
    initialized <- f.artifacts.init(f.identity,request(visibility))
    _ <- f.artifacts.putChunk(f.identity,initialized.artifact.id,"form.md",0,bytes,SecretCodec.sha256(bytes))
    ready <- f.artifacts.finish(f.identity,initialized.artifact.id)
  yield ready
  /** A ready artifact that is open for editing. */
  private def open(f: BackendFixture,visibility: Visibility = Visibility.Public): IO[Artifact] =
    uploaded(f,visibility).flatTap(a => f.artifacts.setEditable(f.identity,a.id,true))
  private def set(entries: (String,String)*): ValueChange = ValueChange(entries.map(ValueEntry.apply).toVector,Vector.empty)
  private def fails[A](code: String,work: IO[A]): IO[Unit] = work.attempt.map {
    case Left(error: DomainError) => assertEquals(error.code,code)
    case result => fail("expected sanitized " + code + ", got " + result.map(_ => "success"))
  }
  /** The service over the fixture's store with other limits. */
  private def limited(f: BackendFixture,limits: Limits): IO[Artifacts] =
    Semaphore[IO](1L).map(gate => new Artifacts(f.metadata,f.payloads,limits,f.clock,f.auth,f.lease,gate,f.faults))
  /** Everything the store holds of the artifact's values. */
  private def stored(f: BackendFixture,id: String): IO[(Option[Editing],Vector[ValueEntry],Vector[Edit])] =
    f.metadata.read(tx => (tx.editing(id),tx.values(id),tx.edits(id,None,10000)))

  test("an artifact has no values and is closed until it is opened: by its owner while it is an upload, by any manager once it is ready; closing keeps the values and refuses every write, a manager's too") { run { f => for
    a <- uploaded(f)
    unopened <- f.artifacts.values(f.other,a.id)
    _ <- IO(assertEquals(unopened,ArtifactValues(a.id,false,0L,None,Vector.empty)))
    _ <- fails("not-editable",f.artifacts.putValues(f.identity,a.id,set("k" -> "1")))
    _ <- fails("not-editable",f.artifacts.putContentValues(a.id,None,None,set("k" -> "1")))
    // Closing what was never open leaves nothing behind.
    _ <- f.artifacts.setEditable(f.identity,a.id,false)
    nothing <- stored(f,a.id)
    _ <- IO(assertEquals(nothing,(None,Vector.empty,Vector.empty)))
    // Every manager may open a ready artifact, as every manager may change its access.
    opened <- f.artifacts.setEditable(f.other,a.id,true)
    _ <- IO(assertEquals(opened,ArtifactValues(a.id,true,0L,None,Vector.empty)))
    first <- f.artifacts.putContentValues(a.id,None,None,set("k" -> "1"))
    closed <- f.artifacts.setEditable(f.identity,a.id,false)
    _ <- IO(assertEquals(closed,first.copy(editable=false)))
    _ <- fails("not-editable",f.artifacts.putValues(f.identity,a.id,set("k" -> "2")))
    _ <- fails("not-editable",f.artifacts.putContentValues(a.id,None,None,ValueChange(Vector.empty,Vector("k"))))
    kept <- f.artifacts.contentValues(a.id,None,None)
    _ <- IO(assertEquals(kept,closed))
    reopened <- f.artifacts.setEditable(f.identity,a.id,true)
    second <- f.artifacts.putValues(f.identity,a.id,set("k" -> "2"))
    _ <- IO { assertEquals(reopened,first); assertEquals((second.revision,second.entries),(2L,Vector(ValueEntry("k","2")))) }
    // The artifact itself is as it was: an edit is no activity of the upload and changes nothing of its row.
    after <- f.artifacts.info(f.identity,a.id)
    _ <- IO(assertEquals(after,a))
  yield () }}

  test("the owner of an upload opens it before it is published, nobody else does; nothing reads or writes its values until it is ready, and then it is editable at once") { run { f => for
    initialized <- f.artifacts.init(f.identity,request(Visibility.Public))
    id = initialized.artifact.id
    _ <- fails("session-not-owned",f.artifacts.setEditable(f.other,id,true))
    armed <- f.artifacts.setEditable(f.identity,id,true)
    _ <- IO(assertEquals(armed,ArtifactValues(id,true,0L,None,Vector.empty)))
    _ <- fails("state-conflict",f.artifacts.putValues(f.identity,id,set("k" -> "1")))
    // Its content cannot be read yet, so neither can its values through the content.
    _ <- fails("not-found",f.artifacts.contentValues(id,None,None))
    _ <- fails("not-found",f.artifacts.putContentValues(id,None,None,set("k" -> "1")))
    seen <- f.artifacts.values(f.other,id)
    _ <- IO(assertEquals(seen,armed))
    _ <- f.artifacts.putChunk(f.identity,id,"form.md",0,bytes,SecretCodec.sha256(bytes))
    _ <- f.artifacts.finish(f.identity,id)
    written <- f.artifacts.putContentValues(id,None,None,set("k" -> "1"))
    _ <- IO(assertEquals((written.editable,written.revision,written.entries),(true,1L,Vector(ValueEntry("k","1")))))
    // Opening an upload is no activity of it: left alone it is swept when its session ends, with what was stored for it.
    abandoned <- f.artifacts.init(f.identity,request(Visibility.Public))
    _ <- IO { f.clock.now += f.config.limits.incompleteSessionTtl - 1 }
    _ <- f.artifacts.setEditable(f.identity,abandoned.artifact.id,true)
    early <- f.artifacts.sweep()
    kept <- stored(f,abandoned.artifact.id)
    _ <- IO { f.clock.now += 2 }
    swept <- f.artifacts.sweep()
    gone <- stored(f,abandoned.artifact.id)
    _ <- IO {
      assertEquals((early,kept._1.map(_.editable)),(0,Some(true)))
      assertEquals((swept,gone),(1,(None,Vector.empty,Vector.empty)))
    }
  yield () }}

  test("an edit sets and removes its keys together under the next revision; of two edits of a key the later holds; every edit is kept, the newest first, with its time, author and change") { run { f =>
    val t0 = f.clock.now
    val one = ValueChange(Vector(ValueEntry("b","\"one\""),ValueEntry("a","{\"n\":12345678901234567890}"),ValueEntry("𐀀"," 1.0 ")),Vector.empty)
    val two = ValueChange(Vector(ValueEntry("b","\"two\""),ValueEntry("\ue000 ключ","[null]")),Vector("a","never set"))
    for
      a <- open(f)
      first <- f.artifacts.putContentValues(a.id,None,None,one)
      _ <- IO { f.clock.now = t0 + 5 }
      second <- f.artifacts.putValues(f.other,a.id,two)
      _ <- IO {
        // The order of the keys' UTF-8 bytes, and every value as the text that was sent.
        assertEquals(first,ArtifactValues(a.id,true,1L,Some(t0),Vector(ValueEntry("a","{\"n\":12345678901234567890}"),ValueEntry("b","\"one\""),ValueEntry("𐀀"," 1.0 "))))
        assertEquals(second,ArtifactValues(a.id,true,2L,Some(t0 + 5),Vector(ValueEntry("b","\"two\""),ValueEntry("\ue000 ключ","[null]"),ValueEntry("𐀀"," 1.0 "))))
      }
      manager <- f.artifacts.values(f.identity,a.id)
      reader <- f.artifacts.contentValues(a.id,None,None)
      (page,next) <- f.artifacts.edits(f.identity,a.id,None,50)
      _ <- IO {
        assertEquals(manager,second); assertEquals(reader,second)
        assertEquals(page,Vector(Edit(a.id,2L,t0 + 5,Some(f.other.userId),two),Edit(a.id,1L,t0,None,one)))
        assertEquals(next,None)
      }
    yield ()
  }}

  test("an edit that leaves every value as it is adds no revision, so a repeated request changes nothing; one that changes any value is kept whole") { run { f => for
    a <- open(f)
    first <- f.artifacts.putContentValues(a.id,None,None,set("a" -> "1","b" -> "2"))
    _ <- IO { f.clock.now += 5 }
    again <- f.artifacts.putContentValues(a.id,None,None,set("a" -> "1","b" -> "2"))
    part <- f.artifacts.putValues(f.identity,a.id,set("b" -> "2"))
    absent <- f.artifacts.putValues(f.identity,a.id,ValueChange(Vector.empty,Vector("never set")))
    _ <- IO { assertEquals(again,first); assertEquals(part,first); assertEquals(absent,first) }
    // The text of a value is its identity: another spelling of the same number is another value.
    spelled <- f.artifacts.putValues(f.identity,a.id,set("a" -> "1.0","b" -> "2"))
    (page,_) <- f.artifacts.edits(f.identity,a.id,None,50)
    _ <- IO {
      assertEquals((spelled.revision,spelled.entries),(2L,Vector(ValueEntry("a","1.0"),ValueEntry("b","2"))))
      assertEquals(page.map(edit => (edit.revision,edit.change)),Vector((2L,set("a" -> "1.0","b" -> "2")),(1L,set("a" -> "1","b" -> "2"))))
    }
  yield () }}

  test("whoever may read an artifact's content may read and write its values: anyone for public, the password or its grant for external, a signed-in user's grant for internal, whose user is the author") { run { f => for
    public <- open(f,Visibility.Public)
    external <- open(f,Visibility.External)
    internal <- open(f,Visibility.Internal)
    _ <- f.artifacts.putContentValues(public.id,None,None,set("k" -> "1"))
    _ <- fails("password-required",f.artifacts.contentValues(external.id,None,None))
    _ <- fails("password-required",f.artifacts.putContentValues(external.id,None,None,set("k" -> "1")))
    _ <- fails("password-required",f.artifacts.putContentValues(external.id,None,Some(SecretCodec.token()),set("k" -> "1")))
    password <- f.artifacts.externalPassword(f.identity,external.id).map(_.get)
    (unlocked,_) <- f.artifacts.unlock(external.id,password)
    _ <- f.artifacts.putContentValues(external.id,Some(unlocked),None,set("k" -> "1"))
    byPassword <- f.artifacts.putContentValues(external.id,None,Some(password),set("k" -> "2"))
    seen <- f.artifacts.contentValues(external.id,Some(unlocked),None)
    _ <- IO(assertEquals(seen,byPassword))
    _ <- fails("grant-required",f.artifacts.contentValues(internal.id,None,None))
    _ <- fails("grant-required",f.artifacts.putContentValues(internal.id,None,None,set("k" -> "1")))
    // A grant of another artifact and a password are nothing to an internal artifact.
    _ <- fails("grant-required",f.artifacts.putContentValues(internal.id,Some(unlocked),Some(password),set("k" -> "1")))
    oneTime <- f.artifacts.createGrant(f.other,internal.id)
    (signedIn,_) <- f.artifacts.redeem(internal.id,oneTime)
    written <- f.artifacts.putContentValues(internal.id,Some(signedIn),None,set("k" -> "1"))
    read <- f.artifacts.contentValues(internal.id,Some(signedIn),None)
    _ <- IO(assertEquals(read,written))
    authors <- Vector(public,external,internal).traverse(a => f.artifacts.edits(f.identity,a.id,None,10).map(_._1.map(_.author)))
    _ <- IO(assertEquals(authors,Vector(Vector(None),Vector(None,None),Vector(Some(f.other.userId)))))
    // A change of the access ends the grants of the earlier one, for the values as for the files.
    _ <- f.artifacts.rotate(f.identity,external.id)
    _ <- fails("password-required",f.artifacts.putContentValues(external.id,Some(unlocked),None,set("k" -> "3")))
    _ <- fails("password-required",f.artifacts.contentValues(external.id,None,Some(password)))
    _ <- f.artifacts.patch(f.identity,internal.id,ArtifactPatch(None,Some(Visibility.External),TtlPatch.Unchanged))
    _ <- fails("password-required",f.artifacts.putContentValues(internal.id,Some(signedIn),None,set("k" -> "2")))
    // The values stay with the artifact through the change, and its managers read them whatever the access.
    kept <- f.artifacts.values(f.other,internal.id)
    _ <- IO(assertEquals(kept,written))
  yield () }}

  test("a manager's reads and writes need a live credential and a stored, unexpired artifact; a reader of the content is told no more than for its files") { run { f => for
    a <- open(f)
    _ <- f.artifacts.putValues(f.identity,a.id,set("k" -> "1"))
    unknown = "f"*32
    _ <- Vector(unknown,"not an id").traverse_ { id => for
      _ <- fails("not-found",f.artifacts.values(f.identity,id))
      _ <- fails("not-found",f.artifacts.putValues(f.identity,id,set("k" -> "1")))
      _ <- fails("not-found",f.artifacts.setEditable(f.identity,id,true))
      _ <- fails("not-found",f.artifacts.edits(f.identity,id,None,10))
      _ <- fails("not-found",f.artifacts.contentValues(id,None,None))
      _ <- fails("not-found",f.artifacts.putContentValues(id,None,None,set("k" -> "1")))
    yield () }
    _ <- f.metadata.transaction(tx => tx.put(a.copy(expiresAt=Some(Exact.displayTime(f.clock.now-1)),expiresAtSeconds=Some(f.clock.now-1))))
    _ <- fails("expired",f.artifacts.values(f.identity,a.id))
    _ <- fails("expired",f.artifacts.putValues(f.identity,a.id,set("k" -> "2")))
    _ <- fails("expired",f.artifacts.setEditable(f.identity,a.id,false))
    _ <- fails("expired",f.artifacts.edits(f.identity,a.id,None,10))
    _ <- fails("not-found",f.artifacts.contentValues(a.id,None,None))
    _ <- fails("not-found",f.artifacts.putContentValues(a.id,None,None,set("k" -> "2")))
    revoked = f.identity.copy(tokenDigest=SecretCodec.sha256(SecretCodec.token()))
    b <- open(f)
    _ <- fails("unauthorized",f.artifacts.values(revoked,b.id))
    _ <- fails("unauthorized",f.artifacts.putValues(revoked,b.id,set("k" -> "1")))
    _ <- fails("unauthorized",f.artifacts.setEditable(revoked,b.id,false))
    _ <- fails("unauthorized",f.artifacts.edits(revoked,b.id,None,10))
    untouched <- stored(f,b.id)
    _ <- IO(assertEquals(untouched,(Some(Editing(b.id,true,0L,None,0L)),Vector.empty,Vector.empty)))
  yield () }}

  test("a change that is not well formed is refused before anything is read, whoever sends it") { run { f => for
    a <- open(f)
    _ <- Vector(ValueChange(Vector.empty,Vector.empty),set("" -> "1"),set("k" -> "{"),set("k" -> "1","k" -> "2"),
      ValueChange(Vector(ValueEntry("k","1")),Vector("k"))).traverse_ { change => for
      _ <- fails("bad-envelope",f.artifacts.putValues(f.identity,a.id,change))
      _ <- fails("bad-envelope",f.artifacts.putContentValues(a.id,None,None,change))
    yield () }
    _ <- fails("too-large",f.artifacts.putContentValues(a.id,None,None,set("k" -> ("\"" + "x"*f.config.limits.maxValueBytes + "\""))))
    untouched <- stored(f,a.id)
    _ <- IO(assertEquals(untouched,(Some(Editing(a.id,true,0L,None,0L)),Vector.empty,Vector.empty)))
  yield () }}

  test("the values of one artifact are bounded in keys and in bytes: an edit that would exceed either is refused whole, and one that makes room in the same change is accepted") { run { f => for
    a <- open(f)
    // "a" and "1", "b" and "2": four bytes.
    service <- limited(f,f.config.limits.copy(maxValueKeys=2,maxValuesBytes=8))
    two <- service.putContentValues(a.id,None,None,set("a" -> "1","b" -> "2"))
    _ <- fails("too-large",service.putContentValues(a.id,None,None,set("c" -> "3")))
    _ <- fails("too-large",service.putValues(f.identity,a.id,set("a" -> "0","c" -> "3")))
    _ <- fails("too-large",service.putContentValues(a.id,None,None,set("a" -> "123456")))
    unchanged <- stored(f,a.id)
    _ <- IO(assertEquals((unchanged._1.map(_.revision),unchanged._2,unchanged._3.size),(Some(1L),two.entries,1)))
    replaced <- service.putContentValues(a.id,None,None,set("a" -> "12345"))
    swapped <- service.putContentValues(a.id,None,None,ValueChange(Vector(ValueEntry("c","3")),Vector("a")))
    // Every key of a full artifact gives way to another in one edit; to remove more keys than an artifact can have
    // is refused, whatever they are.
    renewed <- service.putContentValues(a.id,None,None,ValueChange(Vector(ValueEntry("x","1"),ValueEntry("y","2")),Vector("b","c")))
    _ <- fails("too-large",service.putContentValues(a.id,None,None,ValueChange(Vector.empty,Vector("x","p","q"))))
    _ <- IO {
      assertEquals(replaced.entries,Vector(ValueEntry("a","12345"),ValueEntry("b","2")))
      assertEquals((swapped.revision,swapped.entries),(3L,Vector(ValueEntry("b","2"),ValueEntry("c","3"))))
      assertEquals((renewed.revision,renewed.entries),(4L,Vector(ValueEntry("x","1"),ValueEntry("y","2"))))
    }
  yield () }}

  test("the history of one artifact is bounded in edits and in bytes: at either bound further edits are refused and no edit is dropped; reading, closing and opening stay possible") { run { f =>
    def change(n: Int): ValueChange = set("k" -> n.toString)
    def size(n: Int): Long = Exact.utf8(EditRules.encode(change(n))).length.toLong
    for
      a <- open(f)
      counted <- limited(f,f.config.limits.copy(maxEdits=3))
      _ <- (1 to 3).toVector.traverse_(n => counted.putContentValues(a.id,None,None,change(n)))
      _ <- fails("quota-exceeded",counted.putContentValues(a.id,None,None,change(4)))
      _ <- fails("quota-exceeded",counted.putValues(f.identity,a.id,ValueChange(Vector.empty,Vector("k"))))
      // What changes nothing is no edit, at the bound as before it.
      same <- counted.putContentValues(a.id,None,None,change(3))
      _ <- counted.setEditable(f.identity,a.id,false) *> counted.setEditable(f.identity,a.id,true)
      _ <- fails("quota-exceeded",counted.putContentValues(a.id,None,None,change(4)))
      full <- stored(f,a.id)
      _ <- IO {
        assertEquals((same.revision,same.entries),(3L,Vector(ValueEntry("k","3"))))
        assertEquals(full._1,Some(Editing(a.id,true,3L,Some(f.clock.now),size(1) + size(2) + size(3))))
        assertEquals(full._3.map(edit => (edit.revision,edit.change)),Vector((3L,change(3)),(2L,change(2)),(1L,change(1))))
      }
      b <- open(f)
      // Room for the stored form of exactly two of these changes.
      sized <- limited(f,f.config.limits.copy(maxEditHistoryBytes=size(1) + size(2)))
      _ <- sized.putContentValues(b.id,None,None,change(1)) *> sized.putContentValues(b.id,None,None,change(2))
      _ <- fails("quota-exceeded",sized.putContentValues(b.id,None,None,change(3)))
      kept <- stored(f,b.id)
      _ <- IO { assertEquals(kept._2,Vector(ValueEntry("k","2"))); assertEquals(kept._3.map(_.revision),Vector(2L,1L)) }
    yield ()
  }}

  test("the edits are read in pages, the newest first, each page continuing below the last revision of the one before") { run { f => for
    a <- open(f)
    _ <- (1 to 5).toVector.traverse_(n => f.artifacts.putContentValues(a.id,None,None,set("k" -> n.toString)))
    (first,afterFirst) <- f.artifacts.edits(f.identity,a.id,None,2)
    (second,afterSecond) <- f.artifacts.edits(f.other,a.id,afterFirst,2)
    (third,afterThird) <- f.artifacts.edits(f.identity,a.id,afterSecond,2)
    (exact,afterExact) <- f.artifacts.edits(f.identity,a.id,None,5)
    (none,afterNone) <- f.artifacts.edits(f.identity,a.id,Some(1L),2)
    _ <- IO {
      assertEquals((first.map(_.revision),afterFirst),(Vector(5L,4L),Some(4L)))
      assertEquals((second.map(_.revision),afterSecond),(Vector(3L,2L),Some(2L)))
      assertEquals((third.map(_.revision),afterThird),(Vector(1L),None))
      assertEquals((exact.map(_.revision),afterExact),(Vector(5L,4L,3L,2L,1L),None))
      assertEquals((none,afterNone),(Vector.empty,None))
    }
    _ <- Vector(0,-1,f.config.limits.maxListLimit + 1).traverse_(limit => fails("bad-envelope",f.artifacts.edits(f.identity,a.id,None,limit)))
    // `before` is any number: no revision is below one that is not positive, and every revision is below the largest.
    below <- Vector(0L,-1L,Long.MinValue).traverse(before => f.artifacts.edits(f.identity,a.id,Some(before),10))
    (all,afterAll) <- f.artifacts.edits(f.identity,a.id,Some(Long.MaxValue),f.config.limits.maxListLimit)
    _ <- IO {
      assertEquals(below,Vector.fill(3)((Vector.empty[Edit],Option.empty[Long])))
      assertEquals((all.map(_.revision),afterAll),(Vector(5L,4L,3L,2L,1L),None))
    }
    unopened <- uploaded(f)
    (empty,afterEmpty) <- f.artifacts.edits(f.identity,unopened.id,None,10)
    _ <- IO(assertEquals((empty,afterEmpty),(Vector.empty,None)))
    // A page also ends at its bytes: of three edits of 384 KiB, with a small one after each of the first two, the
    // newest two and what lies between them and the oldest are one page; the oldest is the next.
    large <- open(f)
    blob = "\"" + "x"*(f.config.limits.maxValueBytes-2) + "\""
    _ <- (1 to 3).toVector.traverse_ { n =>
      f.artifacts.putContentValues(large.id,None,None,set((0 until 6).map(k => s"k$k" -> blob)*)) *>
        f.artifacts.putContentValues(large.id,None,None,ValueChange(Vector(ValueEntry("k0","0")),Vector.empty)).whenA(n < 3)
    }
    (heavy,afterHeavy) <- f.artifacts.edits(f.identity,large.id,None,50)
    (rest,afterRest) <- f.artifacts.edits(f.identity,large.id,afterHeavy,50)
    _ <- IO {
      assertEquals((heavy.map(_.revision),afterHeavy),(Vector(5L,4L,3L,2L),Some(2L)))
      assertEquals((rest.map(_.revision),afterRest),(Vector(1L),None))
    }
  yield () }}

  test("edits made at the same time are applied one after another: each has a revision of its own, none is lost, and a key that several of them set holds the value of the one with the last revision") { run { f =>
    val writers = 24
    val shared = 8
    for
      a <- open(f)
      answers <- (1 to writers).toVector.parTraverse(n => f.artifacts.putContentValues(a.id,None,None,set(s"shared-${n % shared}" -> n.toString,s"own-$n" -> n.toString)))
      (editing,values,edits) <- stored(f,a.id)
      _ <- IO {
        val revisions = (1L to writers.toLong).toVector
        assertEquals(answers.map(_.revision).sorted,revisions)
        assertEquals((editing.map(_.revision),edits.map(_.revision)),(Some(writers.toLong),revisions.reverse))
        val held = values.map(entry => entry.key -> entry.json).toMap
        assertEquals(held.size,writers + shared)
        (1 to writers).foreach(n => assertEquals(held.get(s"own-$n"),Some(n.toString)))
        (0 until shared).foreach { key =>
          val last = edits.filter(_.change.set.exists(_.key == s"shared-$key")).maxBy(_.revision)
          assertEquals(held.get(s"shared-$key"),last.change.set.find(_.key == s"shared-$key").map(_.json))
        }
        // An answer is the values right after its own edit: it holds what that edit set, and as many keys as the
        // edits up to its revision had set.
        answers.foreach { answer =>
          val own = edits.find(_.revision == answer.revision).get.change.set
          assert(own.forall(answer.entries.contains),answer.revision)
          assertEquals(answer.entries.size,edits.filter(_.revision <= answer.revision).flatMap(_.change.set.map(_.key)).distinct.size)
        }
      }
    yield ()
  }}

  test("what is entered is found by no search and no catalogue query, and leaves the search version of its artifact as it was") { run { f =>
    val search = new Search(f.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None)
    val nowhere = wire.SearchFilter(None,None,None,Nil,None,None)
    def searched(text: String): IO[List[String]] =
      search.query(f.other,wire.SearchQuery(text,wire.SearchMode.Lexical,nowhere,10,None),f.config.apiOrigin).map(_.hits.map(_.artifact.artifactId))
    def listed(text: String): IO[Vector[String]] = new Catalogue(f.artifacts,f.config.limits,f.clock)
      .list(f.other,wire.CatalogueQuery(text,true,None,None,wire.CatalogueSort.CreatedAt,wire.SortDirection.Desc,10,None,Nil,None,None)).map(_._1.map(_.id))
    def version(id: String): IO[List[String]] =
      search.query(f.other,wire.SearchQuery("namedneedle",wire.SearchMode.Lexical,nowhere,10,None),f.config.apiOrigin).map(_.hits.filter(_.artifact.artifactId == id).map(_.sourceVersion))
    for
      initialized <- f.artifacts.init(f.identity,request(Visibility.Public).copy(name="namedneedle"))
      _ <- f.artifacts.putChunk(f.identity,initialized.artifact.id,"form.md",0,bytes,SecretCodec.sha256(bytes))
      a <- f.artifacts.finish(f.identity,initialized.artifact.id)
      _ <- f.artifacts.setEditable(f.identity,a.id,true)
      before <- version(a.id)
      _ <- f.artifacts.putContentValues(a.id,None,None,set("enteredkeyword" -> "\"enteredvalueword\""))
      found <- Vector("enteredkeyword","enteredvalueword").traverse(searched)
      inCatalogue <- Vector("enteredkeyword","enteredvalueword").traverse(listed)
      byName <- (searched("namedneedle"),listed("namedneedle")).tupled
      after <- version(a.id)
      _ <- IO {
        assertEquals(found,Vector.fill(2)(List.empty[String]))
        assertEquals(inCatalogue,Vector.fill(2)(Vector.empty[String]))
        assertEquals(byName,(List(a.id),Vector(a.id)))
        assertEquals((before.size,after),(1,before))
      }
    yield ()
  }}

  test("an edit takes effect whole or not at all, and the store refuses a revision an artifact already has") { run { f => for
    a <- open(f)
    first <- f.artifacts.putContentValues(a.id,None,None,set("a" -> "1","b" -> "2"))
    before <- stored(f,a.id)
    failed <- f.metadata.transaction { tx =>
      tx.putEdit(Edit(a.id,2L,f.clock.now,None,ValueChange(Vector(ValueEntry("a","9")),Vector("b"))))
      tx.putEditing(before._1.get.copy(revision=2L))
      throw DomainError("unavailable")
    }.attempt
    duplicate <- f.metadata.transaction(_.putEdit(Edit(a.id,1L,f.clock.now,None,set("a" -> "9")))).attempt
    after <- stored(f,a.id)
    _ <- IO { assert(failed.isLeft); assert(duplicate.isLeft); assertEquals(after,before); assertEquals(after._2,first.entries) }
  yield () }}

  test("values and edits leave with their artifact, by a manager's deletion and by the sweep of an expired one, and never with another's") { run { f => for
    deleted <- open(f)
    expired <- open(f)
    other <- open(f)
    _ <- Vector(deleted,expired,other).traverse_(a => f.artifacts.putContentValues(a.id,None,None,set("k" -> "1","l" -> "2")))
    _ <- f.artifacts.delete(f.other,deleted.id)
    _ <- f.metadata.transaction(tx => tx.put(expired.copy(expiresAt=Some(Exact.displayTime(f.clock.now-1)),expiresAtSeconds=Some(f.clock.now-1))))
    removed <- f.artifacts.sweep()
    gone <- Vector(deleted,expired).traverse(a => stored(f,a.id))
    left <- stored(f,other.id)
    _ <- IO {
      assertEquals(removed,1)
      gone.foreach(assertEquals(_,(None,Vector.empty,Vector.empty)))
      assertEquals((left._1.map(_.revision),left._2.size,left._3.size),(Some(1L),2,1))
    }
    _ <- fails("not-found",f.artifacts.values(f.identity,deleted.id))
  yield () }}

final class ValuesMemorySuite extends ValuesContract(MemoryLeg)
final class ValuesPostgresSuite extends ValuesContract(PostgresLeg)
