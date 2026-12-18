package manure

import cats.effect.{Deferred,IO,Resource}
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Files
import manure.{api => wire}
import manure.storage.memory.MemoryChoices
import munit.FunSuite

/** The same business rules over a fresh service on each placement. Where the metadata store offers
  * choices, those cases use the same payload placement too. Only the fixture can arrange corruption or
  * inspect payloads independently of the metadata (including trees unknown to the service). */
abstract class PortableArtifactsContract[Setup <: ArtifactsFixture](resource: => Resource[IO,Setup],
  chooseMemory: Option[MemoryChoices => Resource[IO,Setup]]) extends FunSuite:
  protected def live(f: Setup,a: Artifact): Boolean
  protected def anyPayload(f: Setup,a: Artifact): Boolean
  protected def plantOrphan(f: Setup,a: Artifact): Unit
  protected def corrupt(f: Setup,a: Artifact,data: Array[Byte]): Unit
  protected def assertStaged(f: Setup,a: Artifact): Unit
  protected def emptyTopology(f: Setup,a: Artifact): (Boolean,Long)
  /** Interruption points inside the payload adapter's publication, between the two metadata commits. */
  protected def publishWindows: List[String]

  protected def run(body: Setup => IO[Unit]): Unit = resource.use(body).unsafeRunSync()
  protected val bytes = Exact.utf8("durable 馬 payload")
  protected def request(visibility: Visibility = Visibility.Internal,data: Array[Byte] = bytes): InitUpload =
    InitUpload("name\u0000É",ArtifactKind.File,visibility,Vector(ManifestEntry("資料/file.txt",false,data.length,SecretCodec.sha256(data))),None,Vector.empty,None,None)
  private def uploaded(f: Setup,visibility: Visibility = Visibility.Internal): IO[Artifact] = for
    initialized <- f.artifacts.init(f.identity,request(visibility))
    _ <- f.artifacts.putChunk(f.identity,initialized.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    ready <- f.artifacts.finish(f.identity,initialized.artifact.id)
  yield ready
  private def fails[A](code: String,work: IO[A]): IO[Unit] = work.attempt.map {
    case Left(error: DomainError) => assertEquals(error.code,code)
    case result => fail("expected sanitized " + code + ", got " + result.map(_ => "success"))
  }
  test("init-only metadata persists through publication and ordinary patches without automatic provenance") { run { f =>
    val input=request().copy(tags=Vector("tag\u0000馬"," Release ","𐀀"*128),hostname=Some(" Host "),projectPath=Some(" /資料/𐀀 "))
    for
      a <- f.artifacts.init(f.identity,input)
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
      ready <- f.artifacts.finish(f.identity,a.artifact.id)
      changed <- f.artifacts.patch(f.identity,a.artifact.id,ArtifactPatch(Some("renamed"),Some(Visibility.Public),TtlPatch.Unchanged))
      stored <- f.artifacts.info(f.other,a.artifact.id)
      _ <- IO {
        Vector(a.artifact,ready,changed.artifact,stored).foreach { value =>
          assertEquals(value.tags,input.tags); assertEquals(value.hostname,input.hostname); assertEquals(value.projectPath,input.projectPath)
        }
      }
      omitted <- f.artifacts.init(f.identity,request())
      _ <- IO { assertEquals(omitted.artifact.tags,Vector.empty); assertEquals(omitted.artifact.hostname,None); assertEquals(omitted.artifact.projectPath,None) }
      _ <- Vector(input.copy(tags=Vector("duplicate","duplicate")),input.copy(hostname=Some("\ufeff")),input.copy(projectPath=Some("𐀀"*4097))).traverse_ { bad =>
        fails("bad-envelope",f.artifacts.init(f.identity,bad))
      }
    yield ()
  }}
  test("recoverable password lifecycle is shared and read-only across incomplete and expired states") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.External))
    copied <- f.artifacts.externalPassword(f.other,a.artifact.id)
    _ <- IO(assertEquals(copied,a.externalPassword))
    _ <- f.metadata.transaction(tx => tx.put(a.artifact.copy(state=UploadState.Publishing,expiresAtSeconds=Some(f.clock.now-1))))
    expired <- f.artifacts.externalPassword(f.other,a.artifact.id)
    _ <- IO(assertEquals(expired,copied))
    rotated <- f.artifacts.rotate(f.other,a.artifact.id)
    current <- f.artifacts.externalPassword(f.identity,a.artifact.id)
    after <- f.metadata.transaction(_.artifact(a.artifact.id).get)
    _ <- IO { assertEquals(current,Some(rotated));assert(current != copied);assertEquals(after.lastActivityAt,a.artifact.lastActivityAt) }
    _ <- f.artifacts.delete(f.other,a.artifact.id)
    absent <- f.metadata.transaction(_.externalPassword(a.artifact.id))
    _ <- IO(assertEquals(absent,None))
    _ <- fails("not-found",f.artifacts.externalPassword(f.identity,a.artifact.id))
  yield () }}
  test("password retrieval preserves existing content grants; rotation still revokes them") { run { f => for
    ready <- uploaded(f,Visibility.External)
    password <- f.artifacts.externalPassword(f.other,ready.id)
    grant <- f.artifacts.unlock(ready.id,password.get)
    _ <- f.artifacts.externalPassword(f.identity,ready.id)
    _ <- f.artifacts.contentInfo(ready.id,Some(grant._1),None,None)
    _ <- f.artifacts.rotate(f.other,ready.id)
    _ <- fails("password-required",f.artifacts.contentInfo(ready.id,Some(grant._1),None,None))
  yield () }}
  test("legacy hash-only records return None until explicit rotation, never silently rotate") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.External))
    _ <- f.metadata.transaction(_.putExternalPassword(a.artifact.id,None))
    legacy <- f.artifacts.externalPassword(f.other,a.artifact.id)
    after <- f.metadata.transaction(_.artifact(a.artifact.id).get)
    _ <- IO { assertEquals(legacy,None);assertEquals(after,a.artifact) }
    password <- f.artifacts.rotate(f.other,a.artifact.id)
    copied <- f.artifacts.externalPassword(f.identity,a.artifact.id)
    _ <- IO(assertEquals(copied,Some(password)))
  yield () }}
  test("visibility transitions atomically store and remove separate passwords, metadata-only patch retains them") { run { f => for
    a <- f.artifacts.init(f.identity,request())
    _ <- fails("invalid-visibility",f.artifacts.externalPassword(f.other,a.artifact.id))
    external <- f.artifacts.patch(f.identity,a.artifact.id,ArtifactPatch(None,Some(Visibility.External),TtlPatch.Unchanged))
    _ <- f.artifacts.patch(f.identity,a.artifact.id,ArtifactPatch(Some("renamed"),None,TtlPatch.Unchanged))
    copied <- f.artifacts.externalPassword(f.other,a.artifact.id)
    _ <- IO(assertEquals(copied,external.externalPassword))
    _ <- f.artifacts.patch(f.identity,a.artifact.id,ArtifactPatch(None,Some(Visibility.Public),TtlPatch.Unchanged))
    absent <- f.metadata.transaction(_.externalPassword(a.artifact.id))
    _ <- IO(assertEquals(absent,None))
    _ <- fails("invalid-visibility",f.artifacts.externalPassword(f.other,a.artifact.id))
    again <- f.artifacts.patch(f.identity,a.artifact.id,ArtifactPatch(None,Some(Visibility.External),TtlPatch.Unchanged))
    newer <- f.artifacts.externalPassword(f.other,a.artifact.id)
    _ <- IO { assertEquals(newer,again.externalPassword);assert(newer != copied) }
  yield () }}
  test("recoverable password integrity failure and revoked identity fail closed without secret diagnostics") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.External))
    _ <- f.metadata.transaction(_.putExternalPassword(a.artifact.id,Some(ExternalPasswordSecret("synthetic-corruption"))))
    _ <- fails("unavailable",f.artifacts.externalPassword(f.other,a.artifact.id))
    secret <- f.metadata.transaction(_.externalPassword(a.artifact.id).get)
    _ <- IO { assertEquals(secret.toString,"ExternalPasswordSecret([REDACTED])");assert(!a.artifact.toString.contains(a.externalPassword.get)) }
    _ <- IO.blocking(Files.writeString(f.config.users.find(_.id == f.other.userId).get.tokens.head.hashFile,SecretCodec.sha256(SecretCodec.token())+"\n"))
    _ <- fails("unauthorized",f.artifacts.externalPassword(f.other,a.artifact.id))
    _ <- fails("unauthorized",f.artifacts.externalPassword(f.other,"f"*32))
  yield () }}
  test("recoverable password writes rollback with the metadata transaction") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.External))
    failed <- f.metadata.transaction { tx =>
      tx.putExternalPassword(a.artifact.id,Some(ExternalPasswordSecret("synthetic-uncommitted")))
      tx.put(a.artifact.copy(externalPasswordHash=Some(SecretCodec.sha256("synthetic-uncommitted"))))
      throw DomainError("unavailable")
    }.attempt
    copied <- f.artifacts.externalPassword(f.other,a.artifact.id)
    _ <- IO { assert(failed.isLeft);assertEquals(copied,a.externalPassword) }
  yield () }}
  test("NUL/Unicode metadata, exact reservations and complete upload/publish/read/delete") { run { f => for
    initialized <- f.artifacts.init(f.identity,request(Visibility.Public))
    _ <- IO { assertEquals(initialized.externalPassword,None); assertEquals(initialized.artifact.name,"name\u0000É") }
    reservation <- f.metadata.transaction(_.reservation)
    _ <- IO(assertEquals(reservation,bytes.length.toLong))
    _ <- f.artifacts.putChunk(f.identity,initialized.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    progress <- f.artifacts.status(f.identity,initialized.artifact.id)
    _ <- IO(assertEquals(progress.files.head.ranges,Vector((0L,bytes.length.toLong))))
    ready <- f.artifacts.finish(f.identity,initialized.artifact.id)
    _ <- IO(assertEquals(ready.state,UploadState.Ready))
    _ <- f.artifacts.openContent(ready.id,"資料/file.txt",None,None,None).use { (_,file) => IO.blocking(assertEquals(file.read(0,1024).toVector,bytes.toVector)) }
    _ <- f.artifacts.delete(f.other,ready.id) // Shared ready catalogue: any live manager may delete.
    _ <- fails("not-found",f.artifacts.contentInfo(ready.id,None,None,None))
    total <- f.metadata.transaction(_.reservation)
    _ <- IO(assertEquals(total,0L))
  yield () }}
  test("shared incomplete reads and abort coexist with owner-only upload mutations") { run { f => for
    a <- f.artifacts.init(f.identity,request())
    visible <- f.artifacts.info(f.other,a.artifact.id)
    _ <- IO(assertEquals(visible.id,a.artifact.id))
    status <- f.artifacts.status(f.other,a.artifact.id)
    _ <- IO(assertEquals(status.state,UploadState.Uploading))
    page <- f.catalogue.list(f.other,manure.api.CatalogueQuery("",false,None,None,manure.api.CatalogueSort.CreatedAt,manure.api.SortDirection.Desc,20,None,Nil,None,None)).rethrow
    _ <- IO(assert(page._1.exists(_.id == a.artifact.id)))
    _ <- fails("session-not-owned",f.artifacts.patch(f.other,a.artifact.id,ArtifactPatch(Some("forbidden"),None,TtlPatch.Unchanged)))
    updated <- f.artifacts.patch(f.identity,a.artifact.id,ArtifactPatch(Some("owner patch"),None,TtlPatch.Unchanged))
    _ <- IO(assertEquals(updated.artifact.name,"owner patch"))
    _ <- fails("session-not-owned",f.artifacts.putChunk(f.other,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes)))
    _ <- f.metadata.transaction(tx => tx.put(a.artifact.copy(state=UploadState.Publishing)))
    _ <- fails("session-not-owned",f.artifacts.finish(f.other,a.artifact.id))
    state <- f.metadata.transaction(_.artifact(a.artifact.id).get.state)
    _ <- IO(assertEquals(state,UploadState.Publishing))
    _ <- f.artifacts.delete(f.other,a.artifact.id)
    _ <- fails("not-found",f.artifacts.info(f.identity,a.artifact.id))
  yield () }}
  test("any manager may rotate an incomplete external password without advancing activity") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.External))
    _ <- IO { f.clock.now += 5 }
    password <- f.artifacts.rotate(f.other,a.artifact.id)
    updated <- f.artifacts.info(f.other,a.artifact.id)
    _ <- IO { assert(SecretCodec.verify(password,updated.externalPasswordHash.get)); assertEquals(updated.lastActivityAt,a.artifact.lastActivityAt) }
  yield () }}
  test("only successful PATCH and chunk including duplicate ACK refresh idle activity; reads and rejected mutations do not") { run { f => for
    initialized <- f.artifacts.init(f.identity,request(Visibility.External))
    id = initialized.artifact.id
    original = initialized.artifact.lastActivityAt
    _ <- IO { f.clock.now += 10 }
    _ <- f.artifacts.info(f.other,id)
    _ <- f.artifacts.status(f.other,id)
    _ <- f.catalogue.list(f.other,manure.api.CatalogueQuery("",true,None,None,manure.api.CatalogueSort.Name,manure.api.SortDirection.Asc,20,None,Nil,None,None)).rethrow
    _ <- f.artifacts.rotate(f.other,id)
    untouched <- f.metadata.transaction(_.artifact(id).get.lastActivityAt)
    _ <- IO(assertEquals(untouched,original))
    _ <- fails("session-not-owned",f.artifacts.patch(f.other,id,ArtifactPatch(Some("forbidden"),None,TtlPatch.Unchanged)))
    _ <- f.artifacts.patch(f.identity,id,ArtifactPatch(Some("successful patch"),None,TtlPatch.Unchanged))
    patched <- f.metadata.transaction(_.artifact(id).get.lastActivityAt)
    _ <- IO { assertEquals(patched,f.clock.now);f.clock.now += 10 }
    _ <- fails("invalid-range",f.artifacts.putChunk(f.identity,id,"資料/file.txt",0,bytes,"0"*64))
    rejected <- f.metadata.transaction(_.artifact(id).get.lastActivityAt)
    _ <- IO(assertEquals(rejected,patched))
    _ <- f.artifacts.putChunk(f.identity,id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    committed <- f.metadata.transaction(_.artifact(id).get.lastActivityAt)
    _ <- IO { assertEquals(committed,f.clock.now);f.clock.now += f.config.limits.incompleteSessionTtl-1 }
    _ <- f.artifacts.putChunk(f.identity,id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    duplicate <- f.metadata.transaction(_.artifact(id).get.lastActivityAt)
    _ <- IO { assertEquals(duplicate,f.clock.now);f.clock.now += f.config.limits.incompleteSessionTtl-1 }
    retained <- f.artifacts.sweep()
    _ <- IO { assertEquals(retained,0);f.clock.now += 2 }
    _ <- f.artifacts.status(f.other,id)
    removed <- f.artifacts.sweep()
    _ <- IO(assertEquals(removed,1))
  yield () }}
  test("failed publish mark and startup recovery are not successful-publish activity; ready commit and idempotency are exact") { run { f => for
    initialized <- f.artifacts.init(f.identity,request())
    id = initialized.artifact.id
    _ <- f.artifacts.putChunk(f.identity,id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    before <- f.metadata.transaction(_.artifact(id).get.lastActivityAt)
    _ <- IO { f.clock.now += 10;f.faults.armed=Set("after_publishing_commit") }
    _ <- fails("unavailable",f.artifacts.finish(f.identity,id))
    marked <- f.metadata.transaction(_.artifact(id).get)
    _ <- IO { assertEquals(marked.state,UploadState.Publishing);assertEquals(marked.lastActivityAt,before);f.clock.now += 10 }
    _ <- f.artifacts.reconcile()
    recovered <- f.metadata.transaction(_.artifact(id).get)
    _ <- IO { assertEquals(recovered.state,UploadState.Ready);assertEquals(recovered.lastActivityAt,before) }
    second <- f.artifacts.init(f.identity,request())
    _ <- f.artifacts.putChunk(f.identity,second.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    _ <- IO { f.clock.now += 10 }
    ready <- f.artifacts.finish(f.identity,second.artifact.id)
    _ <- IO { assertEquals(ready.lastActivityAt,f.clock.now);f.clock.now += 10 }
    retry <- f.artifacts.finish(f.other,second.artifact.id)
    _ <- IO(assertEquals(retry.lastActivityAt,ready.lastActivityAt))
  yield () }}
  test("chunk ACK follows the payload write and receipt commit; retry heals corrupt bytes") { run { f => for
    a <- f.artifacts.init(f.identity,request())
    _ <- IO { f.faults.armed = Set("before_receipt_commit") }
    _ <- fails("unavailable",f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes)))
    missing <- f.artifacts.status(f.identity,a.artifact.id)
    _ <- IO(assertEquals(missing.files.head.receivedBytes,0L))
    _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    _ <- IO.blocking(corrupt(f,a.artifact,Exact.utf8("corrupt")))
    _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    _ <- IO.blocking(assertStaged(f,a.artifact))
    conflict = bytes.updated(0,'X'.toByte)
    _ <- fails("chunk-conflict",f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,conflict,SecretCodec.sha256(conflict)))
    // Rejecting the conflict must not overwrite the bytes restored by the retry.
    ready <- f.artifacts.finish(f.identity,a.artifact.id)
    _ <- f.artifacts.openContent(ready.id,"資料/file.txt",None,None,Some(f.identity)).use { (_,file) =>
      IO.blocking(assertEquals(file.read(0,1024).toVector,bytes.toVector))
    }
  yield () }}
  test("each interrupted publication remains unserved then reconciles ready or resumable") { run { f =>
    val windows = List("publishing_commit","after_publishing_commit") ++ publishWindows ++ List("before_ready_commit","ready_commit")
    windows.traverse_ { window => for
      a <- f.artifacts.init(f.identity,request(Visibility.Public))
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
      _ <- IO { f.faults.armed = Set(window) }
      _ <- fails("unavailable",f.artifacts.finish(f.identity,a.artifact.id))
      before <- f.metadata.transaction(_.artifact(a.artifact.id).get)
      _ <- IO(assert(before.state != UploadState.Ready))
      _ <- fails("not-found",f.artifacts.contentInfo(a.artifact.id,None,None,None))
      _ <- f.artifacts.reconcile()
      reconciled <- f.metadata.transaction(_.artifact(a.artifact.id).get)
      ready <- if reconciled.state == UploadState.Ready then IO.pure(reconciled) else f.artifacts.finish(f.identity,a.artifact.id)
      _ <- IO(assertEquals(ready.state,UploadState.Ready))
      _ <- f.artifacts.openContent(ready.id,"資料/file.txt",None,None,None).use((_,file) => IO.blocking(assertEquals(file.read(0,1024).toVector,bytes.toVector)))
    yield () }
  }}
  test("hash mismatch repairs receipts before reporting and never serves a partial ready tree") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.Public))
    _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    _ <- IO.blocking(corrupt(f,a.artifact,Array.fill(bytes.length)('x'.toByte)))
    _ <- fails("hash-mismatch",f.artifacts.finish(f.identity,a.artifact.id))
    progress <- f.artifacts.status(f.identity,a.artifact.id)
    _ <- IO(assertEquals(progress.files.head.receivedBytes,0L))
    _ <- fails("not-found",f.artifacts.contentInfo(a.artifact.id,None,None,None))
    _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    _ <- f.artifacts.finish(f.identity,a.artifact.id)
  yield () }}
  test("directory-only, zero-byte and nested manifests preserve real empty topology") { run { f =>
    val entries = Vector(ManifestEntry("empty/deep",true),ManifestEntry("zero",false,0,SecretCodec.sha256(Array.emptyByteArray)))
    for
      a <- f.artifacts.init(f.identity,InitUpload("dirs",ArtifactKind.Directory,Visibility.Public,entries,None,Vector.empty,None,None))
      ready <- f.artifacts.finish(f.identity,a.artifact.id)
      (directory,size) <- IO.blocking(emptyTopology(f,ready))
      _ <- IO { assert(directory); assertEquals(size,0L) }
    yield ()
  }}
  test("external password one-time disclosure, original grant expiry/binding and rotation") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.External))
    password = a.externalPassword.get
    _ <- IO(assert(!a.artifact.toString.contains(password)))
    _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    _ <- f.artifacts.finish(f.identity,a.artifact.id)
    issued <- f.artifacts.unlock(a.artifact.id,password)
    _ <- f.artifacts.contentInfo(a.artifact.id,Some(issued._1),None,None)
    other <- uploaded(f,Visibility.External)
    _ <- fails("password-required",f.artifacts.contentInfo(other.id,Some(issued._1),None,None))
    rotated <- f.artifacts.rotate(f.identity,a.artifact.id)
    _ <- IO(assert(rotated != password))
    _ <- fails("password-required",f.artifacts.contentInfo(a.artifact.id,Some(issued._1),None,None))
    _ <- fails("password-invalid",f.artifacts.unlock(a.artifact.id,password))
    newer <- f.artifacts.unlock(a.artifact.id,rotated)
    _ <- IO { f.clock.now = newer._2 }
    _ <- fails("password-required",f.artifacts.contentInfo(a.artifact.id,Some(newer._1),None,None))
  yield () }}
  test("grant capacity keeps newly issued grant even when its hash sorts below timestamp-tied predecessor") { run { f =>
    val tokens = Vector(0.toByte,1.toByte).map(b => java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(Array.fill[Byte](32)(b))).sortBy(SecretCodec.sha256)
    for
      a <- uploaded(f,Visibility.External)
      _ <- f.metadata.transaction { tx =>
        val now = f.clock.now
        tx.putContent(ContentGrant(SecretCodec.sha256(tokens(1)),a.id,now+100,now,None,None,None,a.externalPasswordHash))
        tx.putContent(ContentGrant(SecretCodec.sha256(tokens(0)),a.id,now+100,now,None,None,None,a.externalPasswordHash))
        tx.trimContent(a.id,1,SecretCodec.sha256(tokens(0)))
      }
      _ <- f.artifacts.contentInfo(a.id,Some(tokens(0)),None,None)
      _ <- fails("password-required",f.artifacts.contentInfo(a.id,Some(tokens(1)),None,None))
    yield ()
  }}
  test("single-use handoff and token-bound content grant revoke at logout and credential change") { run { f => for
    a <- uploaded(f)
    handoff <- f.artifacts.createGrant(f.identity,a.id)
    grant <- f.artifacts.redeem(a.id,handoff)
    _ <- fails("grant-invalid",f.artifacts.redeem(a.id,handoff))
    _ <- f.artifacts.contentInfo(a.id,Some(grant._1),None,None)
    _ <- f.artifacts.logout(f.identity)
    _ <- fails("grant-required",f.artifacts.contentInfo(a.id,Some(grant._1),None,None))
    second <- f.artifacts.createGrant(f.identity,a.id)
    secondGrant <- f.artifacts.redeem(a.id,second)
    _ <- IO.blocking(Files.writeString(f.config.users.head.tokens.head.hashFile,SecretCodec.sha256(SecretCodec.token())+"\n"))
    _ <- fails("grant-required",f.artifacts.contentInfo(a.id,Some(secondGrant._1),None,None))
    _ <- fails("unauthorized",f.artifacts.info(f.identity,a.id))
  yield () }}
  test("expiry uses original float64 boundary; publishing is not idle-swept") { run { f => for
    a <- f.artifacts.init(f.identity,request(Visibility.Public).copy(expiresInSeconds=Some(60)))
    expiry = a.artifact.expiresAtSeconds.get
    _ <- IO { f.clock.now = Math.nextDown(expiry) }
    _ <- f.artifacts.info(f.identity,a.artifact.id)
    _ <- IO { f.clock.now = expiry }
    _ <- fails("expired",f.artifacts.info(f.identity,a.artifact.id))
    removed <- f.artifacts.sweep()
    _ <- IO(assertEquals(removed,1))
    b <- f.artifacts.init(f.identity,request())
    _ <- f.metadata.transaction(tx => tx.put(b.artifact.copy(state=UploadState.Publishing)))
    _ <- IO { f.clock.now += f.config.limits.incompleteSessionTtl+1 }
    _ <- f.artifacts.sweep()
    still <- f.metadata.transaction(_.artifact(b.artifact.id))
    _ <- IO(assertEquals(still.map(_.state),Some(UploadState.Publishing)))
  yield () }}
  test("a management download needs a live credential first, then an existing, unexpired, ready artifact") { run { f => for
    a <- f.artifacts.init(f.identity,request().copy(expiresInSeconds=Some(60)))
    id = a.artifact.id
    _ <- fails("not-found",f.artifacts.downloadable(f.identity,id))
    _ <- fails("not-found",f.artifacts.downloadable(f.identity,"f"*32))
    _ <- f.artifacts.putChunk(f.identity,id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
    _ <- f.artifacts.finish(f.identity,id)
    found <- f.artifacts.downloadable(f.other,id)
    _ <- IO(assertEquals((found.id,found.state,found.manifest.map(_.path)),(id,UploadState.Ready,Vector("資料/file.txt"))))
    _ <- IO { f.clock.now = a.artifact.expiresAtSeconds.get }
    _ <- fails("expired",f.artifacts.downloadable(f.identity,id))
    // A revoked credential fails before the artifact is looked up, whatever its state.
    _ <- IO.blocking(Files.writeString(f.config.users.find(_.id == f.other.userId).get.tokens.head.hashFile,SecretCodec.sha256(SecretCodec.token())+"\n"))
    _ <- fails("unauthorized",f.artifacts.downloadable(f.other,id))
    _ <- fails("unauthorized",f.artifacts.downloadable(f.other,"f"*32))
  yield () }}

  // ---- The store's own failures at the callers of this service (slice S2-PM, design 2.1). ----

  /** The fixture's service over a store that fails the units a case names ([[StoreFaults]]), with a gate of its own. */
  private def failing(f: Setup): IO[(StoreFaults,Artifacts)] = Semaphore[IO](1L).map { gate =>
    val faults = new StoreFaults
    (faults,TestArtifacts(faults.metadata(f.metadata),f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults))
  }
  test("checked chunk refusals preserve preflight and owner order, abort the receipt unit and leave defects outside the error channel") { run { f =>
    failing(f).flatMap { (faults,service) =>
      val defect = new IllegalStateException("unexpected read failure")
      val path = request().files.head.path
      val digest = SecretCodec.sha256(bytes)
      for
        made <- f.artifacts.init(f.identity,request())
        id = made.artifact.id
        invalid <- service.checked.putChunk(f.other,id,"../outside",0,bytes,digest)
        forbidden <- service.checked.putChunk(f.other,id,path,0,bytes,digest)
        _ <- IO { f.faults.armed = Set("before_receipt_commit") }
        aborted <- service.checked.putChunk(f.identity,id,path,0,bytes,digest)
        before <- f.artifacts.status(f.identity,id)
        retried <- service.checked.putChunk(f.identity,id,path,0,bytes,digest)
        _ <- faults.fail("metadata",defect,FaultPoint.Refused,0)
        failed <- service.checked.info(f.identity,id).attempt
        _ <- IO {
          assertEquals(invalid.left.toOption,Some(DomainError("invalid-path")))
          assertEquals(forbidden.left.toOption,Some(DomainError("session-not-owned")))
          assertEquals(aborted.left.toOption,Some(DomainError("unavailable")))
          assertEquals(before.files.head.receivedBytes,0L)
          assertEquals(retried.toOption,Some(bytes.length.toLong))
          assertEquals(failed.left.toOption,Some(defect))
        }
      yield ()
    }
  }}
  test("a pinned file closes on cancellation or loss of the read answer; a failed close cannot replace the original refusal") { run { f =>
    val calls = new StoreCalls(f.metadata)
    val closed = new java.util.concurrent.atomic.AtomicInteger
    val secondary = new java.io.IOException("close failed")
    val primary = ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.OutcomeUnknown,None)
    val payloads = f.payloads
    val files = new Payloads:
      export payloads.{open as _,*}
      def open(a: Artifact,path: String): OpenedPayload =
        val file = payloads.open(a,path)
        new OpenedPayload:
          export file.{size,read}
          def close(): Unit =
            file.close()
            if closed.incrementAndGet() == 1 then throw secondary
    for
      a <- uploaded(f,Visibility.Public)
      gate <- Semaphore[IO](1L)
      service = TestArtifacts(calls.metadata,files,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
      open = service.openContent(a.id,a.manifest.head.path,None,None,None).use(_ => IO.unit)
      _ <- calls.afterNextRead(IO.raiseError(primary))
      lost <- open.attempt
      _ <- IO {
        assert(lost.left.exists(_ eq primary))
        assertEquals(primary.getSuppressed.toList,List[Throwable](secondary))
        assertEquals(closed.get(),1)
      }
      entered <- Deferred[IO,Unit]
      _ <- calls.afterNextRead(entered.complete(()) *> IO.never)
      _ <- Resource.make(open.start)(_.cancel).use { request =>
        IO.race(entered.get,request.join).map(result => assert(result.isLeft,"acquisition ended before cancellation"))
      }
      _ <- IO(assertEquals(closed.get(),2))
      _ <- open
      _ <- IO(assertEquals(closed.get(),3))
    yield ()
  }}
  private def raises[A](failure: Throwable,work: IO[A]): IO[Unit] = work.attempt.map(result => assertEquals(result.left.toOption,Some(failure)))
  private def stored(f: Setup,id: String): IO[Option[UploadState]] = f.metadata.transaction(_.artifact(id).map(_.state))
  test("publishing repair inside a unit counts receipts only in its preflight read") { run { f => for
    gate <- Semaphore[IO](1L)
    calls = new StoreCalls(f.metadata)
    service = TestArtifacts(calls.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
    made <- f.artifacts.init(f.identity,request())
    a = made.artifact
    _ <- f.metadata.transaction(_.put(a.copy(state=UploadState.Publishing)))
    _ <- fails("state-conflict",service.finish(f.identity,a.id))
    units <- calls.units
    recovered <- stored(f,a.id)
    _ <- IO {
      val lookup = Vector("artifact " + a.id)
      val preflight = if f.metadata.uploadReceiptCapacity.nonEmpty then lookup :+ "receiptCount" else lookup
      assertEquals(units,Vector(StoreCalls.Seen("read",preflight),StoreCalls.Seen("transaction",lookup)))
      assertEquals(recovered,Some(UploadState.Uploading))
    }
  yield () }}

  /** An upload with all its bytes, not finished. */
  private def staged(f: Setup): IO[Artifact] = for
    initialized <- f.artifacts.init(f.identity,request())
    _ <- f.artifacts.putChunk(f.identity,initialized.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
  yield initialized.artifact
  test("a unit of a publication that the store fails leaves the state its crash window defines, whatever the class: nothing is made again in place, and the next finish completes it") { run { f => failing(f).flatMap { (faults,service) => for
    _ <- StoreFaults.classes.traverse_ { failure => for
      // The unit that marks the artifact as publishing is refused: nothing of it exists, and the upload is as it was.
      a <- staged(f)
      _ <- faults.fail("metadata",failure,FaultPoint.Refused,1)
      _ <- raises(failure,service.finish(f.identity,a.id))
      refused <- stored(f,a.id)
      _ <- IO { assertEquals(refused,Some(UploadState.Uploading),failure.failureClass.code); assert(!live(f,a)) }
      first <- service.finish(f.identity,a.id)
      // The unit that marks it ready is refused: it stays publishing with its tree published; the next finish recovers
      // it and answers the conflict once.
      b <- staged(f)
      _ <- faults.fail("metadata",failure,FaultPoint.Refused,2)
      _ <- raises(failure,service.finish(f.identity,b.id))
      marked <- stored(f,b.id)
      _ <- IO { assertEquals(marked,Some(UploadState.Publishing),failure.failureClass.code); assert(live(f,b)) }
      _ <- fails("state-conflict",service.finish(f.identity,b.id))
      second <- service.finish(f.identity,b.id)
      _ <- IO(assertEquals((first.state,second.state),(UploadState.Ready,UploadState.Ready),failure.failureClass.code))
    yield () }
    // The same two units kept their work and the store's answer was lost: the outcome is unknown, here the whole unit.
    c <- staged(f)
    _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,1)
    _ <- raises(StoreFaults.unknown,service.finish(f.identity,c.id))
    marked <- stored(f,c.id)
    _ <- IO { assertEquals(marked,Some(UploadState.Publishing)); assert(!live(f,c)) }
    _ <- fails("state-conflict",service.finish(f.identity,c.id))
    recovered <- service.finish(f.identity,c.id)
    d <- staged(f)
    _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,2)
    _ <- raises(StoreFaults.unknown,service.finish(f.identity,d.id))
    answered <- service.finish(f.identity,d.id)
    _ <- IO { assertEquals((recovered.state,answered.state),(UploadState.Ready,UploadState.Ready)); assert(live(f,c) && live(f,d)) }
  yield () }}}
  test("a deletion that the store fails leaves the artifact as it was, or deleted with its trees left to the cleaner; a pass of the sweeper ends at the deletion that failed, and the next pass makes it") { run { f => failing(f).flatMap { (faults,service) => for
    _ <- StoreFaults.classes.traverse_ { failure => for
      a <- uploaded(f)
      _ <- faults.fail("metadata",failure,FaultPoint.Refused,0)
      _ <- raises(failure,service.delete(f.identity,a.id))
      kept <- f.artifacts.info(f.identity,a.id)
      _ <- IO { assertEquals(kept.state,UploadState.Ready,failure.failureClass.code); assert(live(f,a)) }
      _ <- service.delete(f.identity,a.id)
      _ <- fails("not-found",service.delete(f.identity,a.id))
      _ <- IO(assert(!live(f,a)))
    yield () }
    // The deletion kept its work and the answer was lost: the artifact is gone, its trees are the cleaner's.
    b <- uploaded(f)
    _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,0)
    _ <- raises(StoreFaults.unknown,service.delete(f.identity,b.id))
    _ <- fails("not-found",service.delete(f.identity,b.id))
    _ <- IO(assert(live(f,b)))
    _ <- service.sweep()
    _ <- IO(assert(!live(f,b)))
    // The sweeper, over two expired artifacts: the first deletion is refused.
    _ <- StoreFaults.classes.traverse_ { failure => for
      x <- f.artifacts.init(f.identity,request().copy(expiresInSeconds=Some(60)))
      y <- f.artifacts.init(f.identity,request().copy(expiresInSeconds=Some(60)))
      _ <- IO { f.clock.now += 61 }
      _ <- faults.units
      _ <- faults.fail("metadata",failure,FaultPoint.Refused,1)
      _ <- raises(failure,service.sweep())
      begun <- faults.units
      left <- Vector(x,y).traverse(i => stored(f,i.artifact.id))
      _ <- IO {
        assertEquals(begun.size,2,failure.failureClass.code + ": the pass went on after the deletion that failed: " + begun)
        assertEquals(left.map(_.nonEmpty),Vector(true,true),failure.failureClass.code)
      }
      removed <- service.sweep()
      _ <- IO(assertEquals(removed,2,failure.failureClass.code))
    yield () }
  yield () }}}
  test("what a client sends again after a unit of unknown outcome that did commit: a chunk is acknowledged again on its one receipt, and a second init makes a second upload beside the first") { run { f => failing(f).flatMap { (faults,service) => for
    a <- f.artifacts.init(f.identity,request())
    sha = SecretCodec.sha256(bytes)
    _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,0)
    _ <- raises(StoreFaults.unknown,service.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,sha))
    again <- service.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,sha)
    receipts <- f.metadata.transaction(_.receipts(a.artifact.id,"資料/file.txt"))
    _ <- IO { assertEquals(again,bytes.length.toLong); assertEquals(receipts,Vector(Receipt(a.artifact.id,"資料/file.txt",0,bytes.length,sha))) }
    before <- f.metadata.transaction(tx => (tx.reservation,tx.sessions(None)))
    _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,0)
    _ <- raises(StoreFaults.unknown,service.init(f.identity,request()))
    second <- service.init(f.identity,request())
    after <- f.metadata.transaction(tx => (tx.reservation,tx.sessions(None)))
    _ <- IO(assertEquals(after,(before._1+2*bytes.length,before._2+2)))
    // The upload nobody continues leaves with the idle sweep, its reservation with it.
    _ <- IO { f.clock.now += f.config.limits.incompleteSessionTtl+1 }
    removed <- service.sweep()
    left <- f.metadata.transaction(tx => (tx.reservation,tx.sessions(None)))
    _ <- IO { assertEquals(removed,3); assertEquals(left,(0L,0L)) }
  yield () }}}

  // ---- Units of work that only read, the ids alone and the ids that may be due (slice S2-PM, design 2.2). ----

  test("a unit of work that only reads is given a view with no call that writes; the ids alone and the ids that may be due are pages in the order of the ids, and every upload and every expired artifact is among those that may be due") { run { f => for
    writing <- (f.metadata.read(tx => tx.isInstanceOf[MetadataTxn] || tx.accounts.isInstanceOf[AuthTxn]),
      f.search.read(tx => tx.isInstanceOf[SearchTxn] || tx.accounts.isInstanceOf[AuthTxn])).tupled
    _ <- IO(assertEquals(writing,(false,false),"a view of a unit that only reads has a call that writes"))
    made <- (1 to 5).toVector.traverse(_ => f.artifacts.init(f.identity,request()).map(_.artifact.id))
    sorted = made.sortWith(Exact.compare(_,_) < 0)
    pages <- f.metadata.read(tx => (tx.ids(None,2),tx.ids(Some(sorted(1)),2),tx.ids(Some(sorted(3)),2),tx.ids(Some(sorted(4)),2),tx.artifacts(None,10).map(_.id)))
    _ <- IO(assertEquals(pages,(sorted.take(2),sorted.slice(2,4),sorted.drop(4),Vector.empty,sorted)))
    // All five are uploads: each is one that may be due, whatever its age.
    uploads <- f.metadata.read(tx => (tx.due(None,10,f.clock.now),tx.due(None,2,f.clock.now),tx.due(Some(sorted(3)),2,f.clock.now)))
    _ <- IO(assertEquals(uploads,(sorted,sorted.take(2),sorted.drop(4))))
    // Two become ready, one of them with an expiry that passes: the uploads and the expired one must be answered.
    _ <- sorted.take(2).traverse_ { id =>
      f.artifacts.putChunk(f.identity,id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes)) *> f.artifacts.finish(f.identity,id)
    }
    _ <- f.artifacts.patch(f.identity,sorted(0),ArtifactPatch(None,None,TtlPatch.After(60)))
    expiry <- f.metadata.read(_.artifact(sorted(0)).get.expiresAtSeconds.get)
    answered <- f.metadata.read(tx => (tx.due(None,10,Math.nextDown(expiry)),tx.due(None,10,expiry)))
    _ <- IO {
      val (before,at) = answered
      Vector(before,at).foreach { ids => assertEquals(ids,ids.sortWith(Exact.compare(_,_) < 0)); assert(ids.toSet.subsetOf(sorted.toSet)) }
      assert(sorted.drop(2).toSet.subsetOf(before.toSet),"an upload is not among the ids that may be due")
      assert((sorted.drop(2).toSet + sorted(0)).subsetOf(at.toSet),"an artifact at its expiry is not among the ids that may be due")
    }
  yield () }}
  test("each operation that judges a credential and writes nothing is one unit of work that only reads; a publication's first lookup and the pages of recovery and of the sweeper are too; the cleaner is a unit that may write and asks for the ids alone, page by page") { run { f => Semaphore[IO](1L).flatMap { gate =>
    val calls = new StoreCalls(f.metadata)
    val service = TestArtifacts(calls.metadata,f.payloads,f.config.limits.copy(sweepBatch=2),f.clock,f.auth,f.lease,gate,f.faults)
    def units[A](work: IO[A]): IO[Vector[StoreCalls.Seen]] = calls.units *> work *> calls.units
    val listing = CataloguePolicy.prepare(wire.CatalogueQuery("",false,None,None,wire.CatalogueSort.Name,wire.SortDirection.Asc,20,None,Nil,None,None),f.config.limits,f.clock.now)
    for
      ready <- uploaded(f,Visibility.External)
      second <- uploaded(f)
      upload <- staged(f)
      reads <- Vector[(String,IO[Unit])](
        "info" -> service.info(f.identity,ready.id).void,
        "downloadable" -> service.downloadable(f.identity,ready.id).void,
        "status" -> service.status(f.identity,upload.id).void,
        "externalPassword" -> service.externalPassword(f.identity,ready.id).void,
        "externalInfo" -> service.externalInfo(ready.id).void,
        "contentInfo" -> service.contentInfo(ready.id,None,None,Some(f.identity)).void,
        "openContent" -> service.openContent(ready.id,"資料/file.txt",None,None,Some(f.identity)).use(_ => IO.unit),
        "snapshot" -> service.snapshot(f.identity,None,10).void,
        "catalogue" -> service.catalogue(f.identity,listing).void
      ).traverse((name,work) => units(work).map(seen => name -> seen.map(_.kind)))
      _ <- IO(assertEquals(reads.filterNot(_._2 == Vector("read")),Vector.empty))
      published <- units(service.finish(f.identity,upload.id))
      _ <- IO(assertEquals(published.map(_.kind),Vector("read","transaction","transaction")))
      // An orphan tree beside three stored artifacts, with pages of two: the cleaner reads the ids in two pages.
      orphan = ready.copy(id="0"*32)
      _ <- IO.blocking(plantOrphan(f,orphan))
      recovered <- units(service.reconcile())
      _ <- IO.blocking { assert(!anyPayload(f,orphan)); plantOrphan(f,orphan) }
      swept <- units(service.sweep())
      _ <- IO {
        val cleaner = StoreCalls.Seen("transaction",Vector("ids","ids"))
        assertEquals(recovered.head,StoreCalls.Seen("read",Vector("artifacts")))
        assertEquals(recovered.filter(_.calls.contains("artifacts")).map(_.kind),Vector("read","read"),"a page of recovery")
        assertEquals(recovered.last,cleaner)
        assertEquals(swept.filter(_.calls.contains("due")),Vector.fill(2)(StoreCalls.Seen("read",Vector("due"))),"a page of the sweeper")
        assertEquals(swept.last,cleaner)
        assert(!swept.exists(_.calls.contains("artifacts")),"the sweeper or the cleaner read whole artifacts: " + swept)
        assert(!anyPayload(f,orphan) && Vector(ready,second,upload).forall(a => live(f,a)),"the cleaner's trees")
      }
    yield ()
  }}}
  /** A pass of the sweeper over six artifacts after their upload's idle time has passed: one expired, an idle
    * upload, a publishing artifact without an expiry, an expired one that carries the `publishing` mark of a
    * publication that is not running, a ready one without an expiry, and an upload that receives a chunk after the
    * page was read. For each, whether the pass deleted it and how many units of work the pass opened for it; and what
    * the pass says it removed. */
  private def swept(f: Setup): IO[(Map[String,Boolean],Map[String,Int],Int)] = Semaphore[IO](1L).flatMap { gate =>
    val calls = new StoreCalls(f.metadata)
    val service = TestArtifacts(calls.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
    val sha = SecretCodec.sha256(bytes)
    for
      expiring <- f.artifacts.init(f.identity,request().copy(expiresInSeconds=Some(60)))
      _ <- f.artifacts.putChunk(f.identity,expiring.artifact.id,"資料/file.txt",0,bytes,sha) *> f.artifacts.finish(f.identity,expiring.artifact.id)
      idle <- f.artifacts.init(f.identity,request())
      publishing <- f.artifacts.init(f.identity,request())
      _ <- f.metadata.transaction(tx => tx.put(publishing.artifact.copy(state=UploadState.Publishing)))
      stalled <- f.artifacts.init(f.identity,request().copy(expiresInSeconds=Some(60)))
      _ <- f.metadata.transaction(tx => tx.put(stalled.artifact.copy(state=UploadState.Publishing)))
      ready <- uploaded(f)
      fresh <- f.artifacts.init(f.identity,request())
      labelled = Vector("expired" -> expiring.artifact.id,"idle" -> idle.artifact.id,"publishing" -> publishing.artifact.id,
        "expired publishing" -> stalled.artifact.id,"ready" -> ready.id,"fresh" -> fresh.artifact.id)
      _ <- IO { f.clock.now += f.config.limits.incompleteSessionTtl+1 }
      _ <- calls.afterNextRead(f.artifacts.putChunk(f.identity,fresh.artifact.id,"資料/file.txt",0,bytes,sha).void)
      _ <- calls.units
      removed <- service.sweep()
      seen <- calls.units
      deleted <- labelled.traverse((label,id) => f.metadata.read(_.artifact(id).isEmpty).map(label -> _))
    yield (deleted.toMap,labelled.map((label,id) => label -> seen.count(unit => unit.kind == "transaction" && unit.calls.contains("artifact " + id))).toMap,removed)
  }
  test("a pass of the sweeper deletes an expired artifact, whatever its state, and an idle upload, and neither an idle publishing artifact nor an upload that received a chunk after its page was read; a store that answers only what may be due deletes the same and is asked no unit for a ready artifact that is not expired") {
    // An expired artifact is deleted whatever its state, as before the port had `due`: a publication that is running
    // holds the gate, so the mark a pass meets is of one that is not.
    val deletes = Map("expired" -> true,"idle" -> true,"publishing" -> false,"expired publishing" -> true,"ready" -> false,"fresh" -> false)
    // The leg's store answers every id: a unit for every artifact of the page, as before the port had the call.
    val (deleted,units,removed) = resource.use(swept).unsafeRunSync()
    assertEquals((deleted,removed),(deletes,3))
    assertEquals(units,deletes.map((label,_) => label -> 1))
    chooseMemory.foreach { memory =>
      val (dueDeleted,dueUnits,dueRemoved) = memory(MemoryChoices(dueOnly=true,part=None)).use(swept).unsafeRunSync()
      assertEquals((dueDeleted,dueRemoved),(deletes,3))
      assertEquals(dueUnits,Map("expired" -> 1,"idle" -> 1,"publishing" -> 0,"expired publishing" -> 1,"ready" -> 0,"fresh" -> 1))
    }
  }
  /** An upload without an expiry that is idle when a pass begins and receives a chunk after the pass read its page;
    * the clock then moves on by the idle time, or by a second more when `past`, before the pass goes on to the
    * upload's unit. What the chunk was acknowledged with and by how many seconds the upload was past the idle time
    * since that chunk when the pass went on; whether the pass left it stored, what the pass says it removed, how many
    * units of work it opened for the upload, and whether anything of it is left under the root after the pass. */
  private def idleAgain(past: Boolean)(f: Setup): IO[(Option[(Long,Double)],Boolean,Int,Int,Boolean)] = Semaphore[IO](1L).flatMap { gate =>
    val calls = new StoreCalls(f.metadata)
    val service = TestArtifacts(calls.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
    val idle = f.config.limits.incompleteSessionTtl
    for
      upload <- f.artifacts.init(f.identity,request())
      id = upload.artifact.id
      _ <- IO { f.clock.now += idle+1 }
      chunk <- Deferred[IO,(Long,Double)]
      _ <- calls.afterNextRead(for
        received <- f.artifacts.putChunk(f.identity,id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
        _ <- IO { f.clock.now += (if past then idle+1 else idle) }
        active <- f.metadata.read(_.artifact(id).get.lastActivityAt)
        _ <- chunk.complete((received,f.clock.now-active-idle))
      yield ())
      _ <- calls.units
      removed <- service.sweep()
      seen <- calls.units
      committed <- chunk.tryGet
      stored <- f.metadata.read(_.artifact(id).nonEmpty)
      left <- IO.blocking(anyPayload(f,upload.artifact))
    yield (committed,stored,removed,seen.count(unit => unit.kind == "transaction" && unit.calls.contains("artifact " + id)),left)
  }
  test("an upload that received a chunk after its page was read is judged by its unit's own clock: it is kept while it has not been idle for the idle time since that chunk, and deleted in that pass, with its trees, when it has, on a store that answers every id and on one that answers only what may be due") {
    // The pass read its page while the upload was idle; the chunk then made it active; the pass went on when it had
    // been without activity for the idle time itself, which is not idle yet, or for a second more, which is.
    val kept = (Option((bytes.length.toLong,0.0)),true,0,1,true)
    val deleted = (Option((bytes.length.toLong,1.0)),false,1,1,false)
    // The leg's store answers every id, as PostgreSQL does: the unit's clock decides, as before the port had `due`.
    assertEquals(resource.use(idleAgain(past=false)).unsafeRunSync(),kept)
    assertEquals(resource.use(idleAgain(past=true)).unsafeRunSync(),deleted)
    chooseMemory.foreach { memory =>
      // An upload is among the ids that may be due whatever its age: its unit is opened there too, and decides.
      val dueOnly = MemoryChoices(dueOnly=true,part=None)
      assertEquals(memory(dueOnly).use(idleAgain(past=false)).unsafeRunSync(),kept)
      assertEquals(memory(dueOnly).use(idleAgain(past=true)).unsafeRunSync(),deleted)
    }
  }

  // ---- The four operations in parts, and the limits check (slice S2-PM, design 2.5). ----

  /** A store that removes at most two grants or snapshots a call: what the in-memory leg adds to each case below. */
  private val twoACall = MemoryChoices(dueOnly=false,part=Some(2))
  /** The fixture's service over a store that tells its units and calls ([[StoreCalls]]) under one that fails the
    * units a case names ([[StoreFaults]]): an operation in parts is counted, and interrupted between two parts. */
  private final class Parted(val f: Setup,val faults: StoreFaults,val calls: StoreCalls,val service: Artifacts,val search: Search):
    /** How many units of work that may write `work` took, and how often it made the watched call. */
    def counted[A](call: String)(work: IO[A]): IO[(Int,Int)] = calls.units *> work *> calls.units.map { seen =>
      (seen.count(_.kind == "transaction"),seen.map(_.calls.count(_.startsWith(call))).sum)
    }
    /** `work` with its second unit of work, if it takes one, failed by the store: the first part is made, nothing
      * after it. */
    def interrupted[A](work: IO[A]): IO[Either[Throwable,A]] = faults.fail("metadata",StoreFaults.unknown,FaultPoint.Refused,1) *> work.attempt <* faults.disarm
    /** `work` with the unit of work `skip` units on failed by the store at `point`, refused or behind a lost answer:
      * the failure `work` ended with, if any, and how many units of work it began. A caller that made the failed unit
      * again in place would have begun more than `skip`+1. */
    def failedAt[A](skip: Int,point: FaultPoint)(work: IO[A]): IO[(Option[Throwable],Int)] =
      faults.units *> faults.fail("metadata",StoreFaults.unknown,point,skip) *> work.attempt.flatMap(result => faults.disarm *> faults.units.map(begun => (result.left.toOption,begun.size)))
    /** Of these content grants, whether each one that is still stored is honoured: a fetch's authorization. */
    def retainedHonoured(id: String,content: Vector[String]): IO[Vector[Boolean]] =
      f.metadata.read(tx => content.filter(v => tx.content(SecretCodec.sha256(v)).nonEmpty)).flatMap(_.traverse(v => f.artifacts.contentInfo(id,Some(v),None,None).attempt.map(_.isRight)))
    /** What a fetch that presents this grant is refused with; `honoured` when it is not refused. */
    def presented(id: String,grant: String): IO[String] = f.artifacts.contentInfo(id,Some(grant),None,None).attempt.map(_.fold({ case e: DomainError => e.code; case e => throw e },_ => "honoured"))
    def fetched(id: String,grant: Option[String],identity: Option[Identity]): IO[Option[Vector[Byte]]] =
      f.artifacts.openContent(id,"資料/file.txt",grant,None,identity).use((_,file) => IO.blocking(file.read(0,bytes.length).toVector)).attempt.map(_.toOption)
    /** How many of these grants are stored, of either kind. */
    def left(values: Vector[String]): IO[Int] = f.metadata.read(tx => values.count(v => tx.content(SecretCodec.sha256(v)).nonEmpty || tx.oneTime(SecretCodec.sha256(v)).nonEmpty))
    /** Three content grants of the internal artifact made by `identity`, each through a one-time grant that stays
      * stored: six grants of the credential and of the artifact. All their values, the content grants last. */
    def granted(identity: Identity,id: String): IO[Vector[String]] = (1 to 3).toVector.traverse { _ =>
      f.artifacts.createGrant(identity,id).flatMap(once => f.artifacts.redeem(id,once).map(content => (once,content._1)))
    }.map(pairs => pairs.map(_._1) ++ pairs.map(_._2))
    def found(name: String): IO[List[String]] = search.query(f.other,wire.SearchQuery(name,wire.SearchMode.Lexical,wire.SearchFilter(None,None,None,Nil,None,None),10,None),f.config.apiOrigin)
      .map(_.hits.map(_.artifact.artifactId))
  private def parted[A](f: Setup)(body: Parted => IO[A]): IO[A] = Semaphore[IO](1L).flatMap { gate =>
    val calls = new StoreCalls(f.metadata)
    val faults = new StoreFaults
    val metadata = faults.metadata(calls.metadata)
    body(new Parted(f,faults,calls,TestArtifacts(metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults),
      SearchFixture.query(f.search,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None)))
  }
  /** `scenario` on the leg's store, which removes everything in one call, and, on the in-memory leg, on a store that
    * removes two a call. */
  private def wholeAndParts[A](scenario: Parted => IO[A])(whole: A => Unit,parts: A => Unit): Unit = wholeAndPartsOf(twoACall)(scenario)(whole,parts)
  private def wholeAndPartsOf[A](choices: MemoryChoices)(scenario: Parted => IO[A])(whole: A => Unit,parts: A => Unit): Unit =
    whole(resource.use(parted(_)(scenario)).unsafeRunSync())
    chooseMemory.foreach(memory => parts(memory(choices).use(parted(_)(scenario)).unsafeRunSync()))
  /** A case of the in-memory legs alone, on a store that removes two a call: PostgreSQL removes everything in one
    * unit and has no later part to fail. */
  private def inParts(name: String)(body: Parted => IO[Unit]): Unit =
    chooseMemory.foreach { memory => test(name) { memory(twoACall).use(parted(_)(body)).unsafeRunSync() } }
  /** Each later unit of an operation of three units, failed both ways: its place, how it failed, and how many of
    * the operation's six grants are stored after it. */
  private val laterUnits = Vector((1,FaultPoint.Refused,4),(1,FaultPoint.AfterCommit,2),(2,FaultPoint.Refused,2),(2,FaultPoint.AfterCommit,0))

  test("a patch that changes the visibility changes it in the unit in which no grant is left to revoke: on a store that removes in parts an interrupted patch leaves the artifact as it was, with fewer grants, and the patch made again completes; a store that removes everything takes one unit") {
    wholeAndParts { p => import p.*; for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      change = service.patch(f.identity,a.id,ArtifactPatch(None,Some(Visibility.Public),TtlPatch.Unchanged))
      first <- interrupted(change)
      between <- (f.artifacts.info(f.identity,a.id).map(_.visibility),left(values)).tupled
      (units,asked) <- counted("revokeArtifact")(if first.isLeft then change else IO.unit)
      after <- (f.artifacts.info(f.identity,a.id).map(_.visibility),left(values)).tupled
    yield (first.left.toOption,between,(units,asked),after) }(
      whole => assertEquals(whole,(None,(Visibility.Public,0),(0,0),(Visibility.Public,0))),
      parts => assertEquals(parts,(Some(StoreFaults.unknown),(Visibility.Internal,4),(2,2),(Visibility.Public,0))))
  }
  test("a rotation stands whatever is left of the grants: on a store that removes in parts a grant that is still stored carries the earlier password and is refused, and what is left is asked for again; a store that removes everything takes one unit") {
    wholeAndParts { p => import p.*; for
      a <- uploaded(f,Visibility.External)
      old <- f.artifacts.externalPassword(f.identity,a.id).map(_.get)
      values <- (1 to 5).toVector.traverse(_ => f.artifacts.unlock(a.id,old).map(_._1))
      // The units after the first are asked for what is left and may fail: the rotation's answer is the new password.
      rotated <- interrupted(service.rotate(f.identity,a.id))
      stored <- left(values)
      refused <- values.traverse(v => f.artifacts.contentInfo(a.id,Some(v),None,None).attempt.map(_.left.toOption.collect { case e: DomainError => e.code }))
      _ <- fails("password-invalid",f.artifacts.unlock(a.id,old))
      _ <- f.artifacts.unlock(a.id,rotated.toOption.get)
      again <- f.artifacts.unlock(a.id,rotated.toOption.get).map(_._1)
      (units,asked) <- counted("revokeArtifact")(service.rotate(f.identity,a.id))
      remaining <- left(values :+ again)
    yield (rotated.isRight,stored,refused.distinct,(units,asked),remaining) }(
      whole => assertEquals(whole,(true,0,Vector(Some("password-required")),(1,1),0)),
      // Five grants: the rotation's unit removes two and the next unit is the one the case fails, so three are left.
      // The second rotation meets those and two of the new password: its own unit and two more remove them.
      parts => assertEquals(parts,(true,3,Vector(Some("password-required")),(3,3),0)))
  }
  test("a deletion removes the artifact in the unit in which nothing else is left of it: on a store that removes in parts a deletion interrupted between two parts leaves the artifact readable, with fewer grants, and is completed when it is made again; a store that removes everything takes one unit") {
    wholeAndParts { p => import p.*; for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      first <- interrupted(service.delete(f.identity,a.id))
      between <- (f.artifacts.info(f.identity,a.id).attempt.map(_.map(_.state).left.map(_ => ())),left(values),IO(live(f,a))).tupled
      served <- f.artifacts.openContent(a.id,"資料/file.txt",None,None,Some(f.identity)).use((_,file) => IO.blocking(file.read(0,bytes.length).toVector)).attempt.map(_.toOption)
      (units,asked) <- counted("delete")(if first.isLeft then service.delete(f.identity,a.id) else IO.unit)
      _ <- fails("not-found",f.artifacts.info(f.identity,a.id))
      after <- (left(values),IO(live(f,a))).tupled
    yield (first.left.toOption,between,served,(units,asked),after) }(
      whole => assertEquals(whole,(None,(Left(()),0,false),None,(0,0),(0,false))),
      // Six grants and a snapshot: two grants a unit, then the unit that finds no more than a part.
      parts => assertEquals(parts,(Some(StoreFaults.unknown),(Right(UploadState.Ready),4,true),Some(bytes.toVector),(3,3),(0,false))))
  }
  test("a deletion of an artifact with more snapshots than a part first hides it from every query: interrupted after that part it is served by its id and not found, found again after start-up's reprojection, and deleted when the deletion is made again") {
    wholeAndParts { p => import p.*; for
      a <- uploaded(f)
      _ <- Vector("snapshotneedle one","snapshotneedle two","snapshotneedle three").traverse_(name => f.artifacts.patch(f.identity,a.id,ArtifactPatch(Some(name),None,TtlPatch.Unchanged)))
      versions <- f.search.read(_.snapshots(a.id).size)
      before <- found("snapshotneedle")
      first <- interrupted(service.delete(f.identity,a.id))
      hidden <- (f.artifacts.info(f.identity,a.id).attempt.map(_.map(_.name).toOption),found("snapshotneedle"),f.search.read(_.snapshots(a.id).size)).tupled
      served <- fetched(a.id,None,Some(f.identity))
      _ <- f.search.reproject()
      reprojected <- if first.isLeft then found("snapshotneedle") else IO.pure(Nil)
      _ <- if first.isLeft then service.delete(f.identity,a.id) else IO.unit
      after <- (f.artifacts.info(f.identity,a.id).attempt.map(_.isRight),found("snapshotneedle"),f.search.read(_.snapshots(a.id).size)).tupled
    yield (versions,before == List(a.id),first.isLeft,hidden,served.map(_ == bytes.toVector),reprojected == List(a.id),after) }(
      whole => assertEquals(whole,(4,true,false,(None,Nil,0),None,false,(false,Nil,0))),
      // After the part that hid it and removed two snapshots: served by its id, its file's bytes too, and not found.
      parts => assertEquals(parts,(4,true,true,(Some("snapshotneedle three"),Nil,2),Some(true),true,(false,Nil,0))))
  }
  test("the grants' sweep and a bearer token's own logout are asked again while the store answers that more is left; a logout that fails between two parts leaves the rest as it was and is made again; a store that removes everything is asked once") {
    wholeAndParts { p => import p.*; for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      first <- interrupted(service.logout(f.identity))
      between <- left(values)
      (units,asked) <- counted("revokeCredential")(if first.isLeft then service.logout(f.identity) else IO.unit)
      after <- left(values)
      // Six more, expired: the artifact is neither expired nor an upload, so the pass deletes nothing but grants.
      expiring <- granted(f.identity,a.id)
      _ <- IO { f.clock.now += f.config.limits.grantTtl+1 }
      (_,swept) <- counted("sweepGrants")(service.sweep())
      gone <- left(expiring)
      kept <- f.artifacts.info(f.identity,a.id).map(_.state)
    yield (first.left.toOption,between,(units,asked),after,swept,gone,kept) }(
      whole => assertEquals(whole,(None,0,(0,0),0,1,0,UploadState.Ready)),
      parts => assertEquals(parts,(Some(StoreFaults.unknown),4,(2,2),0,3,0,UploadState.Ready)))
  }
  test("a patch in parts, as designed: after an interrupted early part the artifact has its earlier visibility, a reader whose grant that part removed is refused grant-required, makes a grant anew and fetches, and a grant that is left is honoured; after the last unit no grant of the earlier visibility is honoured") {
    wholeAndPartsOf(MemoryChoices(dueOnly=false,part=Some(4))) { p => import p.*; for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      content = values.drop(3)
      change = service.patch(f.identity,a.id,ArtifactPatch(None,Some(Visibility.External),TtlPatch.Unchanged))
      first <- interrupted(change)
      visibility <- f.artifacts.info(f.identity,a.id).map(_.visibility)
      removed <- f.metadata.read(tx => content.filter(v => tx.content(SecretCodec.sha256(v)).isEmpty))
      refused <- removed.traverse(presented(a.id,_)).map(_.distinct)
      kept <- retainedHonoured(a.id,content)
      // While the artifact is internal still, the reader whose grant went makes one anew and fetches with it.
      anew <- if first.isLeft then f.artifacts.createGrant(f.identity,a.id).flatMap(f.artifacts.redeem(a.id,_)).map(grant => Option(grant._1)) else IO.pure(Option.empty[String])
      fetch <- anew.flatTraverse(grant => fetched(a.id,Some(grant),None))
      _ <- if first.isLeft then change.void else IO.unit
      after <- (f.artifacts.info(f.identity,a.id).map(_.visibility),left(values ++ anew.toVector),(content ++ anew.toVector).traverse(presented(a.id,_)).map(_.distinct)).tupled
    yield (first.isLeft,visibility,removed.nonEmpty,refused,kept.forall(identity),fetch.map(_ == bytes.toVector),after) }(
      // One unit: the visibility has changed, every grant went with it, and none is honoured under the new one.
      whole => assertEquals(whole,(false,Visibility.External,true,Vector("password-required"),true,Option.empty[Boolean],(Visibility.External,0,Vector("password-required")))),
      // Six grants, four a call: the first part removes a content grant at the least, and the artifact is as it was.
      parts => assertEquals(parts,(true,Visibility.Internal,true,Vector("grant-required"),true,Option(true),(Visibility.External,0,Vector("password-required")))))
  }
  inParts("a bearer token's own logout in parts ends no credential, as designed: a later unit that fails, refused or behind a lost answer, fails the logout; the grants that are left are as they were, stored and honoured, since the token is live; the unit is not made again in place, and the logout made again removes them") { p => import p.*
    laterUnits.traverse_ { (skip,point,stored) => for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      (failure,begun) <- failedAt(skip,point)(service.logout(f.identity))
      between <- left(values)
      honoured <- retainedHonoured(a.id,values.drop(3))
      again <- service.logout(f.identity).attempt
      after <- left(values)
      _ <- IO {
        assertEquals((failure,begun),(Option[Throwable](StoreFaults.unknown),skip+1),s"unit $skip, $point")
        assertEquals((between,honoured.forall(identity),honoured.size >= (if stored == 4 then 1 else 0),again.isRight,after),(stored,true,true,true,0),s"unit $skip, $point")
      }
    yield () }
  }
  inParts("the grants' sweep in parts: a later unit that fails, refused or behind a lost answer, ends the pass before the cleaner and is not made again in place; the next pass removes what is left") { p => import p.*
    laterUnits.traverse_ { (skip,point,stored) => for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      _ <- IO { f.clock.now += f.config.limits.grantTtl+1 }
      // A pass over one stored artifact: its page, the artifact's unit, then the units of the grants' sweep.
      (failure,begun) <- failedAt(skip+2,point)(service.sweep())
      between <- left(values)
      again <- service.sweep().attempt
      after <- left(values)
      _ <- f.artifacts.delete(f.identity,a.id)
      _ <- IO {
        assertEquals((failure,begun),(Option[Throwable](StoreFaults.unknown),skip+3),s"unit $skip, $point")
        assertEquals((between,again,after),(stored,Right(0),0),s"unit $skip, $point")
      }
    yield () }
  }
  inParts("a deletion in parts: a later unit that fails, refused or behind a lost answer, fails the deletion and is not made again in place; the artifact is stored and readable until the unit that removes it, and the deletion made again completes, or finds the artifact gone behind the lost answer, its trees left to the cleaner") { p => import p.*
    // Six grants and a snapshot, two a call: three units remove grants, the fourth removes the artifact.
    Vector((1,FaultPoint.Refused,(true,4)),(1,FaultPoint.AfterCommit,(true,2)),(3,FaultPoint.Refused,(true,0)),(3,FaultPoint.AfterCommit,(false,0))).traverse_ { (skip,point,expected) => for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      (failure,begun) <- failedAt(skip,point)(service.delete(f.identity,a.id))
      between <- (f.artifacts.info(f.identity,a.id).attempt.map(_.isRight),left(values)).tupled
      trees <- IO(live(f,a))
      again <- service.delete(f.identity,a.id).attempt.map(_.left.toOption.collect { case e: DomainError => e.code })
      _ <- if again.nonEmpty then service.sweep().void else IO.unit
      after <- (f.artifacts.info(f.identity,a.id).attempt.map(_.isRight),left(values),IO(live(f,a))).tupled
      _ <- IO {
        assertEquals((failure,begun),(Option[Throwable](StoreFaults.unknown),skip+1),s"unit $skip, $point")
        assertEquals((between,trees,again),(expected,true,if expected._1 then None else Some("not-found")),s"unit $skip, $point")
        assertEquals(after,(false,0,false),s"unit $skip, $point")
      }
    yield () }
  }
  inParts("a deletion of the sweeper in parts: a later unit that fails, refused or behind a lost answer, ends the pass and is not made again in place; the next pass deletes the artifact, or cleans the trees of one that went behind the lost answer") { p => import p.*
    Vector((2,FaultPoint.Refused,(true,4),1),(2,FaultPoint.AfterCommit,(true,2),1),(4,FaultPoint.Refused,(true,0),1),(4,FaultPoint.AfterCommit,(false,0),0)).traverse_ { (skip,point,expected,removed) => for
      initialized <- f.artifacts.init(f.identity,request().copy(expiresInSeconds=Some(60)))
      _ <- f.artifacts.putChunk(f.identity,initialized.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
      a <- f.artifacts.finish(f.identity,initialized.artifact.id)
      values <- granted(f.identity,a.id)
      _ <- IO { f.clock.now += 61 }
      // A pass over one stored artifact: its page, then the four units of the artifact's deletion.
      (failure,begun) <- failedAt(skip,point)(service.sweep())
      between <- (f.metadata.read(_.artifact(a.id).nonEmpty),left(values)).tupled
      trees <- IO(live(f,a))
      again <- service.sweep().attempt
      after <- (f.metadata.read(_.artifact(a.id).nonEmpty),left(values),IO(live(f,a))).tupled
      _ <- IO {
        assertEquals((failure,begun),(Option[Throwable](StoreFaults.unknown),skip+1),s"unit $skip, $point")
        assertEquals((between,trees,again),(expected,true,Right(removed)),s"unit $skip, $point")
        assertEquals(after,(false,0,false),s"unit $skip, $point")
      }
    yield () }
  }
  inParts("a patch in parts: a later unit that fails, refused or behind a lost answer, fails the patch and is not made again in place; the visibility is the earlier one until the last unit kept its work, and the patch made again completes, the password of a lost answer readable") { p => import p.*
    Vector((1,FaultPoint.Refused,(Visibility.Internal,4)),(1,FaultPoint.AfterCommit,(Visibility.Internal,2)),(2,FaultPoint.Refused,(Visibility.Internal,2)),(2,FaultPoint.AfterCommit,(Visibility.External,0))).traverse_ { (skip,point,expected) => for
      a <- uploaded(f)
      values <- granted(f.identity,a.id)
      change = service.patch(f.identity,a.id,ArtifactPatch(None,Some(Visibility.External),TtlPatch.Unchanged))
      (failure,begun) <- failedAt(skip,point)(change)
      between <- (f.artifacts.info(f.identity,a.id).map(_.visibility),left(values)).tupled
      again <- change.attempt
      after <- (f.artifacts.info(f.identity,a.id).map(_.visibility),left(values)).tupled
      password <- f.artifacts.externalPassword(f.identity,a.id)
      unlocked <- password.traverse(f.artifacts.unlock(a.id,_)).attempt
      _ <- f.artifacts.delete(f.identity,a.id)
      _ <- IO {
        assertEquals((failure,begun),(Option[Throwable](StoreFaults.unknown),skip+1),s"unit $skip, $point")
        assertEquals((between,again.isRight,after),(expected,true,(Visibility.External,0)),s"unit $skip, $point")
        assert(password.nonEmpty && unlocked.isRight,s"unit $skip, $point: the password of the patch")
      }
    yield () }
  }
  inParts("a rotation in parts: a later unit that fails, refused or behind a lost answer, ends the asking, is not made again in place, and leaves the rotation standing: its answer is the new password, a grant that is left is refused, and the rotation made again removes what is left") { p => import p.*
    // Five grants, two a call: the rotation's unit removes two, the next unit two, the last one.
    Vector((1,FaultPoint.Refused,3),(1,FaultPoint.AfterCommit,1),(2,FaultPoint.Refused,1),(2,FaultPoint.AfterCommit,0)).traverse_ { (skip,point,stored) => for
      a <- uploaded(f,Visibility.External)
      old <- f.artifacts.externalPassword(f.identity,a.id).map(_.get)
      values <- (1 to 5).toVector.traverse(_ => f.artifacts.unlock(a.id,old).map(_._1))
      rotated <- Deferred[IO,String]
      (failure,begun) <- failedAt(skip,point)(service.rotate(f.identity,a.id).flatMap(rotated.complete))
      password <- rotated.tryGet
      between <- left(values)
      refused <- values.traverse(presented(a.id,_)).map(_.distinct)
      _ <- fails("password-invalid",f.artifacts.unlock(a.id,old))
      current <- f.artifacts.externalPassword(f.identity,a.id)
      again <- service.rotate(f.identity,a.id).attempt
      after <- left(values)
      _ <- f.artifacts.delete(f.identity,a.id)
      _ <- IO {
        assertEquals((failure,begun),(Option.empty[Throwable],skip+1),s"unit $skip, $point")
        assertEquals((password.nonEmpty,password == current,between,refused,again.isRight,after),(true,true,stored,Vector("password-required"),true,0),s"unit $skip, $point")
      }
    yield () }
  }
  chooseMemory.foreach { memory => test("a later part of a rotation that fails: a failure of the store is discarded with one line that says the operation and the failure's code, and the rotation's answer is its new password; anything else is raised, the rotation standing") {
    memory(twoACall).use { f => Gate.single.flatMap { gate =>
      val faults = new StoreFaults
      val lines = new java.util.concurrent.ConcurrentLinkedQueue[String]
      val service = TestArtifacts(faults.metadata(f.metadata),f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults,
        manure.plugins.StorageWiring.laterParts(line => { lines.add(line); () }))
      val written: IO[Vector[String]] = IO { val out = lines.toArray(Array.empty[String]).toVector; lines.clear(); out }
      /** A rotation of an external artifact with five grants whose second unit fails with `cause`: its answer, the
        * password the store holds after it, the one before it, and the lines. */
      def rotated(cause: Throwable): IO[(Either[Throwable,String],Option[String],String,Vector[String])] = for
        a <- uploaded(f,Visibility.External)
        old <- f.artifacts.externalPassword(f.identity,a.id).map(_.get)
        _ <- (1 to 5).toVector.traverse_(_ => f.artifacts.unlock(a.id,old))
        _ <- written *> faults.fail("metadata",cause,FaultPoint.Refused,1)
        answer <- service.rotate(f.identity,a.id).attempt
        current <- f.artifacts.externalPassword(f.identity,a.id)
        said <- written
      yield (answer,current,old,said)
      val defect = new IllegalStateException("a defect in a later part")
      for
        _ <- StoreFaults.classes.traverse_ { cause => rotated(cause).map { (answer,current,old,said) =>
          assertEquals((answer.toOption,said),(current,Vector(s"manure warning operation=rotation later-part=failed code=${cause.failureClass.code}")),cause.getMessage)
          assert(current.exists(_ != old) && !said.exists(line => current.exists(line.contains) || line.contains(old)),cause.getMessage)
        }}
        (answer,current,old,said) <- rotated(defect)
        _ <- IO { assertEquals((answer.left.toOption,said),(Option[Throwable](defect),Vector.empty[String])); assert(current.exists(_ != old),"the rotation stands") }
      yield ()
    }}.unsafeRunSync()
  }}
  test("a pass of the grants' sweep keeps the cutoff of its first unit: grants that become due while a pass removes in parts are not that pass's, which ends, and are the next pass's; a store that removes everything reads the clock in its one unit, as before") {
    wholeAndParts { p => import p.*; for
      a <- uploaded(f)
      early <- granted(f.identity,a.id)
      _ <- IO { f.clock.now += 10 }
      late <- granted(f.identity,a.id)
      // The early grants and the late one-time grants are due; the late content grants are due ten seconds on.
      _ <- IO { f.clock.now += f.config.limits.grantTtl-9 }
      _ <- calls.afterNextUnitThatCalls("sweepGrants")(IO { f.clock.now += 20 })
      (_,first) <- counted("sweepGrants")(service.sweep())
      between <- (left(early),left(late),left(late.drop(3))).tupled
      (_,second) <- counted("sweepGrants")(service.sweep())
      after <- left(early ++ late)
    yield (first,between,second,after) }(
      whole => assertEquals(whole,(1,(0,3,3),1,0)),
      // Nine due, two a call: five units; the three that became due after the first unit wait for the next pass.
      parts => assertEquals(parts,(5,(0,3,3),2,0)))
  }
  /** Two ready artifacts on one page, the first expired and the second expiring a second later, with the clock moved
    * past the second's expiry after the page was read: which of the two the pass left stored and what it says it
    * removed, what a reader of the second is answered then (its information, its file), what the next pass
    * removes, and whether the second is stored after it. */
  private def crossed(f: Setup): IO[((Boolean,Boolean),Int,(String,String),Int,Boolean)] = Semaphore[IO](1L).flatMap { gate =>
    val calls = new StoreCalls(f.metadata)
    val service = TestArtifacts(calls.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
    def ready(seconds: Int): IO[Artifact] = for
      initialized <- f.artifacts.init(f.identity,request().copy(expiresInSeconds=Some(seconds)))
      _ <- f.artifacts.putChunk(f.identity,initialized.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes))
      a <- f.artifacts.finish(f.identity,initialized.artifact.id)
    yield a
    def answered[A](work: IO[A]): IO[String] = work.attempt.map(_.fold({ case e: DomainError => e.code; case e => throw e },_ => "served"))
    for
      first <- ready(60)
      second <- ready(62)
      _ <- IO { f.clock.now += 61 }
      _ <- calls.afterNextRead(IO { f.clock.now += 2 })
      removed <- service.sweep()
      stored <- (f.metadata.read(_.artifact(first.id).nonEmpty),f.metadata.read(_.artifact(second.id).nonEmpty)).tupled
      reader <- (answered(f.artifacts.info(f.identity,second.id)),answered(f.artifacts.openContent(second.id,"資料/file.txt",None,None,Some(f.identity)).use(_ => IO.unit))).tupled
      next <- service.sweep()
      after <- f.metadata.read(_.artifact(second.id).nonEmpty)
    yield (stored,removed,reader,next,after)
  }
  test("an expiry that passes during a pass, after its page was read: a store that answers every id deletes the artifact in that pass, a store that answers only what may be due leaves it to the next pass, which deletes it; it is refused to every reader from its expiry on either way") {
    // The leg's store answers every id, and the artifact's unit judges by the clock as it is then: as at the base.
    assertEquals(resource.use(crossed).unsafeRunSync(),((false,false),2,("not-found","not-found"),0,false))
    chooseMemory.foreach { memory =>
      assertEquals(memory(MemoryChoices(dueOnly=true,part=None)).use(crossed).unsafeRunSync(),((false,true),1,("expired","not-found"),1,false))
    }
  }
  test("a finish that finds the artifact publishing and whose recovery the store fails fails with the store's failure, whatever the class, and leaves the artifact publishing; a later finish completes it and answers the conflict") { run { f => failing(f).flatMap { (faults,service) =>
    StoreFaults.classes.traverse_ { cause => for
      a <- staged(f)
      // The unit that marks it ready is refused: publishing, with its tree published.
      _ <- faults.fail("metadata",cause,FaultPoint.Refused,2)
      _ <- raises(cause,service.finish(f.identity,a.id))
      // The recovering finish: its lookup, then the recovery's unit, which the store fails as well. The finish fails
      // with what the store raised, and not with a conflict (owner decision Q354).
      _ <- faults.fail("metadata",cause,FaultPoint.Refused,1)
      _ <- raises(cause,service.finish(f.identity,a.id))
      left <- stored(f,a.id)
      _ <- fails("state-conflict",service.finish(f.identity,a.id))
      done <- service.finish(f.identity,a.id)
      _ <- IO(assertEquals((left,done.state),(Option(UploadState.Publishing),UploadState.Ready),cause.getMessage))
    yield () }
  }}}

  // ---- The three answers of a finish that finds its artifact publishing (slice M-R1, owner decision Q354). ----

  /** An upload with all its bytes that a publication marked `publishing` and left there: its tree is still staged. */
  private def leftPublishing(f: Setup): IO[Artifact] = for
    a <- staged(f)
    publishing = a.copy(state=UploadState.Publishing)
    _ <- f.metadata.transaction(_.put(publishing))
  yield publishing
  /** The payloads of the fixture, failing the next publication of a staged tree with `error` when a case says so. */
  private final class FailingPublication(underlying: Payloads) extends Payloads:
    @volatile var next = Option.empty[Throwable]
    export underlying.{publish as _,*}
    def publish(a: Artifact,fault: String => Unit): Unit = next match
      case Some(error) => next = None; throw error
      case None => underlying.publish(a,fault)
  test("a finish that finds the artifact publishing answers by what became of its recovery: the conflict when the recovery succeeded, and when it failed with a file error, a refusal that is neither the store's nor its admission's or a defect; the store's failure when the recovery failed with one, also behind a lost answer, and the admission's refusal when the admission refused the recovery's unit; the finish made again completes the artifact") { run { f => Semaphore[IO](1L).flatMap { gate =>
    val faults = new StoreFaults
    val payloads = new FailingPublication(f.payloads)
    val service = TestArtifacts(faults.metadata(f.metadata),payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
    /** The recovering finish, and the state it left: the recovery publishes the staged tree and then marks it ready. */
    def recovering(a: Artifact): IO[(Either[Throwable,Artifact],Option[UploadState],Boolean)] = for
      answer <- service.finish(f.identity,a.id).attempt
      state <- stored(f,a.id)
    yield (answer,state,live(f,a))
    def conflict(answer: Either[Throwable,Artifact]): Boolean = answer.left.exists { case e: DomainError => e.code == "state-conflict"; case _ => false }
    for
      // The recovery succeeded: the conflict is real. This finish completed another publication's work.
      succeeded <- leftPublishing(f).flatMap(recovering)
      _ <- IO { assert(conflict(succeeded._1),succeeded._1.toString); assertEquals((succeeded._2,succeeded._3),(Option(UploadState.Ready),true)) }
      // The recovery failed, and not for the store's sake: the conflict, as it always was, and the artifact is left.
      others = Vector[(String,Throwable)]("a file error" -> new java.io.IOException("the tree cannot be published"),
        "a refusal that is not the store's" -> DomainError("unavailable"),"a defect" -> new IllegalStateException("a defect"),
        "a refusal of the runtime that is no admission's" -> ponygirls.runtime.RuntimeFailure("credential-file"))
      _ <- others.traverse_ { (name,error) => for
        a <- leftPublishing(f)
        _ <- IO { payloads.next = Some(error) }
        failed <- recovering(a)
        again <- recovering(a)
        done <- service.finish(f.identity,a.id)
        _ <- IO {
          assert(conflict(failed._1),s"$name: ${failed._1}")
          assertEquals((failed._2,failed._3),(Option(UploadState.Publishing),false),name)
          assert(conflict(again._1),s"$name, the finish made again: ${again._1}")
          assertEquals((again._2,done.state),(Option(UploadState.Ready),UploadState.Ready),name)
        }
      yield () }
      // The store refused the recovery's unit, or its admission did before the unit began (owner decision Q373):
      // the failure, as it was raised. Nothing of the unit exists.
      admission = Vector("admission-full","admission-timeout","runtime-closed").map(code => ponygirls.runtime.RuntimeFailure(code))
      _ <- (StoreFaults.classes ++ admission).traverse_ { cause => for
        a <- leftPublishing(f)
        _ <- faults.fail("metadata",cause,FaultPoint.Refused,1)
        refused <- recovering(a)
        again <- recovering(a)
        done <- service.finish(f.identity,a.id)
        _ <- IO {
          assertEquals((refused._1.left.toOption,refused._2,refused._3),(Option[Throwable](cause),Option(UploadState.Publishing),true),cause.getMessage)
          assert(conflict(again._1),s"${cause.getMessage}, the finish made again: ${again._1}")
          assertEquals((again._2,done.state),(Option(UploadState.Ready),UploadState.Ready),cause.getMessage)
        }
      yield () }
      // The recovery's unit kept its work and the store's answer was lost: the same failure, and the artifact is
      // ready, as the unit left it. The finish made again answers it.
      a <- leftPublishing(f)
      _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,1)
      lost <- recovering(a)
      done <- service.finish(f.identity,a.id)
      _ <- IO {
        assertEquals((lost._1.left.toOption,lost._2,lost._3),(Option[Throwable](StoreFaults.unknown),Option(UploadState.Ready),true))
        assertEquals(done.state,UploadState.Ready)
      }
    yield ()
  }}}
  test("a recovering finish has the wiring's word on what a failure of the store is: it fails with a failure of the type the wiring names for its store as with one of the four classes, and answers the conflict for the same failure where no wiring named it") { run { f => Gate.single.flatMap { gate =>
    val faults = new StoreFaults
    val own = new ponygirls.runtime.JdbcFailure("database-unavailable",Some("08006"))
    val wired = TestArtifacts(faults.metadata(f.metadata),f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults,manure.plugins.StorageWiring.laterParts(_ => ()))
    val unwired = TestArtifacts(faults.metadata(f.metadata),f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults,LaterParts.classified)
    for
      a <- leftPublishing(f)
      _ <- faults.fail("metadata",own,FaultPoint.Refused,1)
      _ <- raises(own,wired.finish(f.identity,a.id))
      between <- stored(f,a.id)
      _ <- faults.fail("metadata",own,FaultPoint.Refused,1)
      _ <- fails("state-conflict",unwired.finish(f.identity,a.id))
      after <- stored(f,a.id)
      _ <- fails("state-conflict",wired.finish(f.identity,a.id))
      done <- wired.finish(f.identity,a.id)
      _ <- IO(assertEquals((between,after,done.state),(Option(UploadState.Publishing),Option(UploadState.Publishing),UploadState.Ready)))
    yield ()
  }}}
  test("the limits against a store's bound on what one unit of work changes: the defaults fit the bound of the design, and a limit that lets one artifact's receipts, one artifact's grants or one manifest pass it is refused config") {
    val limits = Limits()
    limits.within(UnitBound.Engine)
    assertEquals(UnitBound.Engine,UnitBound(400000L,100000,16*1024*1024))
    assertEquals(limits.receiptsPerArtifact,2048L+10000L)
    def refused(changed: Limits): Option[String] = scala.util.Try(changed.within(UnitBound.Engine)).failed.toOption.collect { case e: DomainError => e.code }
    // The receipts of one artifact: its chunks and one for each file.
    val chunks = limits.copy(chunkBytes=262144,maxArtifactBytes=262144L*390000)
    assertEquals((chunks.receiptsPerArtifact,refused(chunks)),(400000L,None))
    assertEquals(refused(chunks.copy(maxFilesPerArtifact=10001)),Some("config"))
    assertEquals(refused(limits.copy(maxFilesPerArtifact=400000)),Some("config"))
    assertEquals((refused(limits.copy(maxGrantsPerArtifact=100000)),refused(limits.copy(maxGrantsPerArtifact=100001))),(None,Some("config")))
    assertEquals((refused(limits.copy(maxRequestBodyBytes=16777216)),refused(limits.copy(maxRequestBodyBytes=16777217))),(None,Some("config")))
  }

/** Every existing metadata leg keeps its no-follow filesystem payloads and physical observations. */
abstract class ArtifactsContract(leg: StoreLeg) extends PortableArtifactsContract[BackendFixture](
  leg.resource,Option.when(leg.memory)(BackendFixture.memory)):
  protected def publishWindows: List[String] = List("after_tree_fsync","after_rename","fsync_live_dir","fsync_data_dir")
  protected def live(f: BackendFixture,a: Artifact): Boolean = Files.isDirectory(f.rootPath.resolve("live").resolve(a.id))
  protected def anyPayload(f: BackendFixture,a: Artifact): Boolean =
    Vector("staging/"+a.id,"staging/"+a.id+".json","live/"+a.id).exists(name => Files.exists(f.rootPath.resolve(name)))
  protected def plantOrphan(f: BackendFixture,a: Artifact): Unit =
    Files.createDirectory(f.rootPath.resolve("live").resolve(a.id))
  private def stagedFile(f: BackendFixture,a: Artifact) = f.rootPath.resolve("staging/" + a.id + "/tree/資料/file.txt")
  protected def corrupt(f: BackendFixture,a: Artifact,data: Array[Byte]): Unit =
    Files.write(stagedFile(f,a),data)
  protected def assertStaged(f: BackendFixture,a: Artifact): Unit =
    assertEquals(Files.readAllBytes(stagedFile(f,a)).toVector,bytes.toVector)
  protected def emptyTopology(f: BackendFixture,a: Artifact): (Boolean,Long) =
    (Files.isDirectory(f.rootPath.resolve("live/"+a.id+"/empty/deep")),Files.size(f.rootPath.resolve("live/"+a.id+"/zero")))

  test("symlink payload parent/leaf cannot redirect writes, hashes, serving or deletion") { run { f => for
    a <- f.artifacts.init(f.identity,request())
    outside <- IO.blocking(Files.createTempDirectory(f.rootPath.getParent,"outside-"))
    sentinel <- IO.blocking(Files.writeString(outside.resolve("sentinel"),"untouched"))
    parent = f.rootPath.resolve("staging/" + a.artifact.id + "/tree/資料")
    _ <- IO.blocking { Files.delete(parent); Files.createSymbolicLink(parent,outside) }
    result <- f.artifacts.putChunk(f.identity,a.artifact.id,"資料/file.txt",0,bytes,SecretCodec.sha256(bytes)).attempt
    _ <- IO { assert(result.isLeft); assertEquals(Files.readString(sentinel),"untouched"); assert(!Files.exists(outside.resolve("file.txt"))) }
    _ <- f.artifacts.delete(f.identity,a.artifact.id)
    _ <- IO(assertEquals(Files.readString(sentinel),"untouched"))
  yield () }}

final class ArtifactsMemorySuite extends ArtifactsContract(MemoryLeg)
final class ArtifactsPostgresSuite extends ArtifactsContract(PostgresLeg)
