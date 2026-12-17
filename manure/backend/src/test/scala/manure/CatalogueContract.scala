package manure

import cats.effect.{IO,Resource}
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.{Json,parser}
import java.util.Base64
import munit.FunSuite
import manure.{api => wire}
import ponygirls.auth.AccountFailure
import ponygirls.runtime.RuntimeFailure

/** Specified-origin behavioral contract on every store, including the volatile in-store payload graph.
  * Only PostgreSQL also exposes the underlying bytea projection to the fixture.
  */
abstract class PortableCatalogueContract[Setup <: ArtifactsFixture](resource: => Resource[IO,Setup],
  database: Setup => Option[JdbcTransactions]) extends FunSuite:
  private def run(body: Setup => IO[Unit]): Unit = resource.use(body).unsafeRunSync()
  private def query(sort: wire.CatalogueSort = wire.CatalogueSort.Name,direction: wire.SortDirection = wire.SortDirection.Asc): wire.CatalogueQuery =
    wire.CatalogueQuery("",true,None,None,sort,direction,3,None,Nil,None,None)
  private def badEnvelope(f: Setup,identity: Identity,q: wire.CatalogueQuery): IO[Unit] =
    f.catalogue.list(identity,q).map(result => assertEquals(result,Left(DomainError("bad-envelope"))))
  private def fixture(f: Setup): Vector[Artifact] =
    val names = Vector("same","same","\ue000","𐀀","İ\u0000X","i\u0307\u0000x","Straße","STRASSE","Σ","σ","a%_'\\\u0000","🦄")
    names.zipWithIndex.map { (name,i) =>
      val expiry = if i%3 == 0 then None else Some(f.clock.now + (if i%3 == 1 then 60 else -60))
      Artifact(f"${i+1}%032x",name,if i%2 == 0 then ArtifactKind.Directory else ArtifactKind.File,
        Vector(Visibility.Public,Visibility.Internal,Visibility.External)(i%3),
        Vector("owner\u0000馬","\ue000","𐀀")(i%3),"token",Exact.displayTime(f.clock.now),
        f.clock.now+(i%3),expiry.map(Exact.displayTime),expiry,
        Vector(UploadState.Uploading,UploadState.Publishing,UploadState.Ready)(i%3),
        (i%3).toLong,(i%2).toLong,(i%3).toLong,None,f.clock.now,"[]",Vector.empty,None,None)
    }
  private def seed(f: Setup): IO[Vector[Artifact]] =
    val values = fixture(f)
    f.metadata.transaction(tx => values.foreach(tx.put)).as(values)
  // Deliberately independent expected ordering: no CataloguePolicy comparator.
  private def expected(values: Vector[Artifact],q: wire.CatalogueQuery): Vector[Artifact] =
    def text(a: Artifact): String = q.sort match
      case wire.CatalogueSort.Name => a.name
      case wire.CatalogueSort.Visibility => a.visibility.wire
      case wire.CatalogueSort.State => a.state.wire
      case wire.CatalogueSort.Kind => a.kind.wire
      case wire.CatalogueSort.CreatedByUser => a.createdByUser
      case _ => ""
    values.sortWith { (a,b) =>
      val primary = q.sort match
        case wire.CatalogueSort.CreatedAt => java.lang.Double.compare(a.createdAtSeconds,b.createdAtSeconds)
        case wire.CatalogueSort.ExpiresAt => (a.expiresAtSeconds,b.expiresAtSeconds) match
          case (Some(x),Some(y)) => java.lang.Double.compare(x,y)
          case _ => 0
        case wire.CatalogueSort.TotalBytes => java.lang.Long.compare(a.totalBytes,b.totalBytes)
        case wire.CatalogueSort.FileCount => java.lang.Long.compare(a.fileCount,b.fileCount)
        case _ => java.util.Arrays.compareUnsigned(Exact.utf8(text(a)),Exact.utf8(text(b)))
      if q.sort == wire.CatalogueSort.ExpiresAt && a.expiresAtSeconds.isEmpty != b.expiresAtSeconds.isEmpty then a.expiresAtSeconds.nonEmpty
      else
        val comparison = if primary == 0 then java.util.Arrays.compareUnsigned(Exact.utf8(a.id),Exact.utf8(b.id)) else primary
        if q.direction == wire.SortDirection.Asc then comparison < 0 else comparison > 0
    }
  private def walk(f: Setup,q: wire.CatalogueQuery,after: Option[String] = None,seen: Vector[Artifact] = Vector.empty): IO[Vector[Artifact]] =
    f.catalogue.list(f.other,q.copy(cursor=after)).rethrow.flatMap { (page,next) =>
      IO { assert(page.size <= q.limit); assert(seen.size < 100); assert(!page.exists(a => seen.exists(_.id == a.id))) } *>
        next.fold(IO.pure(seen++page))(token => walk(f,q,Some(token),seen++page))
    }
  for sort <- wire.CatalogueSort.all; direction <- wire.SortDirection.all do
    test(s"all metadata shared; $sort/$direction byte order, ties, NULL-last keyset traversal") { run { f => for
      values <- seed(f)
      actual <- walk(f,query(sort,direction))
      _ <- IO(assertEquals(actual,expected(values,query(sort,direction))))
    yield () }}
  test("normative full Unicode casefold matches independently expected historical values") { run { f =>
    val names=Vector("Straße","STRASSE","straße","Σ","σ","ς","ΟΣ","οσ","ος","ﬃ","FFI","İ\u0000X","i\u0307\u0000x","𐐀\u0000","𐐨\u0000","a%_'\\\u0000")
    val values=names.zipWithIndex.map { (name,i) => fixture(f).head.copy(id=f"${i+1}%032x",name=name,state=UploadState.Uploading) }
    val strasse=Set("Straße","STRASSE","straße")
    val sigma=Set("Σ","σ","ς","ΟΣ","οσ","ος")
    val words=Set("ΟΣ","οσ","ος")
    val checks=Vector(
      "strasse" -> strasse, "straße" -> strasse, "STRASSE" -> strasse,
      "Σ" -> sigma, "σ" -> sigma, "ς" -> sigma, "οσ" -> words, "ος" -> words,
      "FFI" -> Set("ﬃ","FFI"), "ﬃ" -> Set("ﬃ","FFI"),
      "İ\u0000X" -> Set("İ\u0000X","i\u0307\u0000x"),
      "𐐨\u0000" -> Set("𐐀\u0000","𐐨\u0000"), "𐐀\u0000" -> Set("𐐀\u0000","𐐨\u0000"),
      "%_'\\\u0000" -> Set("a%_'\\\u0000"))
    for
      _ <- f.metadata.transaction(tx => values.foreach(tx.put))
      _ <- checks.traverse_ { (text,names) =>
        val q=query().copy(query=text)
        walk(f,q).map(actual => assertEquals(actual,expected(values.filter(a => names(a.name)),q)))
      }
    yield ()
  }}
  test("metadata preserves bytes, literal fold search and exact all-tag/provenance filtering before LIMIT") { run { f =>
    val matching=fixture(f).head.copy(tags=Vector("release", "Straße\u0000馬", " pinned "),hostname=Some("Host.例"),projectPath=Some("/project/𐀀"))
    val values=Vector(matching,matching.copy(id="f"*32,tags=Vector("release")),matching.copy(id="e"*32,hostname=Some("host.例")))
    for
      _ <- f.metadata.transaction(tx => values.foreach(tx.put))
      _ <- Vector("strasse\u0000馬", "host.例", "/PROJECT/𐀀", " pinned ").traverse_ { text =>
        walk(f,query().copy(query=text,limit=1)).map(actual => assertEquals(actual,expected(if text == "strasse\u0000馬" || text == " pinned " then values.filter(_.tags.size == 3) else values,query())))
      }
      exact <- walk(f,query().copy(tags=List("release","Straße\u0000馬"),hostname=Some("Host.例"),projectPath=Some("/project/𐀀"),limit=1))
      _ <- IO(assertEquals(exact,Vector(matching)))
      absent <- walk(f,query().copy(tags=List("Release")))
      _ <- IO(assertEquals(absent,Vector.empty))
      stored <- f.metadata.transaction(_.artifact(matching.id))
      _ <- IO(assertEquals(stored,Some(matching)))
    yield ()
  }}
  test("metadata filter bounds reject before metadata lookup") { run { f =>
    Vector(query().copy(tags=List("x","x")),query().copy(tags=List("𐀀"*129)),
      query().copy(hostname=Some("\u00a0\ufeff")),query().copy(projectPath=Some("x"*4097))).traverse_ { q =>
      badEnvelope(f,f.other,q)
    }
  }}
  test("expiry authorization and state/visibility filtering happen before keyset LIMIT") { run { f => for
    values <- seed(f)
    combinations = for
      visibility <- List[Option[wire.Visibility]](None) ++ wire.Visibility.all.map(Some(_))
      state <- List[Option[wire.ArtifactState]](None) ++ wire.ArtifactState.all.map(Some(_))
    yield (visibility,state)
    _ <- combinations.traverse_ { (visibility,state) =>
          val q=query(wire.CatalogueSort.ExpiresAt,wire.SortDirection.Desc).copy(includeExpired=false,visibility=visibility,state=state,limit=1)
          walk(f,q).map { actual =>
            val selected=values.filter(a => !a.expired(f.clock.now) && visibility.forall(_.toString.toLowerCase(java.util.Locale.ROOT)==a.visibility.wire) && state.forall(_.toString.toLowerCase(java.util.Locale.ROOT)==a.state.wire))
            assertEquals(actual,expected(selected,q))
          }
        }
  yield () }}
  test("cursor binds every effective option and enforces typed count/time/text/null positions") { run { f => for
    _ <- seed(f)
    q=query()
    first <- f.catalogue.list(f.identity,q).rethrow
    cursor=first._2.get
    _ <- Vector("",cursor+"=",cursor.reverse,"x"*8193,"_w").traverse_ { invalid =>
      badEnvelope(f,f.other,q.copy(cursor=Some(invalid)))
    }
    _ <- Vector(q.copy(query="x"),q.copy(includeExpired=false),q.copy(visibility=Some(wire.Visibility.Public)),
      q.copy(state=Some(wire.ArtifactState.Ready)),q.copy(sort=wire.CatalogueSort.State),
      q.copy(direction=wire.SortDirection.Desc),q.copy(limit=2),q.copy(tags=List("tag")),q.copy(hostname=Some("host")),q.copy(projectPath=Some("/project"))).traverse_ { changed =>
      badEnvelope(f,f.other,changed.copy(cursor=Some(cursor)))
    }
    _ <- wire.CatalogueSort.all.traverse_ { sort =>
      val current=query(sort)
      f.catalogue.list(f.identity,current).rethrow.flatMap { (_,token) =>
        val obj=parser.parse(Exact.string(Base64.getUrlDecoder.decode(token.get))).toOption.get
        val invalid = sort match
          case wire.CatalogueSort.TotalBytes | wire.CatalogueSort.FileCount => Vector(Json.fromDoubleOrNull(0.5),Json.fromBigInt(BigInt(Long.MaxValue)+1),Json.fromString("1"),Json.Null)
          case wire.CatalogueSort.CreatedAt => Vector(Json.fromString("1"),Json.Null,parser.parse("1e10000").toOption.get)
          case wire.CatalogueSort.ExpiresAt => Vector(Json.fromString("1"),parser.parse("1e10000").toOption.get)
          case _ => Vector(Json.fromInt(1),Json.Null,Json.True)
        invalid.traverse_ { bad =>
          val json=obj.mapObject(_.add("value",bad))
          val forged=Base64.getUrlEncoder.withoutPadding().encodeToString(Exact.utf8(json.noSpaces))
          badEnvelope(f,f.identity,current.copy(cursor=Some(forged)))
        }
      }
    }
  yield () }}
  test("deleting a cursor boundary does not require a boundary-row lookup") { run { f => for
    values <- seed(f)
    q=query()
    first <- f.catalogue.list(f.identity,q).rethrow
    removed=first._1.last
    _ <- f.metadata.transaction(_.delete(removed.id))
    rest <- walk(f,q,first._2)
    _ <- IO(assertEquals(rest,expected(values,q).drop(q.limit)))
  yield () }}
  test("put/rename atomically refreshes bytea name matching without changing source bytes") { run { f => for
    values <- seed(f)
    changed=values.head.copy(name="NEw\u0000İ𐀀")
    _ <- f.metadata.transaction(_.put(changed))
    found <- walk(f,query().copy(query="new\u0000i\u0307𐀀"))
    _ <- IO(assertEquals(found,Vector(changed)))
    rollback <- f.metadata.transaction { tx => tx.put(changed.copy(name="rolled-back")); throw DomainError("unavailable") }.attempt
    _ <- IO(assert(rollback.isLeft))
    afterRollback <- walk(f,query().copy(query="new\u0000i\u0307𐀀"))
    _ <- IO(assertEquals(afterRollback,Vector(changed)))
    _ <- database(f).traverse_(_.transaction { c =>
      val stored=Jdbc.rows(c,"SELECT name,name_match,created_at_s FROM manure.artifacts WHERE id=?",Exact.utf8(changed.id)) { r =>
        (r.getBytes(1).toVector,r.getBytes(2).toVector,r.getBytes(3).toVector)
      }.head
      assertEquals(stored,(Exact.utf8(changed.name).toVector,Exact.utf8(Exact.matching(changed.name)).toVector,Exact.timestamp(changed.createdAtSeconds).toVector))
    })
  yield () }}

  test("integer keysets preserve adjacent counts beyond IEEE754 precision") { run { f =>
    val counts=Vector(9007199254740993L,9007199254740992L,Long.MaxValue)
    val values=fixture(f).take(3).zip(counts).map((a,n) => a.copy(totalBytes=n,fileCount=n,state=UploadState.Uploading))
    for
      _ <- f.metadata.transaction(tx => values.foreach(tx.put))
      _ <- Vector(wire.CatalogueSort.TotalBytes,wire.CatalogueSort.FileCount).traverse_ { sort =>
        wire.SortDirection.all.traverse_ { direction =>
          val q=query(sort,direction).copy(limit=1)
          walk(f,q).map(actual => assertEquals(actual,expected(values,q)))
        }
      }
    yield ()
  }}
  test("timestamp keysets retain adjacent source binary64 values and NULL expiry tails") { run { f =>
    val t=f.clock.now
    val times=Vector(Math.nextUp(t),t,Math.nextUp(Math.nextUp(t)),t)
    val values=fixture(f).take(4).zip(times).zipWithIndex.map { case ((a,time),i) =>
      a.copy(createdAtSeconds=time,expiresAtSeconds=if i==3 then None else Some(time),state=UploadState.Uploading)
    }
    for
      _ <- f.metadata.transaction(tx => values.foreach(tx.put))
      _ <- Vector(wire.CatalogueSort.CreatedAt,wire.CatalogueSort.ExpiresAt).traverse_ { sort =>
        wire.SortDirection.all.traverse_ { direction =>
          val q=query(sort,direction).copy(limit=1)
          walk(f,q).map(actual => assertEquals(actual,expected(values,q)))
        }
      }
    yield ()
  }}
  test("catalogue forwarding revalidates authenticated management identity") { run { f => for
    _ <- seed(f)
    rejected <- f.catalogue.list(f.identity.copy(tokenDigest="0"*64),query())
    _ <- IO(assertEquals(rejected,Left(DomainError("unauthorized"))))
    accepted <- walk(f,query())
    _ <- IO(assertEquals(accepted.size,12))
  yield () }}

  test("each execution of a listing samples the clock, excluding the row from its exact expiry") { run { f =>
    val row = fixture(f)(1)
    val listing = f.catalogue.list(f.other,query().copy(includeExpired=false)).rethrow
    for
      _ <- f.metadata.transaction(_.put(row))
      before <- listing
      _ <- IO { f.clock.now = row.expiresAtSeconds.get }
      expired <- listing
      _ <- IO { assertEquals(before._1,Vector(row)); assertEquals(expired._1,Vector.empty) }
    yield ()
  }}

  test("the configured limit precedes the read; declared refusals are values and other failures escape unchanged") { run { f =>
    val faults = new StoreFaults
    val limits = f.config.limits.copy(maxListLimit=2)
    for
      gate <- Semaphore[IO](1L)
      artifacts = new Artifacts(faults.metadata(f.metadata),f.payloads,limits,f.clock,f.auth,f.lease,gate,f.faults)
      catalogue = BackendFixture.catalogue(artifacts,limits,f.clock)
      listing = catalogue.list(f.other,query().copy(limit=2))
      _ <- Vector[CatalogueFailure](AccountFailure("unauthorized"),StoreFaults.unknown).traverse_ { refused => for
        _ <- faults.fail("metadata",refused,FaultPoint.Refused,0)
        invalid <- catalogue.list(f.other,query().copy(limit=3))
        result <- listing
        _ <- IO { assertEquals(invalid,Left(DomainError("bad-envelope"))); assert(result.left.exists(_ eq refused)) }
      yield () }
      _ <- Vector(RuntimeFailure("admission-full") -> FaultPoint.Refused,
        new IllegalStateException("unexpected failure") -> FaultPoint.AfterCommit).traverse_ { (cause,point) => for
        _ <- faults.fail("metadata",cause,point,0)
        result <- listing.attempt
        _ <- IO(assert(result.left.exists(_ eq cause)))
      yield () }
    yield ()
  }}

  test("accepted wide owner strings do not acquire a PostgreSQL btree-width admission limit") { run { f =>
    val owner=Vector.tabulate(64)(i => SecretCodec.sha256("wide-owner-"+i)).mkString
    val values=fixture(f).take(3).zipWithIndex.map((a,i) => a.copy(createdByUser=owner+i.toString,state=UploadState.Uploading))
    val q=query(wire.CatalogueSort.CreatedByUser).copy(limit=1)
    for
      _ <- f.metadata.transaction(tx => values.foreach(tx.put))
      result <- walk(f,q)
      _ <- IO(assertEquals(result,expected(values,q)))
    yield ()
  }}

  test("pinned Unicode16 full fold agrees with every scalar Python oracle and fixed string vectors") {
    val vectors=Vector("Straße Σ İ" -> "strasse σ i\u0307", "ΟΣ ος ς" -> "οσ οσ σ",
      "ﬃ ﬀ ﬂ" -> "ffi ff fl", "𐐀\u0000İ" -> "𐐨\u0000i\u0307", "\u1c89" -> "\u1c8a")
    vectors.foreach((source,folded) => assertEquals(Exact.matching(source),folded))
    assertEquals(UnicodeCaseFoldProbe.allScalarsDigest(),UnicodeCaseFold.AllScalarSha256)
    assertEquals(UnicodeCaseFold.Version,"16.0.0")
  }

  test("current casefold-equivalent queries share the same typed cursor and next page") { run { f =>
    val names=Vector("Cat-one","CAT-two","cat-three","Straße-one","STRASSE-two","straße-three",
      "Σ-one","ς-two","σ-three","ΟΣ-one","οσ-two","ος-three")
    val values=names.zipWithIndex.map((name,i) => fixture(f).head.copy(id=f"${i+1}%032x",name=name,state=UploadState.Uploading))
    for
      _ <- f.metadata.transaction(tx => values.foreach(tx.put))
      _ <- Vector("cat" -> "CAT","Straße" -> "strasse","σ" -> "ς","ΟΣ" -> "ος").traverse_ { (left,right) =>
        val q=query().copy(query=left,limit=1)
        for
          first <- f.catalogue.list(f.identity,q).rethrow
          token=first._2.get
          _ <- IO {
            val current=parser.parse(Exact.string(Base64.getUrlDecoder.decode(token))).toOption.get
            assertEquals(current.hcursor.get[String]("policy").toOption,Some("utf8-casefold-16.0.0-v1"))
          }
          originalNext <- f.catalogue.list(f.other,q.copy(cursor=Some(token))).rethrow
          equivalentNext <- f.catalogue.list(f.other,q.copy(query=right,cursor=Some(token))).rethrow
          _ <- IO { assertEquals(equivalentNext,originalNext); assertEquals(equivalentNext._1.size,1) }
          equivalentFirst <- f.catalogue.list(f.other,q.copy(query=right)).rethrow
          _ <- IO(assertEquals(equivalentFirst,first))
          _ <- Vector(q.copy(query=right+" "),q.copy(limit=2),q.copy(direction=wire.SortDirection.Desc),q.copy(sort=wire.CatalogueSort.State)).traverse_ { changed =>
            badEnvelope(f,f.other,changed.copy(cursor=Some(token)))
          }
        yield ()
      }
    yield ()
  }}
  test("literal queries beyond 1024 UTF16 units remain accepted and results stay bounded") { run { f => for
    _ <- seed(f)
    _ <- Vector("x"*1025,"x"*4096,"𐐀"*2048,"ﬃ"*4096).traverse_ { text =>
      val q=query().copy(query=text,limit=1)
      f.catalogue.list(f.other,q).rethrow.map { (page,next) => assertEquals(page,Vector.empty); assertEquals(next,None) }
    }
  yield () }}
  test("unpaired UTF16 query surrogates still reject before metadata lookup") { run { f =>
    Vector("\ud800","\udc00","x\ud800y").traverse_ { text =>
      badEnvelope(f,f.other,query().copy(query=text))
    }
  }}

abstract class CatalogueContract(leg: StoreLeg) extends PortableCatalogueContract[BackendFixture](leg.resource,_.database)
final class MemoryCatalogueSuite extends CatalogueContract(MemoryLeg)
final class PostgresCatalogueSuite extends CatalogueContract(PostgresLeg)
