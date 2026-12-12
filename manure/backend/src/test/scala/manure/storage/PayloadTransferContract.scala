package manure.storage

import cats.effect.{ExitCode,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Path
import manure.*
import manure.plugins.RuntimeServices
import manure.storage.clickhouse.StoreCollection
import manure.storage.postgres.{PostgresPayloadSession,PostgresPayloads,PostgresTransfer}
import ponygirls.retrieval.RetrievalUnit
import ponygirls.runtime.{JdbcDatabase,JdbcFailure}
import ponygirls.storage.{Files as PayloadFiles,StorageFailure,StorageFailureClass}

private[manure] abstract class PayloadTransferContract extends munit.FunSuite:
  protected final case class ProjectionBoundary(entries: Int, path: Int => String, extra: ManifestEntry, limit: PayloadLimit)
  protected final case class Target(settings: StoreConfig,open: Config => Resource[IO,PayloadStoreImport],
    head: IO[Option[Long]],payloadTable: IO[Boolean],corrupt: String => IO[Unit],settingsFile: (Config,String) => IO[Path],fileCeiling: Long,projection: ProjectionBoundary)
  protected def target: Resource[IO,Target]
  protected case object Interrupted extends RuntimeException("interrupted at payload transfer checkpoint")
  private val targetId = "e" * 64
  private val page = PayloadTransfer.PageBytes
  private val path = "directory/deeper/file.txt"
  private val empty = "directory/empty.txt"
  private val unwritten = "directory/deeper/unwritten.txt"
  private val bytes = Array.tabulate(2 * page + 37)(n => (n % 251).toByte)
  private val tail = Array[Byte](1,2,3,4,5)
  private val tailAt = 2L * page + 19
  private val small = Exact.utf8("unchanged receipts and metadata")

  protected def check(name: String)(run: (Config,String,Target) => IO[Unit]): Unit =
    TransferPostgresFixture.sources.foreach { (shape,source) =>
      test(s"$name [$shape]") { (source,target).tupled.use { case ((config,token,_),to) => run(config,token,to) }.unsafeToFuture() }
    }
  protected def stored(config: Config): Config =
    config.copy(files=PayloadFiles.InStore,payloadDirectory=None,nativeMode="linked",posixLibrary=None)
  protected def transfer(source: Config,to: Target,limits: Limits)(at: TransferStep => IO[Unit]): IO[Unit] =
    (JdbcDatabase.resource(source.database),to.open(source.copy(store=to.settings,limits=limits))).tupled.use { (db,out) =>
      new StorePayloadMigration(new PostgresTransfer(db,source),out,targetId,at).run
    }
  private def quiet(source: Config,to: Target): IO[Unit] = transfer(source,to,source.limits)(_ => IO.unit)
  protected def sql[A](source: Config)(f: java.sql.Connection => A): IO[A] = JdbcDatabase.resource(source.database).use(_.transaction(f))
  protected def failure(result: Either[Throwable,?]): (String,String) = result match
    case Left(error) => Main.failureLine(error) match
      case (f: TransferFailure,_) => (f.code,f.detail)
      case (DomainError(code,_),_) => (code,code)
      case (other,_) => throw other
    case Right(_) => fail("expected a transfer refusal")
  private def pending(target: Config): IO[Unit] = for
    served <- Main.resources(target).use(_ => IO.unit).attempt
    migrated <- Main.buildResources(target,false,None,SearchEmbedding.Watch.production,_ => IO.unit).use(_ => IO.unit).attempt
    collected <- StoreCollection.command(target).attempt
    _ <- IO {
      assertEquals(failure(served)._1,"store-importing")
      assertEquals(failure(migrated)._1,"store-importing")
      val collectionFailure = collected.swap.toOption.map(error => Main.failureLine(error)._2)
      assert(collectionFailure.exists(_.contains("code=config")))
      target.store match
        case _: StoreConfig.ClickHouse => assert(collectionFailure.exists(_.contains("this store has an unfinished import")))
        case _ => () // MongoDB has no collect-store command; serving owns its payload cleanup.
    }
  yield ()
  protected def start(service: RuntimeServices,identity: Identity,name: String,files: Vector[ManifestEntry]): IO[Artifact] =
    service.artifacts.init(identity,InitUpload(name,ArtifactKind.Directory,Visibility.Public,files,None,Vector.empty,None,None)).map(_.artifact)
  private def write(service: RuntimeServices,id: Identity,a: Artifact,p: String,offset: Int,data: Array[Byte]): IO[Long] =
    service.artifacts.putChunk(id,a.id,p,offset.toLong,data,SecretCodec.sha256(data))
  private def manifest(p: String,data: Array[Byte]): ManifestEntry = ManifestEntry(p,false,data.length,SecretCodec.sha256(data))
  protected def bearer(service: RuntimeServices,token: String): IO[Identity] = service.accounts.bearer(token).map(_.get)

  check("payload and metadata resume a lost page answer, then the upload continues") { (base,token,to) =>
    val source = stored(base)
    val target = source.copy(store=to.settings)
    val files = Vector(ManifestEntry("directory",true),manifest(path,bytes),manifest(empty,Array.emptyByteArray))
    val later = Vector(manifest(path,bytes),manifest(unwritten,small))
    for
      seed <- Main.resources(source).use { service => for
        identity <- bearer(service,token)
        ready <- start(service,identity,"ready",files)
        _ <- bytes.grouped(page).zipWithIndex.toVector.traverse_((part,n) => write(service,identity,ready,path,n*page,part))
        _ <- service.artifacts.finish(identity,ready.id)
        uploading <- start(service,identity,"uploading",later)
        _ <- write(service,identity,uploading,path,0,bytes.take(page))
        before <- service.artifacts.openContent(ready.id,path,None,None,None).use((_,f) => IO.blocking(f.read(0,bytes.length)))
      yield (ready,uploading,before) }
      (ready,uploading,before) = seed
      _ <- { val session = new PostgresPayloadSession(source)
        session.lease.use(_ => IO.blocking(new PostgresPayloads(session,source.limits).write(uploading,path,tailAt,tail))) }
      interrupted <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Retired)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(interrupted,Left(Interrupted)))
      table <- to.payloadTable
      _ <- IO(assert(!table,"payload table appeared before retired-source preparation"))
      _ <- pending(target)
      unknown <- to.open(target).use { out => transfer(source,to,source.limits) { step =>
        if step != TransferStep.PayloadPage then IO.unit
        else out.state.flatMap {
          case ImportState.Present(mark) => out.payloadProgress(mark).flatMap { p =>
            IO.raiseWhen(p.path.contains(path) && p.offset == page)(StorageFailure(StorageFailureClass.OutcomeUnknown,None))
          }
          case _ => IO.raiseError(new AssertionError("payload page has no reservation"))
        }
      }}.attempt
      _ <- IO(assert(unknown.left.toOption.flatMap(StorageFailure.classOf).contains(StorageFailureClass.OutcomeUnknown)))
      _ <- pending(target)
      copied <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.PayloadsCopied)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(copied,Left(Interrupted)))
      _ <- to.open(target).use(_.exporting { result =>
        val view = result.asInstanceOf[PayloadExportView]
        for
          emptyMetadata <- view.page(TransferKind.Artifacts,None)
          tree <- view.tree(uploading)
          file <- tree.entry(path)
          untouched <- tree.entry(unwritten)
          hole <- tree.read(file,page,32)
          partial <- tree.read(file,tailAt,tail.length)
          _ <- IO {
            assertEquals(emptyMetadata.rows,Vector.empty)
            assertEquals(file.size,Some(tailAt+tail.length))
            assertEquals(untouched.size,None)
            assert(hole.forall(_ == 0))
            assertEquals(partial.toVector,tail.toVector)
          }
        yield ()
      })
      _ <- pending(target)
      verified <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Verified)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(verified,Left(Interrupted)))
      _ <- pending(target)
      _ <- Vector("payload_versions","payload_entries","payload_pieces","payload_orphan_scan").traverse_ { name =>
        sql(source)(c => Jdbc.exec(c,s"DELETE FROM manure.$name WHERE false")).attempt.flatMap(r => IO {
          assert(r.left.toOption.exists { case e: JdbcFailure => e.sqlState.contains("PGM01"); case _ => false })
        })
      }
      _ <- quiet(source,to)
      head <- to.head
      _ <- transfer(source,to,source.limits)(_ => IO(fail("completed rerun reached a checkpoint")))
      after <- to.head
      _ <- IO(assertEquals(head,after))
      _ <- target.store match
        case _: StoreConfig.ClickHouse => StoreCollection.command(target).flatMap { report =>
          IO(assert(report.stageFloor > 0 && !report.guardLost,report.line))
        }
        case _ => IO.unit
      _ <- Main.resources(target).use { service => for
        whole <- service.artifacts.openContent(ready.id,path,None,None,None).use((_,f) => IO.blocking(f.read(0,bytes.length)))
        range <- service.artifacts.openContent(ready.id,path,None,None,None).use((_,f) => IO.blocking(f.read(page-11,34)))
        zero <- service.artifacts.openContent(ready.id,empty,None,None,None).use((_,f) => IO.blocking(f.size()))
        _ <- IO {
          assert(java.util.Arrays.equals(whole,before))
          assertEquals(range.toVector,bytes.slice(page-11,page+23).toVector)
          assertEquals(zero,0L)
        }
        identity <- bearer(service,token)
        stage <- service.artifacts.status(identity,uploading.id)
        _ <- IO(assertEquals(stage.files.find(_.path == path).map(_.receivedBytes),Some(page.toLong)))
        _ <- bytes.grouped(page).zipWithIndex.drop(1).toVector.traverse_((part,n) => write(service,identity,uploading,path,n*page,part))
        _ <- write(service,identity,uploading,unwritten,0,small)
        published <- service.artifacts.finish(identity,uploading.id)
        _ <- IO(assertEquals(published.state,UploadState.Ready))
      yield () }
    yield ()
  }

  check("the source writer is excluded, and pre-retirement interruptions leave an active source") { (base,_,to) =>
    val source = stored(base)
    for
      inUse <- Main.resources(source).use(_ => quiet(source,to)).attempt
      _ <- IO(assertEquals(failure(inUse)._1,"payload-store-locked"))
      stopped <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(stopped,Left(Interrupted)))
      empty <- to.head
      _ <- IO(assertEquals(empty,None))
      _ <- sql(source)(PostgresTransfer.requireActive)
      _ <- Main.resources(source).use(_ => IO.unit)
      reserved <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Began)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(reserved,Left(Interrupted)))
      table <- to.payloadTable
      _ <- IO(assert(!table,"payload table appeared before retired-source preparation"))
      _ <- pending(source.copy(store=to.settings))
      _ <- sql(source)(PostgresTransfer.requireActive)
      _ <- quiet(source,to)
      prepared <- to.payloadTable
      _ <- IO(assert(prepared,"resumption did not prepare the payload table"))
    yield ()
  }

  check("Publishing or a mismatched live tree refuses before reservation") { (base,token,to) =>
    val source = stored(base)
    for
      a <- Main.resources(source).use(s => bearer(s,token).flatMap(start(s,_,"publishing",Vector(manifest(path,small)))))
      _ <- sql(source)(c => Jdbc.exec(c,"UPDATE manure.artifacts SET state=? WHERE id=?",Exact.utf8("publishing"),Exact.utf8(a.id)))
      publishing <- quiet(source,to).attempt
      _ <- IO(assertEquals(failure(publishing)._1,"transfer-payload-state"))
      _ <- sql(source) { c =>
        Jdbc.exec(c,"UPDATE manure.artifacts SET state=? WHERE id=?",Exact.utf8("uploading"),Exact.utf8(a.id))
        Jdbc.exec(c,"UPDATE manure.payload_versions SET state=1 WHERE artifact=?",a.id)
      }
      wrongTree <- quiet(source,to).attempt
      _ <- IO(assertEquals(failure(wrongTree)._1,"transfer-payload-state"))
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("a filesystem source cannot be disguised as store-backed") { (base,_,to) =>
    val source = stored(base)
    for
      _ <- Main.resources(base).use(_ => IO.unit)
      mixed <- quiet(source,to).attempt
      _ <- IO(assertEquals(failure(mixed)._1,"payload-placement-conflict"))
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("serving the empty target after a pre-reservation interruption makes it occupied") { (base,_,to) =>
    val source = stored(base)
    for
      _ <- Main.resources(source).use(_ => IO.unit)
      stopped <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(stopped,Left(Interrupted)))
      empty <- to.head
      _ <- IO(assertEquals(empty,None))
      _ <- Main.resources(source.copy(store=to.settings)).use(_ => IO.unit)
      head <- to.head
      occupied <- quiet(source,to).attempt
      _ <- IO(assertEquals(failure(occupied)._1,"target-occupied"))
      after <- to.head
      _ <- IO(assertEquals(after,head))
      _ <- sql(source)(PostgresTransfer.requireActive)
      _ <- Main.resources(source).use(_ => IO.unit)
    yield ()
  }

  check("a competing filesystem startup does not inherit a staged payload table") { (base,_,to) =>
    val source = stored(base)
    val filesystem = base.copy(store=to.settings)
    for
      _ <- Main.resources(source).use(_ => IO.unit)
      started <- Ref.of[IO,Option[Long]](None)
      raced <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Validated)(
        Main.resources(filesystem).use(_ => IO.unit) *> to.head.flatMap(started.set))).attempt
      before <- started.get
      after <- to.head
      table <- to.payloadTable
      _ <- IO {
        assertEquals(failure(raced)._1,"payload-placement-conflict")
        assert(before.nonEmpty)
        assertEquals(after,before)
        assert(!table,"the refused reservation changed the filesystem target's physical schema")
      }
      _ <- filesystem.store match
        case _: StoreConfig.ClickHouse => StoreCollection.command(filesystem).void
        case _ => StoreCollection.command(filesystem).attempt.flatMap(r => IO(assert(r.left.toOption.exists(error => Main.failureLine(error)._2.contains("code=config")))))
      _ <- sql(source)(PostgresTransfer.requireActive)
    yield ()
  }

  check("an imported empty Ready directory can be deleted and the target restarted") { (base,token,to) =>
    val source = stored(base)
    val target = source.copy(store=to.settings)
    for
      ready <- Main.resources(source).use { service => for
        identity <- bearer(service,token)
        a <- start(service,identity,"empty directory",Vector.empty)
        ready <- service.artifacts.finish(identity,a.id)
      yield ready }
      _ <- quiet(source,to)
      _ <- Main.resources(target).use { service => for
        identity <- bearer(service,token)
        present <- service.artifacts.info(identity,ready.id)
        _ <- IO(assertEquals(present.state,UploadState.Ready))
        _ <- service.artifacts.delete(identity,ready.id)
      yield () }
      _ <- Main.resources(target).use { service =>
        bearer(service,token).flatMap(id => service.artifacts.info(id,ready.id)).attempt.flatMap(r => IO(assertEquals(failure(r)._1,"not-found")))
      }
    yield ()
  }

  check("admission counts oversize artifacts and checks the actual unreceipted length") { (base,token,to) =>
    val source = stored(base)
    val physicalLimit = to.fileCeiling
    val entries = Vector(manifest(path,small),manifest(empty,Array.emptyByteArray))
    def at(limits: Limits): IO[Unit] = transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted)))
      .attempt.flatMap(r => IO(assertEquals(r,Left(Interrupted))))
    def over(limits: Limits,name: String,maximum: Long,unit: String,count: Long): IO[Unit] =
      transfer(source,to,limits)(_ => IO(fail("oversize source passed admission"))).attempt.flatMap { result =>
        IO(assertEquals(failure(result),("transfer-payload-limit",s"$name: $count affected artifact(s), limit $maximum $unit")))
      }
    for
      records <- Main.resources(source).use { service => for
        identity <- bearer(service,token)
        a <- start(service,identity,"first",entries)
        b <- start(service,identity,"second",entries)
      yield (a,b) }
      (a,b) = records
      normal = source.limits.copy(maxFileBytes=small.length,maxArtifactBytes=small.length,maxFilesPerArtifact=2,
        maxRequestBodyBytes=Exact.utf8(a.manifestJson).length,maxSessionsPerUser=2,maxSessionsGlobal=2,storageQuotaBytes=2L*small.length)
      _ <- at(normal)
      _ <- over(normal.copy(maxFileBytes=small.length-1),"file size",small.length-1,"bytes",2)
      _ <- over(normal.copy(maxArtifactBytes=small.length-1),"artifact size",small.length-1,"bytes",2)
      _ <- over(normal.copy(maxFilesPerArtifact=1),"manifest entries",1,"entries",2)
      _ <- over(normal.copy(maxRequestBodyBytes=normal.maxRequestBodyBytes-1),"manifest size",normal.maxRequestBodyBytes-1,"bytes",2)
      _ <- over(normal.copy(maxSessionsPerUser=1),"unfinished uploads per user",1,"uploads",2)
      _ <- over(normal.copy(maxSessionsGlobal=1),"unfinished uploads",1,"uploads",2)
      _ <- over(normal.copy(storageQuotaBytes=normal.storageQuotaBytes-1),"storage quota",normal.storageQuotaBytes-1,"bytes",2)
      _ <- sql(source) { c =>
        val large = Manifest.encode(Vector(ManifestEntry(path,false,physicalLimit,SecretCodec.sha256(small))))
        Jdbc.exec(c,"UPDATE manure.artifacts SET manifest_json=?,total_bytes=?,reserved_bytes=?,file_count=1 WHERE id=?",
          Exact.utf8(large),physicalLimit,physicalLimit,Exact.utf8(a.id))
        Jdbc.exec(c,"DELETE FROM manure.payload_entries e USING manure.payload_versions v WHERE e.version=v.version AND v.artifact=? AND e.path=?",
          a.id,Exact.utf8(empty))
        Jdbc.exec(c,"UPDATE manure.payload_entries e SET size=? FROM manure.payload_versions v WHERE e.version=v.version AND v.artifact=? AND e.path=?",
          physicalLimit,a.id,Exact.utf8(path))
      }
      _ <- at(source.limits)
      _ <- sql(source)(c => Jdbc.exec(c,"UPDATE manure.payload_entries e SET size=? FROM manure.payload_versions v WHERE e.version=v.version AND v.artifact=? AND e.path=?",
        physicalLimit+1,b.id,Exact.utf8(path)))
      _ <- over(source.limits,"file size",physicalLimit,"bytes",1)
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("the receipt budget accounts for every slot through finish") { (base,token,to) =>
    val source = stored(base)
    val limits = source.limits.copy(maxFilesPerArtifact=1,maxArtifactBytes=small.length)
    for
      a <- Main.resources(source).use { service => for
        identity <- bearer(service,token)
        a <- start(service,identity,"receipt budget",Vector(manifest(path,small)))
        _ <- write(service,identity,a,path,0,small)
      yield a }
      at <- transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      // An acknowledged slot off the target grid cannot take the place of one of the slots needed to finish.
      _ <- sql(source)(c => Jdbc.exec(c,"""INSERT INTO manure.receipts(artifact_id,path,"offset",length,sha256) VALUES (?,?,?,?,?)""",
        Exact.utf8(a.id),Exact.utf8(path),1L,1L,Exact.utf8(SecretCodec.sha256(small.take(1)))))
      over <- transfer(source,to,limits)(_ => IO(fail("too many receipts passed admission"))).attempt
      _ <- IO(assertEquals(failure(over),("transfer-payload-limit","receipt count: 1 affected artifact(s), limit 1 receipts")))
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("overlength receipts count distinct artifacts; shorter off-grid receipts still refuse") { (base,token,to) =>
    val source = stored(base)
    val payload = bytes.take(2*page)
    val chunk = payload.take(page)
    val smaller = page / 4
    for
      _ <- Main.resources(source).use { service => bearer(service,token).flatMap { identity =>
        Vector("first","second").traverse_ { name => for
          a <- start(service,identity,name,Vector(manifest(path,payload)))
          _ <- write(service,identity,a,path,0,chunk)
        yield () }
      }}
      tooLong <- transfer(source,to,source.limits.copy(chunkBytes=smaller))(_ => IO(fail("overlength receipt passed admission"))).attempt
      _ <- IO(assertEquals(failure(tooLong),("transfer-payload-limit",s"receipt length: 2 affected artifact(s), limit $smaller bytes")))
      offGrid <- transfer(source,to,source.limits.copy(chunkBytes=2*page))(_ => IO(fail("incompatible chunk grid passed admission"))).attempt
      _ <- IO(assertEquals(failure(offGrid)._1,"transfer-upload-chunk-size"))
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("grant admission combines counts across grant-hash pages without double counting artifacts") { (base,token,to) =>
    val source = stored(base)
    val limit = 1024
    val limits = source.limits.copy(maxGrantsPerArtifact=limit)
    def seed(c: java.sql.Connection,artifacts: Vector[Artifact],from: Int,to: Int): Unit =
      val now = SystemDomainClock.now
      artifacts.zipWithIndex.foreach { (artifact,index) =>
        Jdbc.exec(c,"""INSERT INTO manure.content_grants(grant_hash,artifact_id,expires_at,created_at,expires_at_value,created_at_value)
          SELECT convert_to(lpad(n::text,62,'0')||lpad(?::text,2,'0'),'UTF8'),?,?,?,?,? FROM generate_series(?,?) n""",
          index,Exact.utf8(artifact.id),Exact.timestamp(now+3600),Exact.timestamp(now),now+3600,now,from,to)
      }
    for
      artifacts <- Main.resources(source).use { service => bearer(service,token).flatMap { identity =>
        Vector("first","second","third").traverse(name => start(service,identity,name,Vector.empty))
      }}
      _ <- sql(source)(seed(_,artifacts,1,limit))
      at <- transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- sql(source)(seed(_,artifacts.take(2),limit+1,limit+2))
      over <- transfer(source,to,limits)(_ => IO(fail("content grant overflow passed admission"))).attempt
      _ <- IO(assertEquals(failure(over),("transfer-payload-limit",s"content grants: 2 affected artifact(s), limit $limit grants")))
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("projection admission includes the whole serving projection at its target boundary") { (base,token,to) =>
    val source = stored(base)
    val boundary = to.projection
    val limits = source.limits.copy(maxFilesPerArtifact=boundary.entries+1)
    val atLimit = Vector.tabulate(boundary.entries)(n => ManifestEntry(boundary.path(n+1),true))
    def shape(c: java.sql.Connection,a: Artifact,manifest: Vector[ManifestEntry],added: Vector[ManifestEntry]): Unit =
      Jdbc.exec(c,"UPDATE manure.artifacts SET manifest_json=?,file_count=? WHERE id=?",
        Exact.utf8(Manifest.encode(manifest)),manifest.size.toLong,Exact.utf8(a.id))
      Jdbc.exec(c,"""INSERT INTO manure.payload_entries(version,path_key,path,directory)
        SELECT v.version,sha256(p.path),p.path,true FROM manure.payload_versions v
        CROSS JOIN (SELECT convert_to(path,'UTF8') AS path FROM jsonb_to_recordset(?::jsonb) AS d(path text)) p
        WHERE v.artifact=? AND v.state=0""",Manifest.encode(added),a.id)
      Jdbc.exec(c,"UPDATE manure.payload_versions SET entries=? WHERE artifact=? AND state=0",manifest.size,a.id)
    for
      a <- Main.resources(source).use(service => bearer(service,token).flatMap(start(service,_,"projection ceiling",Vector.empty)))
      _ <- sql(source)(shape(_,a,atLimit,atLimit))
      at <- transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- sql(source)(shape(_,a,atLimit :+ boundary.extra,Vector(boundary.extra)))
      over <- transfer(source,to,limits)(_ => IO(fail("projection overflow passed admission"))).attempt
      expected = boundary.limit
      _ <- IO(assertEquals(failure(over),("transfer-payload-limit",s"${expected.name}: 1 affected artifact(s), limit ${expected.maximum} ${expected.unit}")))
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("values, edits and content grants also participate in read-only admission") { (base,token,to) =>
    val source = stored(base)
    val values = Vector(ValueEntry("x","1234"),ValueEntry("y","5"))
    val changed = EditRules.size(ValueChange(values,Vector.empty))
    val total = values.map(EditRules.size).sum
    def limit(limits: Limits,name: String,maximum: Long,unit: String): IO[Unit] =
      transfer(source,to,limits)(_ => IO(fail("limit was missed"))).attempt.flatMap(r => IO {
        assertEquals(failure(r),("transfer-payload-limit",s"$name: 1 affected artifact(s), limit $maximum $unit"))
      })
    for
      _ <- Main.resources(source).use { service => for
        identity <- bearer(service,token)
        a <- start(service,identity,"values and grants",Vector(manifest(path,small)))
        _ <- write(service,identity,a,path,0,small)
        _ <- service.artifacts.finish(identity,a.id)
        _ <- service.artifacts.setEditable(identity,a.id,true)
        _ <- service.artifacts.putValues(identity,a.id,ValueChange(values,Vector.empty))
        _ <- service.artifacts.putValues(identity,a.id,ValueChange(Vector(values.head.copy(json="4321")),Vector.empty))
        _ <- service.metadata.transaction { tx =>
          Vector("first","second").foreach { value =>
            val now = SystemDomainClock.now
            tx.putContent(ContentGrant(SecretCodec.sha256(value),a.id,now+3600,now,None,None,None,None))
          }
        }
      yield () }
      history <- sql(source)(c => Jdbc.rows(c,"SELECT history_bytes FROM manure.artifact_editing")(_.getLong(1)).head)
      _ <- IO(assert(history >= changed))
      constraints = source.limits.copy(maxValueKeys=2,maxValueBytes=4,maxValuesBytes=total.toInt,maxEdits=2,maxEditHistoryBytes=history,maxGrantsPerArtifact=2)
      at <- transfer(source,to,constraints)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- limit(constraints.copy(maxValueKeys=1),"value count",1,"keys")
      _ <- limit(constraints.copy(maxValueBytes=3),"value size",3,"bytes")
      _ <- limit(constraints.copy(maxValuesBytes=total.toInt-1),"values size",total-1,"bytes")
      _ <- limit(constraints.copy(maxEdits=1),"edit history count",1,"edits")
      _ <- limit(constraints.copy(maxEditHistoryBytes=history-1),"edit history size",history-1,"bytes")
      _ <- limit(constraints.copy(maxGrantsPerArtifact=1),"content grants",1,"grants")
      _ <- sql(source)(PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("same length, changed bytes refuses verification even with unchanged metadata and receipts") { (base,token,to) =>
    val source = stored(base)
    val target = source.copy(store=to.settings)
    for
      a <- Main.resources(source).use { s => for
        identity <- bearer(s,token)
        a <- start(s,identity,"corrupt stage",Vector(manifest(path,small)))
        _ <- write(s,identity,a,path,0,small)
      yield a }
      corrupted <- transfer(source,to,source.limits) { step =>
        IO.whenA(step == TransferStep.PayloadsCopied)(to.corrupt(a.id))
      }.attempt
      _ <- IO(assertEquals(failure(corrupted)._1,"verification-failed"))
      _ <- pending(target)
      head <- to.head
      second <- quiet(source,to).attempt
      after <- to.head
      _ <- IO { assertEquals(failure(second)._1,"verification-failed"); assertEquals(head,after) }
    yield ()
  }

  check("Main transfers an empty store-backed source") { (base,token,to) =>
    for
      _ <- Main.resources(stored(base)).use(_ => IO.unit)
      path <- to.settingsFile(base,token)
      first <- Main.run(List("migrate-store",path.toString))
      second <- Main.run(List("migrate-store",path.toString))
      _ <- IO(assertEquals((first,second),(ExitCode.Success,ExitCode.Success)))
      collected <- Main.run(List("collect-store",path.toString))
      _ <- IO {
        val expected = to.settings match
          case _: StoreConfig.ClickHouse => ExitCode.Success
          case _ => ExitCode.Error
        assertEquals(collected,expected)
      }
      _ <- Main.resources(Config.load(path)).use(_ => IO.unit)
    yield ()
  }
