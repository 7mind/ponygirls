package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.http4s.Status

/** The raw store's port on every store that has it ([[RawStore]]; slice F6b of the storage ports): a revision's raw
  * files whole (`raw`) and, to a browser session, in byte windows (`manifest`, `pin`, `window`). A case for each
  * sentence of the port: windows of every size concatenate to the bytes `raw` answers, of one file of lines, of
  * several files and where a window cuts a character; a pinned file reads the same whatever the head becomes; the
  * session is judged first and at every call, so that a sign-out, a disabling, a revoked sharing and a purge refuse
  * the next window, pin and manifest while another reader's go on; `raw` judges the visibility alone, names the
  * revision of its bytes while revisions arrive, and is held to the raw read bound, which bounds no window; a window
  * that is not within its file and a pin of another store are refused. The sessions are those of a process's `Auth`
  * over the store (ContractStore.auth), and the judgement handed to the store is that `Auth`'s re-check on the view
  * of the read's unit, as [[RawStream]] hands it. The store's windows are of [[RawStoreContract.window]] bytes
  * (ContractStore.raws).
  *
  * The last three cases are [[RawStream]]'s over the port, without the routes: what a download answers (the
  * headers of its file, the bytes in chunks of the store's size of a window, a range, the manifest), a body that
  * ends short of its length when a window is refused, with the stream's log line, and the permits. They are
  * RawStreamTest's content on both stores; that suite stays PostgreSQL's, with the routes. PostgreSQL's alone, there
  * and in OversizeGuardTest: the routes and what the account boundary refuses before a store is asked, and what is
  * arranged or read by SQL (the layouts, a reader without the raw segments). */
abstract class RawStoreContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import AccountFixtures.*
  import RawStoreContract.*
  import UploadFixtures.{Content,header,pi,request,source}
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  private def utf8(text: String): Array[Byte] = text.getBytes(UTF_8)
  private def described(files: List[RawFile]): List[RawFileInfo] = files.zipWithIndex.map((file,index) => RawFileInfo(index,file.path,Wire.hash(file.content),utf8(file.content).length.toLong))
  private val sessionNotFound=Some(DomainError("not-found","session not found"))
  private val revisionNotFound=Some(DomainError("not-found","content view not found"))
  private val fileNotFound=Some(DomainError("not-found","raw file not found"))

  /** One browser session of `login` and the port's reads as that session makes them: each with the session's
    * judgement, `auth`'s re-check on the view of the read's own unit. */
  private final class Reader(raws: RawStore,auth: Auth,login: String) {
    val (cookie,identity)=session(auth,login)
    private val judged: AccountReading => Unit = unit => { auth.currentBrowser(unit,identity); () }
    def manifest(id: UUID,revision: Option[Int]): RawManifest = raws.manifest(identity.user.id,judged,id,revision)
    def pin(id: UUID,revision: Int,file: Int): RawStore.Pin = raws.pin(identity.user.id,judged,id,revision,file)
    def window(pin: RawStore.Pin,from: Long,until: Long): Array[Byte] = raws.window(identity.user.id,judged,pin,from,until)
    /** The pinned file from `from` on, in windows of `size`. */
    def read(pin: RawStore.Pin,size: Int,from: Long=0): List[Byte] =
      (from until pin.file.bytes by size.toLong).toList.flatMap(at => window(pin,at,math.min(pin.file.bytes,at+size)).toList)
    /** What the three reads of the session answer of file 0 of `revision`: None where the read is answered. */
    def refusals(pinned: RawStore.Pin): List[Option[DomainError]] =
      List(refusal(window(pinned,0,1)),refusal(pin(pinned.id,pinned.revision,0)),refusal(manifest(pinned.id,Some(pinned.revision))),refusal(manifest(pinned.id,None)))
    def signOut(): Unit = auth.logout(identity)
  }
  private val accepted=List.fill(4)(Option.empty[DomainError])
  private def refused(as: Option[DomainError]): List[Option[DomainError]] = List.fill(4)(as)

  // One file of lines, with characters that a window cuts: three revisions, each the one before and more lines.
  private val first=header(3)++pi("u1","s","user","first question λ🐎",1)++pi("a1","u1","assistant","an answer with 🐎🐎 and ünïcode",2)
  private val second=first++Content(List("{}"),Nil)
  private val third=second++Content(List("""{"type":"custom","data":"λλλ🐎🐎 a line longer than a window"}"""),Nil)
  /** A source of `owner` with the three revisions. */
  private def lines(s: ContractStore,owner: String="a"): UUID = {
    val identity=source()
    val id=s.archive.ingest(owner,request(identity,0,first)).sessionId
    s.archive.ingest(owner,request(identity,1,second)); s.archive.ingest(owner,request(identity,2,third))
    id
  }
  // Several files in one revision, the second without a final newline.
  private val several=List(RawFile("a.jsonl","",first.raw),RawFile("sub/b.jsonl","","""{"type":"custom","data":"λ🐎 second file"}"""),RawFile("c.jsonl","",second.raw))
    .map(file => file.copy(sha256=Wire.hash(file.content)))
  private def files(s: ContractStore,owner: String="a"): UUID =
    s.archive.ingest(owner,request(source(),0,first).copy(digest=Wire.hash(several.map(_.content).mkString),files=several)).sessionId

  on(StorePart.Accounts,StorePart.Raw)("windows of every size concatenate to the bytes raw answers, in any order: one file of lines in each of its revisions, several files of one revision, characters that a window cuts; the manifest is what raw's files are, and a pin is its file of the manifest with the store's size of a window") { store { s =>
    val raws=s.raws(window); val reader=new Reader(raws,s.auth(s.config),"a")
    val one=lines(s); val many=files(s)
    List(one -> List(first,second,third).map(content => List(RawFile("session.jsonl",Wire.hash(content.raw),content.raw))),many -> List(several)).foreach { (id,revisions) =>
      revisions.zipWithIndex.foreach { (expected,index) =>
        val revision=index+1
        val whole=raws.raw("a",id,Some(revision))
        assertEquals((whole.files,whole.revision),(expected,revision),s"raw of revision $revision")
        val manifest=reader.manifest(id,Some(revision))
        assertEquals(manifest,RawManifest(id,revision,described(expected)),s"the manifest of revision $revision")
        expected.zipWithIndex.foreach { (file,number) =>
          val bytes=utf8(file.content).toList
          val pin=reader.pin(id,revision,number)
          assertEquals((pin.id,pin.revision,pin.file,pin.windowBytes),(id,revision,manifest.files(number),window),s"the pin of file $number of revision $revision")
          // Every file in windows of the store's size and of a size that divides nothing; a short one in every size.
          val sizes=if(bytes.length<64) (1 to window).toList else List(5,window)
          sizes.foreach(size => assertEquals(reader.read(pin,size),bytes,s"file $number of revision $revision in windows of $size"))
          // Windows of one pin in another order, and one window from the middle of the file.
          val starts=(0L until pin.file.bytes by window.toLong).toList
          assertEquals(starts.reverse.map(at => reader.window(pin,at,math.min(pin.file.bytes,at+window)).toList).reverse.flatten,bytes,s"file $number of revision $revision, the last window first")
          assertEquals(reader.window(pin,5,11).toList,bytes.slice(5,11),s"file $number of revision $revision, bytes 5 to 10")
        }
      }
      assertEquals(reader.manifest(id,None),reader.manifest(id,Some(revisions.size)),"the manifest without a revision is the head's")
      assertEquals(raws.raw("a",id,None),raws.raw("a",id,Some(revisions.size)),"raw without a revision is the head's")
    }
    // Where a window cuts a character the bytes are still the file's: each of these windows ends inside one.
    val pin=reader.pin(one,1,0); val bytes=utf8(first.raw)
    val cut=(1 until bytes.length).filter(at => (bytes(at)&0xC0)==0x80)
    assert(cut.size>=8,"the file has characters of several bytes")
    cut.foreach(at => assertEquals(reader.window(pin,math.max(0,at-3).toLong,at.toLong).toList,bytes.slice(math.max(0,at-3),at).toList,s"a window that ends at byte $at"))
  }}

  on(StorePart.Accounts,StorePart.Raw)("a pinned file reads the same after an append and after a replacement of the head: the windows not yet read, and the file read again; a pin, a manifest and raw of the earlier revision answer as before, and those without a revision follow the head") { store { s =>
    val raws=s.raws(window); val reader=new Reader(raws,s.auth(s.config),"a")
    val identity=source()
    val id=s.archive.ingest("a",request(identity,0,first)).sessionId
    val bytes=utf8(first.raw).toList
    val pin=reader.pin(id,1,0); val manifest=reader.manifest(id,Some(1))
    assertEquals(reader.window(pin,0,window).toList,bytes.take(window))
    // An append: the head's file is the pinned one and more lines.
    s.archive.ingest("a",request(identity,1,second))
    assertEquals(reader.window(pin,window,2*window).toList,bytes.slice(window,2*window),"the next window after the append")
    assertEquals(reader.read(pin,window,2*window),bytes.drop(2*window),"the rest after the append")
    // A replacement: the head's file begins with other bytes.
    val replaced=header(4)++pi("u9","s","user","another session altogether",1)
    s.archive.ingest("a",request(identity,2,replaced))
    assertEquals(reader.read(pin,window),bytes,"the pinned file after the replacement")
    assertEquals(reader.read(pin,3),bytes,"the pinned file after the replacement, in other windows")
    val again=reader.pin(id,1,0)
    assertEquals((again.file,reader.read(again,window)),(pin.file,bytes),"a new pin of the earlier revision")
    assertEquals((reader.manifest(id,Some(1)),raws.raw("a",id,Some(1)).files.map(_.content)),(manifest,List(first.raw)))
    assertEquals(List(1,2,3).map(revision => reader.read(reader.pin(id,revision,0),window)),List(first,second,replaced).map(content => utf8(content.raw).toList))
    assertEquals((reader.manifest(id,None).revision,raws.raw("a",id,None).files.map(_.content),raws.raw("a",id,None).revision),(3,List(replaced.raw),3))
  }}

  on(StorePart.Accounts,StorePart.Raw)("each window, pin and manifest judges its session and the visibility again: after a sign-out, a disabling of the reader, a disabling of the owner, a revoked sharing and a purge the next ones are refused, by the judgement or as a session that is not found, while another session's and another source's go on") { store { s =>
    val raws=s.raws(window); val auth=s.auth(s.config)
    val id=lines(s); val other=lines(s); val bytes=utf8(third.raw).toList
    s.share("a","b")
    val owner=new Reader(raws,auth,"a"); val second=new Reader(raws,auth,"a"); val sharing=new Reader(raws,auth,"b")
    val pins=List(owner,second,sharing).map(reader => reader -> reader.pin(id,3,0)).toMap
    val elsewhere=owner.pin(other,3,0)
    pins.foreach((reader,pin) => assertEquals(reader.window(pin,0,window).toList,bytes.take(window)))
    /** The rest of the pinned file, from the second window on, as `reader` now reads it. */
    def rest(reader: Reader): List[Byte] = reader.read(pins(reader),window,window)
    // A sign-out ends that session's reads and no other's.
    second.signOut()
    assertEquals(second.refusals(pins(second)),refused(sessionRefused),"the session that signed out")
    assertEquals((owner.refusals(pins(owner)),sharing.refusals(pins(sharing)),rest(owner),rest(sharing)),(accepted,accepted,bytes.drop(window),bytes.drop(window)),"the other sessions after the sign-out")
    // A disabled reader is refused by the judgement; enabled again, its session reads on.
    s.disable("b")
    assertEquals(sharing.refusals(pins(sharing)),refused(sessionRefused),"the disabled reader")
    assertEquals((owner.refusals(pins(owner)),rest(owner)),(accepted,bytes.drop(window)),"the owner while the reader is disabled")
    s.enable("b")
    assertEquals((sharing.refusals(pins(sharing)),rest(sharing)),(accepted,bytes.drop(window)),"the reader enabled again")
    // A disabled owner: its own session is refused by the judgement, and its sources are no longer anyone's to read.
    s.disable("a")
    assertEquals((owner.refusals(pins(owner)),sharing.refusals(pins(sharing))),(refused(sessionRefused),refused(sessionNotFound)),"the disabled owner")
    assertEquals(refusal(raws.raw("b",id,Some(3))),sessionNotFound,"raw of a disabled owner's source")
    s.enable("a")
    assertEquals((rest(owner),rest(sharing)),(bytes.drop(window),bytes.drop(window)),"the owner enabled again")
    // A revoked sharing: the reader's session is live, and the source is not found for it.
    s.revokeSharing("a","b")
    assertEquals(sharing.refusals(pins(sharing)),refused(sessionNotFound),"after the sharing was revoked")
    assertEquals(refusal(raws.raw("b",id,Some(3))),sessionNotFound,"raw after the sharing was revoked")
    assertEquals((owner.refusals(pins(owner)),rest(owner)),(accepted,bytes.drop(window)),"the owner after the sharing was revoked")
    // A purge: the source is not found for its owner either, and the owner's other source reads on.
    assertEquals(owner.window(elsewhere,0,window).toList,bytes.take(window))
    s.purge(id)
    assertEquals(owner.refusals(pins(owner)),refused(sessionNotFound),"after the purge")
    assertEquals(refusal(raws.raw("a",id,Some(3))),sessionNotFound,"raw after the purge")
    assertEquals((owner.refusals(elsewhere),owner.read(elsewhere,window,window)),(accepted,bytes.drop(window)),"the owner's other source after the purge")
  }}

  on(StorePart.Accounts,StorePart.Raw)("the session is judged before the visibility: a reader whose session is not live is refused by the judgement whatever the id, for a source it may not read and for an id that names none, where a live session is answered that the session is not found") { store { s =>
    val raws=s.raws(window); val auth=s.auth(s.config)
    val id=lines(s); val nothing=UUID.randomUUID()
    val owner=new Reader(raws,auth,"a"); val stranger=new Reader(raws,auth,"c")
    val pin=owner.pin(id,3,0)
    def answers(reader: Reader): List[Option[DomainError]] =
      List(refusal(reader.manifest(id,None)),refusal(reader.manifest(id,Some(3))),refusal(reader.pin(id,3,0)),refusal(reader.window(pin,0,window)),refusal(reader.manifest(nothing,None)),refusal(reader.pin(nothing,1,0)))
    assertEquals(answers(stranger),List.fill(6)(sessionNotFound),"a live session of a reader that may not read the source")
    assertEquals(answers(owner).take(4),List.fill(4)(None),"the owner")
    stranger.signOut()
    assertEquals(answers(stranger),List.fill(6)(sessionRefused),"the same reader once its session has ended")
    owner.signOut()
    assertEquals(answers(owner),List.fill(6)(sessionRefused),"the owner once its session has ended")
    // A judgement of the caller's own: what it throws is the call's answer, whatever the source.
    final class Judged extends RuntimeException("the caller's judgement refuses")
    val refusing: AccountReading => Unit = _ => throw new Judged
    intercept[Judged](raws.manifest("a",refusing,id,None)); intercept[Judged](raws.pin("a",refusing,id,3,0))
    intercept[Judged](raws.window("a",refusing,pin,0,window)); intercept[Judged](raws.manifest("c",refusing,nothing,None))
  }}

  on(StorePart.Accounts,StorePart.Raw)("the judgement runs inside the read's own unit and the read answers from one state: a unit of the accounts that the judgement itself begins once it has accepted the session, and that would refuse the read (it disables the source's owner), either takes effect beside the read, which still answers what its state held while the next read is refused, or is refused as a unit inside the read's unit; at a manifest, a pin and a window") { store { s =>
    val raws=s.raws(window); val auth=s.auth(s.config)
    val id=lines(s); val bytes=utf8(third.raw).toList
    s.share("a","b")
    val sharing=new Reader(raws,auth,"b")
    val pin=sharing.pin(id,3,0); val manifest=sharing.manifest(id,None)
    /** The session's re-check on the read's view, and then, still inside the judgement, a unit that disables the owner. */
    def interfering(outcome: String => Unit): AccountReading => Unit = view => {
      auth.currentBrowser(view,sharing.identity)
      outcome(try { s.accounts.write(unit => assert(unit.updated("a",unit.taken("a").get,false),"the unit disables the owner's row")); "took effect" }
        catch { case _: IllegalStateException => "refused as a unit inside a unit" })
    }
    List[(String,(AccountReading => Unit) => Any,Any)](
      ("a manifest",judged => raws.manifest("b",judged,id,None),manifest),
      ("a pin",judged => raws.pin("b",judged,id,3,0).file,pin.file),
      ("a window",judged => raws.window("b",judged,pin,0,window).toList,bytes.take(window))
    ).foreach { (call,read,expected) =>
      var outcome="not begun"
      assertEquals(read(interfering(outcome=_)),expected,s"$call answers from the state that its judgement read")
      outcome match {
        case "took effect" =>
          // It was committed beside the read, and it is a change that refuses a read: the next ones are refused.
          assertEquals(sharing.refusals(pin),refused(sessionNotFound),s"the reads after the change that the judgement of $call committed")
          s.enable("a")
        case "refused as a unit inside a unit" => ()
        case other => fail(s"the unit that the judgement of $call began: $other")
      }
      assertEquals(sharing.refusals(pin),accepted,s"the reads after $call")
    }
  }}

  on(StorePart.Accounts,StorePart.Raw)("the judgement of a manifest, a pin and a window is given a view that cannot write: the view is no unit that may write and its reads of the library are no store, whatever the judgement tests them for, and the session's re-check accepts on it") { store { s =>
    val raws=s.raws(window); val auth=s.auth(s.config)
    val id=lines(s); val (_,identity)=session(auth,"a")
    var judged=0
    val probing: AccountReading => Unit = view => {
      // What a judgement could reach by testing what it is given.
      view match {
        case unit: AccountUnit => fail(s"the judgement's view is a unit that may write: ${unit.getClass.getName}")
        case _ => ()
      }
      view.accounts match {
        case store: ponygirls.auth.AccountStore => fail(s"the library's reads of the judgement's view are a store that writes: ${store.getClass.getName}")
        case _ => ()
      }
      auth.currentBrowser(view,identity); judged+=1
    }
    val pin=raws.pin("a",probing,id,3,0)
    assertEquals((raws.manifest("a",probing,id,None).revision,raws.window("a",probing,pin,0,window).toList,judged),(3,utf8(third.raw).take(window).toList,3))
  }}

  on(StorePart.Accounts,StorePart.Raw)("raw judges the visibility alone, then the revision: a reader that may not read the source and an id that names none are one answer, before the revision is looked at; a revision below 1 is invalid, one the source does not have is not found; a manifest and a pin refuse a revision and a file that are not there") { store { s =>
    val raws=s.raws(window); val auth=s.auth(s.config)
    val id=lines(s); val nothing=UUID.randomUUID()
    val invalid=Some(DomainError("invalid","content revision must be positive"))
    assertEquals(List(Some(0),Some(-1),Some(4),Some(Int.MaxValue)).map(revision => refusal(raws.raw("a",id,revision))),List(invalid,invalid,revisionNotFound,revisionNotFound))
    List("c" -> id,"a" -> nothing,"nobody" -> id).foreach { (reader,asked) =>
      assertEquals(List(None,Some(3),Some(0),Some(4)).map(revision => refusal(raws.raw(reader,asked,revision))),List.fill(4)(sessionNotFound),s"$reader of $asked")
    }
    // It is given a user and no session: the owner's sign-out changes nothing of it.
    val reader=new Reader(raws,auth,"a")
    assertEquals(List(0,-1,4).map(revision => refusal(reader.manifest(id,Some(revision)))),List.fill(3)(revisionNotFound),"a manifest of a revision that is not there")
    assertEquals(List(0,4).map(revision => refusal(reader.pin(id,revision,0))),List.fill(2)(revisionNotFound),"a pin of a revision that is not there")
    assertEquals(List(1,-1,Int.MaxValue).map(file => refusal(reader.pin(id,3,file))),List.fill(3)(fileNotFound),"a pin of a file that the revision does not have")
    assertEquals(refusal(reader.pin(files(s),1,3)),fileNotFound,"the file after the last of several")
    reader.signOut()
    assertEquals((raws.raw("a",id,None).revision,raws.raw("a",id,Some(1)).files.map(_.content)),(3,List(first.raw)),"raw after its user's sign-out")
  }}

  on(StorePart.Accounts,StorePart.Raw)("a raw read that the work of an open unit of the accounts begins answers nothing of that unit's unfinished changes: of a unit that enables a disabled reader and then leaves nothing, the read inside it is refused as a unit inside a unit or answers that the session is not found, and never the files") { store { s =>
    val raws=s.raws(window); val id=lines(s)
    s.share("a","b"); s.disable("b")
    assertEquals(refusal(raws.raw("b",id,Some(3))),sessionNotFound,"a disabled reader")
    final class Abandoned extends RuntimeException("the unit's work gives up")
    var inside=""
    intercept[Abandoned](s.accounts.write { unit =>
      assert(unit.updated("b",unit.taken("b").get,true),"the unit enables the reader's row")
      inside=try { raws.raw("b",id,Some(3)); "answered the files" } catch {
        case _: IllegalStateException => "refused as a unit inside a unit"
        case refused: DomainError => s"${refused.code}: ${refused.detail}"
      }
      throw new Abandoned
    })
    assert(Set("refused as a unit inside a unit","not-found: session not found")(inside),s"the raw read inside the unit: $inside")
    assertEquals(refusal(raws.raw("b",id,Some(3))),sessionNotFound,"after the unit that left nothing")
    s.enable("b")
    assertEquals(raws.raw("b",id,Some(3)).files.map(_.content),List(third.raw),"the reader enabled by a unit that ended")
  }}

  on(StorePart.Accounts,StorePart.Raw)("raw and a manifest of the head while revisions arrive name the revision whose files they hold") { store { s =>
    val raws=s.raws(window); val reader=new Reader(raws,s.auth(s.config),"a")
    val identity=source()
    def content(revision: Int): Content = header(3)++pi("u1","s","user",s"revision-$revision",1)
    val id=s.archive.ingest("a",request(identity,0,content(1))).sessionId
    val writer=IO.blocking((2 to 30).foreach(revision => s.archive.ingest("a",request(identity,revision-1,content(revision)))))
    val reads=IO.blocking((1 to 100).foreach { _ =>
      val whole=raws.raw("a",id,None)
      assertEquals(whole.files.map(_.content),List(content(whole.revision).raw),"raw's bytes and its revision are of one state")
      val manifest=reader.manifest(id,None)
      assertEquals(manifest.files,described(List(RawFile("session.jsonl","",content(manifest.revision).raw))),"a manifest's files and its revision are of one state")
    })
    IO.both(writer,reads).unsafeRunSync()
    assertEquals((raws.raw("a",id,None).revision,raws.raw("a",id,Some(1)).files.map(_.content)),(30,List(content(1).raw)))
  }}

  on(StorePart.Accounts,StorePart.Raw)("the raw read bound: raw answers a revision whose files together are of the bound's size and refuses a larger one too-large, with both sizes, one file and several; the bound refuses no manifest, pin or window") {
    val bound=utf8(first.raw).length
    adapter.store(Fixtures.config().copy(maxRawReadBytes=bound.toLong)) { s =>
      val raws=s.raws(window); val reader=new Reader(raws,s.auth(s.config),"a")
      def tooLarge(size: Int): Option[DomainError] = Some(DomainError("too-large",s"raw revision of $size bytes exceeds the raw read bound of $bound bytes"))
      val identity=source()
      val id=s.archive.ingest("a",request(identity,0,first)).sessionId
      s.archive.ingest("a",request(identity,1,second))
      val larger=utf8(second.raw).length
      assertEquals(larger,bound+3,"the second revision is three bytes above the bound")
      assertEquals(raws.raw("a",id,Some(1)).files.map(_.content),List(first.raw),"a revision of exactly the bound")
      assertEquals(List(Some(2),None).map(revision => refusal(raws.raw("a",id,revision))),List.fill(2)(tooLarge(larger)),"a revision above the bound")
      assertEquals(reader.read(reader.pin(id,2,0),window),utf8(second.raw).toList,"the windows of the revision above the bound")
      assertEquals(reader.manifest(id,None).files.map(_.bytes),List(larger.toLong))
      // Several files, each of the bound's size, together above it.
      val each=List("a.jsonl","b.jsonl").map(path => RawFile(path,Wire.hash(first.raw),first.raw))
      val many=s.archive.ingest("a",request(source(),0,first).copy(digest=Wire.hash(each.map(_.content).mkString),files=each)).sessionId
      assertEquals(refusal(raws.raw("a",many,Some(1))),tooLarge(2*bound),"several files together above the bound")
      assertEquals(List(0,1).map(file => reader.read(reader.pin(many,1,file),window)),List.fill(2)(utf8(first.raw).toList))
    }
  }

  on(StorePart.Accounts,StorePart.Raw)("a window is exactly its bytes or fails: one that is not within its file is refused, of a file of lines and of one of several; a window larger than the pin's size is its bytes or is refused, and never other bytes; a pin that the store did not answer is a fault of its caller, refused before the judgement runs: a fabricated pin, and the pin of a second store over the same state") { store { s =>
    val raws=s.raws(window); val auth=s.auth(s.config); val reader=new Reader(raws,auth,"a")
    val one=lines(s); val many=files(s)
    List(reader.pin(one,3,0) -> utf8(third.raw),reader.pin(many,1,1) -> utf8(several(1).content)).foreach { (pin,bytes) =>
      val total=bytes.length.toLong
      assertEquals(pin.file.bytes,total)
      // The last three lie beyond what a store's cut can take as a position: refused as the others are, by no failure of the store.
      val far=Int.MaxValue.toLong
      List((-1L,3L),(3L,3L),(5L,2L),(total-2,total+1),(total,total+1),(total+5,total+6),(0L,-1L),(far-1,far),(far,far+1),(Long.MaxValue-1,Long.MaxValue)).foreach { (from,until) =>
        assertEquals(refusal(reader.window(pin,from,until)).map(_.code),Some("internal"),s"bytes $from until $until of $total")
      }
      assertEquals(reader.window(pin,total-1,total).toList,bytes.takeRight(1).toList,"the last byte")
      // Above the pin's size, within the file: a store may refuse it.
      val wide=try Right(reader.window(pin,1,window+3L).toList) catch { case refused: DomainError => Left(refused.code) }
      assert(wide==Right(bytes.slice(1,window+3).toList) || wide==Left("internal"),s"a window of ${window+2} bytes: $wide")
    }
    val pin=reader.pin(one,3,0)
    val foreign=new RawStore.Pin { def id: UUID = pin.id; def revision: Int = pin.revision; def file: RawFileInfo = pin.file; def windowBytes: Int = pin.windowBytes }
    intercept[IllegalArgumentException](reader.window(foreign,0,1))
    // A genuine pin of a second store over the same state, whose windows are of another size: each store refuses the
    // other's pin before it opens a unit, so the judgement is not run.
    val second=s.raws(window+3); val other=new Reader(second,auth,"a")
    val theirs=other.pin(one,3,0)
    assertEquals((theirs.file,theirs.windowBytes),(pin.file,window+3))
    var judgements=0
    val counting: AccountReading => Unit = _ => judgements+=1
    intercept[IllegalArgumentException](raws.window("a",counting,theirs,0,1))
    intercept[IllegalArgumentException](second.window("a",counting,pin,0,1))
    assertEquals(judgements,0,"the judgement of a window whose pin another store answered")
    assertEquals(other.window(theirs,0,window+3L).toList,utf8(third.raw).take(window+3).toList,"the second store's own pin")
    assertEquals(reader.window(pin,0,1).toList,utf8(third.raw).take(1).toList,"the store's own pin, after the refusals")
  }}

  // ---- RawStream over the port: a raw download as the routes answer it, without the routes ----

  /** A stream over the store's port. Its policy names other sizes of a window than the store's on purpose: the chunks
    * of a download are of the size that the pin states, whatever the stream's own policy holds. */
  private def stream(s: ContractStore,auth: Auth,logger: logstage.IzLogger,maxStreams: Int): RawStream = new RawStream(s.raws(window),auth,logger,RawStream.Policy(window+5,window+11,maxStreams))
  private def response(answer: RawStream.Answer): org.http4s.Response[IO] = answer match {
    case RawStream.Answer.Bytes(response) => response
    case RawStream.Answer.Unsatisfiable(total) => fail(s"no byte of the range lies within the file of $total bytes")
  }
  private def headers(response: org.http4s.Response[IO]): Map[String,String] = response.headers.headers.map(header => header.name.toString -> header.value).toMap
  private def chunks(response: org.http4s.Response[IO]): List[List[Byte]] = response.body.chunks.map(_.toList).compile.toList.unsafeRunSync()
  /** The sizes of the chunks of `bytes` bytes read in windows of the store's size. */
  private def windows(bytes: Int): List[Int] = List.fill(bytes/window)(window)++Option(bytes%window).filter(_>0)
  private def etag(sha256: String): String = s""""sha256:$sha256""""
  private def fileHeaders(id: UUID,revision: Int,file: Int,sha256: String,length: Int): Map[String,String] = Map("Content-Length" -> length.toString,"Content-Type" -> "application/octet-stream",
    "Content-Disposition" -> s"""attachment; filename="chronicle-$id-r$revision-f$file.jsonl"""","ETag" -> etag(sha256),
    "Repr-Digest" -> s"sha-256=:${java.util.Base64.getEncoder.encodeToString(java.util.HexFormat.of().parseHex(sha256))}:",
    "Accept-Ranges" -> "bytes","Cache-Control" -> "no-store","X-Content-Type-Options" -> "nosniff")

  on(StorePart.Accounts,StorePart.Raw)("a raw download over the port answers its file in chunks of the store's size of a window, with the file's headers, of each revision and of each of several files; a range is its bytes as partial content, with the file's validator or without one, and the whole file with another's; a range that no byte lies in is unsatisfiable; the manifest is the port's") { store { s =>
    val auth=s.auth(s.config); val (_,reader)=session(auth,"a")
    val raws=stream(s,auth,logstage.IzLogger(),2)
    val one=lines(s); val many=files(s)
    List(one -> List(first,second,third).map(content => List(RawFile("session.jsonl",Wire.hash(content.raw),content.raw))),many -> List(several)).foreach { (id,revisions) =>
      revisions.zipWithIndex.foreach { (expected,index) =>
        val revision=index+1
        assertEquals(raws.manifest(reader,id,Some(revision)).unsafeRunSync(),RawManifest(id,revision,described(expected)),s"the manifest of revision $revision")
        expected.zipWithIndex.foreach { (file,number) =>
          val bytes=utf8(file.content).toList
          val whole=response(raws.download(reader,id,revision,number,None,None).unsafeRunSync())
          assertEquals((whole.status,headers(whole)),(Status.Ok,fileHeaders(id,revision,number,file.sha256,bytes.length)),s"file $number of revision $revision")
          val body=chunks(whole)
          assertEquals((body.flatten,body.map(_.size)),(bytes,windows(bytes.length)),s"file $number of revision $revision")
          val part=response(raws.download(reader,id,revision,number,Some(RawStream.range("bytes=3-30")),None).unsafeRunSync())
          assertEquals((part.status,chunks(part).flatten),(Status.PartialContent,bytes.slice(3,31)),s"a range of file $number of revision $revision")
        }
      }
      assertEquals(raws.manifest(reader,id,None).unsafeRunSync().revision,revisions.size,"the manifest of the head")
    }
    val head=utf8(third.raw).toList; val total=head.length; val sha256=Wire.hash(third.raw)
    def ranged(range: String,ifRange: Option[String]): RawStream.Answer = raws.download(reader,one,3,0,Some(RawStream.range(range)),ifRange).unsafeRunSync()
    List(("bytes=5-40",5,41),("bytes=7-",7,total),("bytes=-10",total-10,total),(s"bytes=${total-3}-99999999999999999999",total-3,total),("BYTES=0-0",0,1)).foreach { (range,from,until) =>
      val answer=response(ranged(range,Some(etag(sha256))))
      assertEquals((answer.status,headers(answer)),(Status.PartialContent,fileHeaders(one,3,0,sha256,until-from)+("Content-Range" -> s"bytes $from-${until-1}/$total")),range)
      val body=chunks(answer)
      assertEquals((body.flatten,body.map(_.size)),(head.slice(from,until),windows(until-from)),range)
    }
    val ignored=response(ranged("bytes=5-40",Some(etag("another"))))
    assertEquals((ignored.status,headers(ignored).get("Content-Range"),chunks(ignored).flatten),(Status.Ok,None,head),"If-Range of other bytes: the whole file")
    assertEquals(ranged(s"bytes=$total-",None),RawStream.Answer.Unsatisfiable(total.toLong))
    assertEquals(response(raws.download(reader,one,3,0,None,None).unsafeRunSync()).status,Status.Ok,"the unsatisfiable range returned its permit")
  }}

  /** Reads the body of a download of file 0, running `between` once its first window was consumed: its length, the
    * bytes received and the code the body failed with. */
  private def interrupted(raws: RawStream,reader: Identity,id: UUID,revision: Int)(between: => Unit): (Long,List[Byte],Option[String]) = {
    val answer=response(raws.download(reader,id,revision,0,None,None).unsafeRunSync())
    assertEquals(answer.status,Status.Ok)
    val received=List.newBuilder[Byte]
    val failed=answer.body.chunks.zipWithIndex.evalMap((chunk,index) => IO.blocking { received ++= chunk.toList; if(index==0) between }).compile.drain.attempt.unsafeRunSync()
    (answer.contentLength.get,received.result(),failed.left.toOption.map { case refused: DomainError => refused.code; case other => throw other })
  }

  on(StorePart.Accounts,StorePart.Raw)("a raw download over the port, after its first window: an append leaves the pinned bytes as they were; a sign-out, a disabled account, a revoked sharing and a purge end the body short of its length, with the refusal of the window that was not read, each with the stream's line; the permit is returned every time") { store { s =>
    val auth=s.auth(s.config); val log=new WorkerLog
    val raws=stream(s,auth,log.logger,1)
    val identity=source()
    val id=s.archive.ingest("a",request(identity,0,first)).sessionId
    val expected=utf8(first.raw).toList; val length=expected.length.toLong
    s.share("a","b")
    val (_,owner)=session(auth,"a"); val (_,another)=session(auth,"a"); val (_,sharing)=session(auth,"b")
    assertEquals(interrupted(raws,owner,id,1)(s.archive.ingest("a",request(identity,1,second))),(length,expected,None),"an append")
    assertEquals(log.lines,Nil)
    assertEquals(interrupted(raws,another,id,1)(auth.logout(another)),(length,expected.take(window),Some("unauthorized")),"a sign-out")
    val disabled=interrupted(raws,owner,id,1)(s.disable("a"))
    s.enable("a")
    assertEquals(disabled,(length,expected.take(window),Some("unauthorized")),"a disabled account")
    assertEquals(interrupted(raws,sharing,id,1)(s.revokeSharing("a","b")),(length,expected.take(window),Some("not-found")),"a revoked sharing")
    assertEquals(interrupted(raws,owner,id,1)(s.purge(id)),(length,expected.take(window),Some("not-found")),"a purge")
    assertEquals(log.lines,List("unauthorized","unauthorized","not-found","not-found").map(code => s"raw download stopped before its end $id $code"))
    // Each of them returned the one permit: the next download is admitted, and is refused by its pin.
    assertEquals(refusal(raws.download(owner,id,1,0,None,None).unsafeRunSync()),sessionNotFound)
  }}

  on(StorePart.Accounts,StorePart.Raw)("the permits of raw downloads over the port: with one permit a second download is refused before any byte, and a manifest takes none; an abandoned body, a finished one, an unsatisfiable range and a refused pin return the permit") { store { s =>
    val auth=s.auth(s.config); val (_,reader)=session(auth,"a"); val (_,ended)=session(auth,"a")
    val raws=stream(s,auth,logstage.IzLogger(),1)
    val id=lines(s); val total=utf8(third.raw).length
    val taken=Some(DomainError("unavailable","all raw downloads are taken; retry later"))
    def download(file: Int=0,range: Option[String]=None,as: Identity=reader): RawStream.Answer = raws.download(as,id,3,file,range.map(RawStream.range),None).unsafeRunSync()
    val held=response(download())
    assertEquals(refusal(download()),taken,"while the one permit is held")
    assertEquals(raws.manifest(reader,id,None).unsafeRunSync().revision,3,"manifests take no permit")
    // A client that goes away after one window: the body is abandoned after its first chunk.
    assertEquals(held.body.chunks.take(1).compile.toList.unsafeRunSync().map(_.size),List(window))
    assertEquals(download(range=Some("bytes=999999-")),RawStream.Answer.Unsatisfiable(total.toLong))
    assertEquals(refusal(download(file=1)),fileNotFound,"a pin that is refused: a file the revision lacks")
    auth.logout(ended)
    assertEquals(refusal(download(as=ended)),sessionRefused,"a pin that is refused: a session that has ended")
    assertEquals(chunks(response(download())).flatten,utf8(third.raw).toList,"a download after the refused ones")
    assertEquals(response(download()).status,Status.Ok,"the finished download returned its permit")
  }}
}
object RawStoreContract {
  /** The size of a window of the suite's stores, in bytes: shorter than a line, and not a divisor of the files' sizes. */
  val window: Int = 8
}

final class RawStoreDummyTest extends RawStoreContract(MemoryAdapter) {
  List(false,true).foreach { windowed => test(s"${if(windowed) "a tiny UTF-8 window" else "a refused raw read"} allocates no whole-file bytes") {
    val fileBytes=1024*1024
    val windowBytes=3
    val config=Fixtures.config().copy(maxRawReadBytes=1L)
    MemoryAdapter.store(config) { s =>
      val prefix="{\"id\":\"raw\",\"text\":\""
      val content=prefix+"λ🐎"+("x"*fileBytes)+"\"}\n"
      val digest=Wire.hash(content)
      val first=Fixtures.snapshot().copy(messages=Nil,files=List(RawFile("raw.jsonl",digest,content)),digest=digest)
      val id=s.archive.ingest("a",first).sessionId
      val raws=s.raws(windowBytes)
      val pin=raws.pin("a",_ => (),id,1,0)
      val bean=java.lang.management.ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
      assert(bean.isThreadAllocatedMemoryEnabled)
      def small(read: => Unit): Unit = {
        val start=bean.getCurrentThreadAllocatedBytes()
        read
        assert(bean.getCurrentThreadAllocatedBytes()-start<fileBytes,"the read allocated at least a whole file of bytes")
      }
      if(windowed) small { assertEquals(raws.window("a",_ => (),pin,prefix.length+1L,prefix.length+4L).toList,"λ🐎".getBytes(java.nio.charset.StandardCharsets.UTF_8).slice(1,4).toList) }
      else small { assertEquals(intercept[DomainError](raws.raw("a",id,None)).code,"too-large") }
    }
  }}
}
final class RawStorePostgresTest extends RawStoreContract(PostgresAdapter)
