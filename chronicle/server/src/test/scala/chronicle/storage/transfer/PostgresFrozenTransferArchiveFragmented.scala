package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.files.{DiskByteFixture, ObservedImmutableBytes}
import chronicle.storage.transfer.Manifest.*
import java.util.concurrent.TimeUnit
import scala.util.Using

/** Owned, slow diagnostic: the object fan-out of an exact filesystem window is not its byte length. */
object PostgresFrozenTransferArchiveFragmented {
  import PostgresTransferFenceFixture.*
  import UploadFixtures.*

  private def elapsed(start: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

  def main(args: Array[String]): Unit = owned { f =>
    require(args.isEmpty)
    f.db.initialize()
    val initialFence = current(f.db)
    val archiveId = initialFence.standing.unsafeRunSync() match {
      case SourceStanding.Active(archive) => archive
      case _ => throw new IllegalStateException("measurement expects its own Active archive")
    }
    DiskByteFixture.unbound { disk =>
      val root = disk.reserve().copy(archive = archiveId)
      disk.adopt(root)
      val recordsPerCommit = 512
      val commits = 64
      require(recordsPerCommit <= UploadPolicy.maxParts(f.config))
      val plantedAt = System.nanoTime()
      val (session, revision) = Using.resource(disk.open(root)) { bytes =>
        Using.resource(new Database(f.config, f.db.profiles)) { gateDb =>
          val files = new PostgresFileWrites.External(root, bytes)
          val uploads = files.uploads(f.db, f.config, UploadPolicy.production, new PostgresFilePlacement.Gate(gateDb))
          val identity = source()
          var committed = Content(Nil, Nil)
          val added = Content(List.fill(recordsPerCommit)("0"), Nil)
          var head = Option.empty[chronicle.api.IngestReceipt]
          (0 until commits).foreach { next =>
            val whole = committed ++ added
            val opened = uploads.open("a", declaration(identity, next, whole, Option.when(head.nonEmpty)(committed)))
            (0 until recordsPerCommit).foreach { ordinal =>
              send(uploads, "a", opened.uploadId, part(ordinal, Content(List("0"), Nil)))
            }
            head = Some(uploads.commit("a", opened.uploadId))
            committed = whole
            if ((next + 1) % 8 == 0) println(s"fragmented commits=${next+1} objects=${(next+1)*recordsPerCommit} planting-ms=${elapsed(plantedAt)}")
          }
          val r = head.get
          r.sessionId -> r.revision
        }
      }
      val (epoch, length, objects) = f.db.transaction { c =>
        Sql.one(c, """SELECT r.epoch,r.raw_bytes,(SELECT count(*) FROM ch_file_segments s
          JOIN ch_file_objects o ON o.tail=s.tail WHERE s.source=r.session_id AND s.epoch=r.epoch AND s.file_index=0)
          FROM ch_revisions r WHERE r.session_id=? AND r.revision=?""", session, revision) { row =>
          (row.getObject(1, classOf[java.util.UUID]), row.getInt(2), row.getLong(3))
        }.get
      }
      require(objects == commits.toLong * recordsPerCommit && length == objects * 2 && length < BlockBytes)
      println(s"fragmented planted-ms=${elapsed(plantedAt)} objects=$objects bytes=$length")
      val placement = Placement.Files(root)
      val fence = current(f.db, stored.copy(placement = placement))
      val frozen = fence.freeze(PostgresTransferFenceFixture.request(placement)).unsafeRunSync()
      Using.resource(disk.openExclusive(root)) { bytes =>
        val observed = DiskByteFixture.observed(bytes)
        val reader = new PostgresFrozenTransferArchive(frozen, PostgresTransferDatumRenderer,
          new PostgresTransferOrderMemory().open(frozen, PostgresFrozenTransferArchive.orderKinds),
          new PostgresFrozenTransferArchiveFiles.Reads(Some(PostgresFrozenTransferArchiveFiles.RootBytes(root, observed))))
        var ready = false
        while (!ready) ready = fence.readFrozen(frozen)(s => reader.prepareStep(s, frozen, Kind.File)).unsafeRunSync()
        var diskReads = 0L; var diskBytes = 0L
        observed.before = {
          case ObservedImmutableBytes.Operation.Read(_, _, bytes) => diskReads += 1; diskBytes += bytes
          case _ => ()
        }
        val file = FileId(ArchiveOrigin.Epoch(epoch), 0)
        var units = 0
        var peakMillis = 0L; var peakReads = 0L; var peakBytes = 0L
        var unitStarted = 0L; var priorReads = 0L; var priorBytes = 0L
        def finishUnit(): Unit = if (units > 0) {
          peakMillis = math.max(peakMillis, elapsed(unitStarted))
          peakReads = math.max(peakReads, diskReads - priorReads)
          peakBytes = math.max(peakBytes, diskBytes - priorBytes)
        }
        val rootCheck = IO {
          // The fixture holds openExclusive throughout; the service's outer marker check belongs here.
          finishUnit()
          units += 1; unitStarted = System.nanoTime(); priorReads = diskReads; priorBytes = diskBytes
        }
        val start = System.nanoTime()
        val got = try reader.fileWindow(fence, frozen, file, 0L, length, rootCheck).unsafeRunSync()
        finally {
          finishUnit()
          println(s"fragmented checked-ms=${elapsed(start)} disk-reads=$diskReads expected-reads=$objects units=$units max-unit-ms=$peakMillis max-unit-reads=$peakReads max-unit-bytes=$peakBytes")
        }
        require(got == utf8("0\n" * objects.toInt) && diskReads == objects && units > 1)
        println("fragmented outcome=complete")
        var checks = 0
        val moved = IO { checks += 1; checks }.flatMap { n =>
          if (n == 2) fence.beginCancel(frozen.request.id).void else IO.unit
        }
        val checked = reader.fileWindow(fence, frozen, file, 0L, length, moved).attempt.unsafeRunSync()
        checked match {
          case Left(TransferFailure(Refusal.SourceChanged, _, _)) if checks == 2 => println("fragmented middle-slice cancellation=SourceChanged")
          case _ => throw new IllegalStateException("a changed source did not refuse the whole window")
        }
      }
    }
  }
}
