package ponygirls.retrieval.contract

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** What the contract of the ledger of adopted manifests asks of an implementation beyond the port. */
private[retrieval] trait LedgerBackend {
  /** A ledger store of `namespace` over the backend's durable rows: another object at each call, over the same rows. */
  def ledger(namespace: String): ManifestLedgerStore
}
/** The in-memory ledger: rows of its own for each backend. */
private[retrieval] final class MemoryLedgerBackend extends LedgerBackend {
  private val rows=new MemoryManifestLedger.Rows
  def ledger(namespace: String): ManifestLedgerStore = ManifestLedgerStore.memory(new MemoryManifestLedger(namespace,rows))
}
/** A store held to its word that `work` runs once: each unit of work counts the calls of its `work`, and fails
  * where the store made another number of them. None is the number of a unit that the store failed before it began;
  * every unit that succeeds, and every one that `work` failed, made one. */
private[retrieval] final class CountedStore(inner: ManifestLedgerStore) extends ManifestLedgerStore {
  def unit[A](work: ManifestLedger => A): IO[A] = IO.defer {
    val calls=new AtomicInteger
    inner.unit { ledger => calls.incrementAndGet(); work(ledger) }.attempt.flatMap { outcome =>
      IO(munit.Assertions.assert(calls.get==1 || (calls.get==0 && outcome.isLeft),s"a unit of work ran its work ${calls.get} times")) *> IO.fromEither(outcome)
    }
  }
}
/** One namespace of a backend for one case, through the production seam. */
private[retrieval] final class LedgerFixture(backend: LedgerBackend) {
  val namespace="controlled-"+UUID.randomUUID().toString
  /** Another store object over the same rows of the namespace; every unit of work of it counts the calls of its work
    * ([[CountedStore]]). */
  def open(): ManifestLedgerStore = new CountedStore(backend.ledger(namespace))
  val store: ManifestLedgerStore = open()
  def unit[A](work: ManifestLedger => A): A = store.unit(work).unsafeRunSync()
  def adopt(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): AdoptedManifest = unit(_.adopt(manifest,source,at))
  /** What the ledger holds: the current adoption and every adoption, the last one first. */
  def held: (Option[AdoptedManifest],List[AdoptedManifest]) = unit(ledger => (ledger.current,ledger.history(ManifestLedger.MaxHistory)))
  /** Another namespace of the same backend. */
  def beside(): LedgerFixture = new LedgerFixture(backend)
}
private[retrieval] object LedgerFixtures {
  val details=ManifestDetails("Controlled model","a"*64,"controlled-runtime 1.0","float32","mean",512,8,List(8,4,2))
  /** A reported manifest: 4 dimensions of a model that computes 8. */
  val first=EmbeddingManifest(EmbeddingSpace("controlled-fixture","immutable-v1",4,false,"query: ","document: ","cosine"),Some(details))
  val second=revision(2)
  /** A manifest of an id of its own for each `n`. */
  def revision(n: Int): EmbeddingManifest = first.copy(space=first.space.copy(revision=s"immutable-v$n"))
  val start=Instant.parse("2026-12-05T10:00:00.000001Z")
}

/** The ledger of adopted manifests, stated against the port ([[ManifestLedger]] in the units of work of a
  * [[ManifestLedgerStore]]) and run on every implementation by a class in the module of that store's adapter. */
abstract class ManifestLedgerContractTest extends munit.FunSuite {
  import ControlledFixtures.refusal
  import LedgerFixtures.*
  import ManifestSource.{Declared,Reported}
  /** The backend of a case; rows of its own at each call where the implementation has them to give. */
  protected def backend(): LedgerBackend
  protected def fixture(): LedgerFixture = new LedgerFixture(backend())
  private def refused[A](run: => A): String = refusal(intercept[RetrievalError](run))

  test("ML: before the first adoption there is no current manifest and no history") {
    val f=fixture()
    assertEquals(f.held,(None,Nil))
    assertEquals(f.unit(_.history(1)),Nil)
  }
  test("ML: the first adoption is the answer, the current adoption and the whole history; its time is cut to the microsecond, never rounded up") {
    val f=fixture()
    val adopted=f.adopt(first,Reported,Instant.parse("2026-12-05T23:59:59.999999999Z"))
    assertEquals(adopted,AdoptedManifest(first,Reported,Instant.parse("2026-12-05T23:59:59.999999Z")))
    assertEquals(f.held,(Some(adopted),List(adopted)))
    // A time of whole microseconds is kept as it is.
    val exact=f.beside(); val kept=exact.adopt(first,Reported,start)
    assertEquals(kept.adoptedAt,start)
    assertEquals(exact.held,(Some(kept),List(kept)))
  }
  test("ML: a manifest of the current adoption's id is not adopted again: nothing is written and the answer is the current adoption, whatever details, source and time are passed") {
    val f=fixture(); val held=f.adopt(first,Reported,start)
    val declared=first.copy(details=None); val described=first.copy(details=Some(details.copy(runtime="another runtime",weights="b"*64)))
    List((first,Reported,start.plusSeconds(1)),(declared,Declared,start.plusSeconds(2)),(described,Reported,start.minusSeconds(3))).foreach { (manifest,source,at) =>
      assertEquals(manifest.id,first.id)
      assertEquals(f.adopt(manifest,source,at),held)
      assertEquals(f.held,(Some(held),List(held)))
    }
  }
  test("ML: a manifest of another id becomes the current adoption, and the history lists the last adoption first") {
    val f=fixture()
    val one=f.adopt(first,Reported,start); val two=f.adopt(second,Reported,start.plusSeconds(60))
    assertEquals(two,AdoptedManifest(second,Reported,start.plusSeconds(60)))
    assertEquals(f.held,(Some(two),List(two,one)))
  }
  test("ML: a manifest that was current earlier is adopted anew, as it is given then") {
    val f=fixture()
    val one=f.adopt(first,Reported,start); val two=f.adopt(second,Reported,start.plusSeconds(60))
    val again=first.copy(details=None)
    val three=f.adopt(again,Declared,start.plusSeconds(120))
    assertEquals(three,AdoptedManifest(again,Declared,start.plusSeconds(120)))
    assertEquals(f.held,(Some(three),List(three,two,one)))
    assertEquals((three.manifest.id,one.manifest.details),(one.manifest.id,Some(details)))
  }
  test("ML: the order is that of the adoptions and not of their times: an adoption with an earlier time than its predecessor's is the current one") {
    val f=fixture()
    val one=f.adopt(first,Reported,start); val two=f.adopt(second,Reported,start.minusSeconds(3600)); val three=f.adopt(revision(3),Reported,start.minusSeconds(60))
    assertEquals(f.held,(Some(three),List(three,two,one)))
  }
  test("ML: a manifest comes back as it was given: every text and width of its details, and no details for a declared manifest") {
    val f=fixture()
    // Texts beyond ASCII and beyond the Basic Multilingual Plane, quotation marks, backslashes, control characters below
    // U+0020 and NUL. (No character of U+007F to U+009F: no text of a manifest holds one.)
    val reported=EmbeddingManifest(EmbeddingSpace("mod\u00e8le/\u6a21\u578b \"q\" \\ \ud83d\udc34","r\u00e9vision\ttab\nline\u0000nul",4,true,"  query:\u2028 ","","cosine"),
      Some(ManifestDetails("Nom \"cit\u00e9\" \\ \u6a21\u578b\u0000\u001f","c"*64,"runtime\r\n2","bfloat16"," mean ",8192,768,List(768,512,4,256))))
    val declared=EmbeddingManifest(EmbeddingSpace("declared/model","2026-12-05",1536,false,"","passage: ","cosine"),None)
    val one=f.adopt(reported,Reported,start); val two=f.adopt(declared,Declared,start.plusSeconds(1))
    assertEquals((one,two),(AdoptedManifest(reported,Reported,start),AdoptedManifest(declared,Declared,start.plusSeconds(1))))
    assertEquals(f.held,(Some(two),List(two,one)))
    assertEquals(f.held._2.map(_.manifest.details),List(None,reported.details))
  }
  test("ML: a manifest of the greatest texts within the document's bound comes back as it was given; one whose document is beyond the bound is model-identity and nothing is written") {
    val f=fixture()
    def greatest(character: String): EmbeddingManifest = {
      val name=character*EmbeddingManifest.MaxNameLength; val prefix=character*EmbeddingManifest.MaxPrefixLength
      EmbeddingManifest(EmbeddingSpace(name,name,4,false,prefix,prefix,"cosine"),Some(details.copy(name=name,runtime=name,dtype=name,pooling=name)))
    }
    // A document writes a control character as six bytes and a character of three bytes as itself.
    val beyond=greatest("\u0001"); val within=greatest("\u6a21")
    assert(beyond.json.noSpaces.getBytes(UTF_8).length>EmbeddingManifest.MaxBytes)
    assertEquals(refused(f.adopt(beyond,Reported,start)),"model-identity")
    assertEquals(f.held,(None,Nil))
    val adopted=f.adopt(within,Reported,start)
    assertEquals(adopted,AdoptedManifest(within,Reported,start))
    assertEquals(f.held,(Some(adopted),List(adopted)))
  }
  test("ML: namespaces do not see each other") {
    val f=fixture(); val other=f.beside()
    val one=f.adopt(first,Reported,start)
    assertEquals(other.held,(None,Nil))
    val two=other.adopt(second,Declared,start.plusSeconds(1))
    val same=other.adopt(first,Reported,start.plusSeconds(2))
    assertEquals(f.held,(Some(one),List(one)))
    assertEquals(other.held,(Some(same),List(same,two)))
    assertEquals(same.adoptedAt,start.plusSeconds(2))
  }
  test("ML: a unit of work reads what it wrote: two adoptions of one unit are kept in their order") {
    val f=fixture()
    val (one,two,current,last,all)=f.unit { ledger =>
      val one=ledger.adopt(first,Reported,start); val two=ledger.adopt(second,Reported,start.plusSeconds(1))
      (one,two,ledger.current,ledger.history(1),ledger.history(2))
    }
    assertEquals((current,last,all),(Some(two),List(two),List(two,one)))
    assertEquals(f.held,(Some(two),List(two,one)))
  }
  test("ML: the work of a unit of work runs once: where it returns, where it throws, and where the ledger refuses") {
    val f=fixture(); val calls=new AtomicInteger
    val held=f.unit { ledger => calls.incrementAndGet(); ledger.adopt(first,Reported,start) }
    assertEquals(calls.get,1)
    assertEquals(f.unit { ledger => calls.incrementAndGet(); ledger.adopt(first.copy(details=None),Declared,start.plusSeconds(1)) },held)
    assertEquals(calls.get,2)
    intercept[IllegalStateException](f.unit { ledger => calls.incrementAndGet(); ledger.adopt(second,Reported,start.plusSeconds(2)); throw new IllegalStateException("controlled failure") })
    assertEquals(calls.get,3)
    assertEquals(refused(f.unit { ledger => calls.incrementAndGet(); ledger.history(0) }),"invalid")
    assertEquals(calls.get,4)
    assertEquals(f.unit { ledger => calls.incrementAndGet(); (ledger.current,ledger.history(ManifestLedger.MaxHistory)) },(Some(held),List(held)))
    assertEquals(calls.get,5)
  }
  test("ML: a unit of work that throws after an adoption leaves nothing") {
    val f=fixture()
    intercept[IllegalStateException](f.unit { ledger => ledger.adopt(first,Reported,start); throw new IllegalStateException("controlled failure") })
    assertEquals(f.held,(None,Nil))
    val held=f.adopt(first,Reported,start)
    val seen=new java.util.concurrent.atomic.AtomicReference(Option.empty[AdoptedManifest])
    intercept[IllegalStateException](f.unit { ledger =>
      ledger.adopt(second,Reported,start.plusSeconds(1)); ledger.adopt(revision(3),Reported,start.plusSeconds(2))
      seen.set(ledger.current)
      throw new IllegalStateException("controlled failure")
    })
    assertEquals(seen.get.map(_.manifest),Some(revision(3)))
    assertEquals(f.held,(Some(held),List(held)))
  }
  test("ML: another store object over the same rows reads what the first wrote, and adopts after it") {
    val f=fixture(); val one=f.adopt(first,Reported,start)
    val other=f.open()
    assertEquals(other.unit(ledger => (ledger.current,ledger.history(ManifestLedger.MaxHistory))).unsafeRunSync(),(Some(one),List(one)))
    assertEquals(other.unit(_.adopt(first.copy(details=None),Declared,start.plusSeconds(1))).unsafeRunSync(),one)
    val two=other.unit(_.adopt(second,Reported,start.plusSeconds(2))).unsafeRunSync()
    assertEquals(f.held,(Some(two),List(two,one)))
  }
  test("ML: history gives the last adoptions, at most its limit; a limit outside 1 to MaxHistory is invalid") {
    val f=fixture()
    val outside=List(0,-1,Int.MinValue,ManifestLedger.MaxHistory+1,Int.MaxValue)
    outside.foreach(limit => assertEquals(refused(f.unit(_.history(limit))),"invalid",limit.toString))
    val adopted=(1 to 5).toList.map(n => f.adopt(revision(n),Reported,start.plusSeconds(n))).reverse
    List(1,2,4,5,6,ManifestLedger.MaxHistory).foreach(limit => assertEquals(f.unit(_.history(limit)),adopted.take(limit),limit.toString))
    outside.foreach(limit => assertEquals(refused(f.unit(_.history(limit))),"invalid",limit.toString))
  }
  test("ML: a manifest outside its bounds is model-identity and nothing is written, also when its id is the current adoption's") {
    val f=fixture()
    val outside=List(first.copy(space=first.space.copy(model="")),first.copy(space=first.space.copy(model="m"*(EmbeddingManifest.MaxNameLength+1))),
      first.copy(space=first.space.copy(dimensions=3)),first.copy(space=first.space.copy(queryPrefix="\u0085")),first.copy(details=Some(details.copy(weights="A"*64))))
    outside.foreach(manifest => assertEquals(refused(f.adopt(manifest,Reported,start)),"model-identity",manifest.toString))
    assertEquals(f.held,(None,Nil))
    val held=f.adopt(first,Reported,start)
    val unbounded=first.copy(details=Some(details.copy(maxInputTokens=0)))
    assertEquals(unbounded.id,first.id)
    (unbounded::outside).foreach(manifest => assertEquals(refused(f.adopt(manifest,Reported,start.plusSeconds(1))),"model-identity",manifest.toString))
    // A unit that adopts and is then refused leaves nothing either.
    assertEquals(refused(f.unit { ledger => ledger.adopt(second,Reported,start.plusSeconds(2)); ledger.adopt(unbounded,Reported,start.plusSeconds(3)) }),"model-identity")
    assertEquals(f.held,(Some(held),List(held)))
  }
  test("ML: a manifest with a text that UTF-8 cannot encode is model-identity and nothing is written") {
    val f=fixture()
    val unpaired="unpaired \ud800 surrogate"
    List(first.copy(space=first.space.copy(model=unpaired)),first.copy(space=first.space.copy(documentPrefix=unpaired)),first.copy(details=Some(details.copy(name=unpaired))))
      .foreach(manifest => assertEquals(refused(f.adopt(manifest,Reported,start)),"model-identity"))
    assertEquals(f.held,(None,Nil))
  }
  test("ML: an adoption's time is from ManifestLedger.FirstTime to LastTime, both included; a time one step beyond either is invalid and nothing is written, also when the manifest's id is the current adoption's") {
    val f=fixture()
    val outside=List(ManifestLedger.FirstTime.minusNanos(1),ManifestLedger.LastTime.plusNanos(1),Instant.MIN,Instant.MAX)
    outside.foreach(at => assertEquals(refused(f.adopt(first,Reported,at)),"invalid",at.toString))
    assertEquals(f.held,(None,Nil))
    val one=f.adopt(first,Reported,ManifestLedger.FirstTime); val two=f.adopt(second,Reported,ManifestLedger.LastTime)
    assertEquals((one.adoptedAt,two.adoptedAt),(ManifestLedger.FirstTime,ManifestLedger.LastTime))
    outside.foreach { at =>
      assertEquals(refused(f.adopt(second,Reported,at)),"invalid",at.toString)
      assertEquals(refused(f.adopt(revision(3),Reported,at)),"invalid",at.toString)
      // The manifest's bounds come first.
      assertEquals(refused(f.adopt(first.copy(space=first.space.copy(model="")),Reported,at)),"model-identity",at.toString)
    }
    assertEquals(f.held,(Some(two),List(two,one)))
  }
  test("ML: units of work that adopt one manifest at the same time make one adoption: each answers it, or fails by the store because another writer committed first") {
    val f=fixture()
    val Units=8
    val outcomes=(1 to Units).toList.parTraverse(n => f.open().unit(_.adopt(first,Reported,start.plusSeconds(n))).attempt).unsafeRunSync()
    val (current,history)=f.held
    assertEquals(history.size,1)
    assertEquals(current,history.headOption)
    val answers=outcomes.collect { case Right(adopted) => adopted }
    assert(answers.nonEmpty)
    assertEquals(answers.distinct,history)
    outcomes.collect { case Left(failure) => failure }.foreach {
      case StorageFailure(StorageFailureClass.ConflictWithWriter,_) => ()
      case other => throw other
    }
  }
  test("ML: units of work that adopt different manifests at the same time are adoptions one after another: the history holds each one once, and the current one is its first") {
    val f=fixture()
    val Units=8
    val outcomes=(1 to Units).toList.parTraverse(n => f.open().unit(_.adopt(revision(n),Reported,start.plusSeconds(n))).attempt).unsafeRunSync()
    val (current,history)=f.held
    val answers=outcomes.collect { case Right(adopted) => adopted }
    assert(answers.nonEmpty)
    assertEquals(history.toSet,answers.toSet)
    assertEquals(history.size,answers.size)
    assertEquals(current,history.headOption)
    outcomes.collect { case Left(failure) => failure }.foreach {
      case StorageFailure(StorageFailureClass.ConflictWithWriter,_) => ()
      case other => throw other
    }
  }
}
/** The contract on the in-memory ledger. */
class MemoryManifestLedgerContractTest extends ManifestLedgerContractTest {
  protected def backend(): LedgerBackend = new MemoryLedgerBackend
}
