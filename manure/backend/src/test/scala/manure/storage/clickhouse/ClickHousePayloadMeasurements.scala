package manure.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.security.MessageDigest
import java.util.Random
import manure.*
import scala.concurrent.duration.FiniteDuration

/** Run by hand on the owned server. The upload uses the smallest legal chunk and largest UTF-8 path. */
object ClickHousePayloadMeasurements:
  private val MiB = 1024 * 1024
  private val bytes = 64 * MiB
  private val chunk = MiB / 4
  private val path = "🍃" * 1024
  private def timed[A](work: IO[A]): IO[(A,FiniteDuration)] = for
    start <- IO.monotonic
    value <- work
    end <- IO.monotonic
  yield (value,end - start)

  private def block(index: Int): Array[Byte] =
    val out = new Array[Byte](chunk)
    new Random(index.toLong * 104729 + 94183).nextBytes(out)
    out

  def main(args: Array[String]): Unit = ClickHousePayloadHttpLeg.deployment.use { (base,token) =>
    val config = base.copy(limits=base.limits.copy(chunkBytes=chunk))
    val identity = new Auth(config.users).authenticate(token).get
    val parts = (0 until bytes / chunk).toVector
    val digest = MessageDigest.getInstance("SHA-256")
    parts.foreach(i => digest.update(block(i)))
    val sha = SecretCodec.hex(digest.digest())
    val request = InitUpload("payload measurement",ArtifactKind.File,Visibility.Public,
      Vector(ManifestEntry(path,false,bytes,sha)),None,Vector.empty,None,None)
    Main.resources(config).use { running => for
      initialized <- running.artifacts.init(identity,request)
      id = initialized.artifact.id
      puts <- parts.traverse { i =>
        val data = block(i)
        timed(running.artifacts.putChunk(identity,id,path,i.toLong * chunk,data,SecretCodec.sha256(data))).map(_._2)
      }
      finished <- timed(running.artifacts.finish(identity,id))
      (_,finish) = finished
      fetched <- timed(running.artifacts.openContent(id,path,None,None,None).use { (_,opened) => IO.blocking {
        val blockBytes = opened.asInstanceOf[PayloadExecution.ReadBlock].readBlockBytes
        var offset = 0L
        while offset < opened.size() do
          val read = opened.read(offset,blockBytes)
          require(read.nonEmpty,"short read")
          digest.update(read)
          offset += read.length
        require(offset == bytes && SecretCodec.hex(digest.digest()) == sha,"incorrect fetch")
      }})
      removed <- timed(running.artifacts.delete(identity,id))
      _ <- IO.println(s"$bytes bytes, ${puts.size} PUTs; max ${puts.max.toMillis} ms, last ${puts.last.toMillis} ms, " +
        s"finish ${finish.toMillis} ms, fetch ${fetched._2.toMillis} ms, delete ${removed._2.toMillis} ms")
    yield () }
  }.unsafeRunSync()
