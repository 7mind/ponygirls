package chronicle.storage.transfer

import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{IngestRequest, Message}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import chronicle.storage.transfer.Manifest.*
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.util.Random
import scala.jdk.CollectionConverters.*
import scala.util.Using

import PostgresFrozenTransferArchiveBatchFixture.*
import PostgresTransferOrderSeam.Frontier

/** Checked archive measurement. Run only on an owned PostgreSQL using pg-one.sh in durable mode. */
object PostgresFrozenTransferArchiveBatchMeasurement {
  private val bounds = Bounds.Production
  private val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789+/"
  private def text(r: Random, width: Int): String = new String(Array.fill(width)(alphabet(r.nextInt(alphabet.length))))
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def ms(nanos: Long): Double = nanos / 1e6
  private def cpu: Long = ManagementFactory.getOperatingSystemMXBean match {
    case bean: com.sun.management.OperatingSystemMXBean => bean.getProcessCpuTime
    case _ => 0L
  }
  private val heaps = ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == java.lang.management.MemoryType.HEAP)
  private def elapsed[A](label: String)(run: => A): A = {
    val before = load; val wall = System.nanoTime(); val process = cpu
    heaps.foreach(_.resetPeakUsage())
    try run finally println(f"$label ms=${ms(System.nanoTime() - wall)}%.3f cpu-ms=${ms(cpu - process)}%.3f " +
      s"heap-pool-peak-sum=${heaps.map(_.getPeakUsage.getUsed).sum} load=$before->$load")
  }

  private def generated(n: Int, r: Random, tag: String): Vector[Message] = Vector.tabulate(n) { i =>
    val body = if (i == 87) text(r, 24 * 1024) + ("compressible-tail " * 4000)
      else text(r, 2200 + r.nextInt(2400))
    Message(s"m-$tag-$i", None, "user", body, None, i)
  }
  private def uuid(label: String): UUID = UUID.nameUUIDFromBytes(label.getBytes(UTF_8))

  /** A reader fixture, not an integrated seal: search projections, jobs and receipts are not planted.
    * All retained archive records read by the Message, RecordKey and Origin units are in product form. */
  private def writeNative(f: PostgresTransferFenceFixture.Fixture, input: IngestRequest, tag: String,
    legacy: Boolean, owner: String): (RevisionId, Option[UUID]) = {
    val id = RevisionId(uuid(s"source:$tag"), 1)
    val ep = Option.unless(legacy)(uuid(s"epoch:$tag"))
    val binding = uuid(s"binding:$tag")
    val raw = input.files.head.content
    val rawBytes = raw.getBytes(UTF_8)
    val array = input.messages.map(m => ProductWire.encode(Message.codecJson,m))
    val sourceKey = new PostgresArchive(f.db, f.config).sourceKey(input)
    f.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(?,?,?,?)", id.session,owner,sourceKey,id.revision)
      ep match {
        case None =>
          Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,binding_id,snapshot) VALUES(?,?,?,?::jsonb)",
            id.session,id.revision,binding,ProductWire.encode(IngestRequest.codecJson,input).noSpaces)
        case Some(epoch) =>
          Sql.exec(c,"INSERT INTO ch_epochs(id,session_id,raw_path) VALUES(?,?,?)",epoch,id.session,input.files.head.path)
          val state = EpochWriter.hex(ResumableSha256().update(rawBytes).state)
          val chain = EpochWriter.hex(MessageChain.extend(MessageChain.initial,input.messages))
          val envelope = ProductWire.encode(IngestRequest.codecJson,input.copy(messages = Nil,files = Nil)).mapObject(_.remove("messages").remove("files")).noSpaces
          val messageBytes = array.iterator.map(_.noSpaces.getBytes(UTF_8).length.toLong).sum
          val fragment = EpochWriter.fragmentTextBytes
          val fragments = input.messages.iterator.map(m => (m.text.getBytes(UTF_8).length.toLong + fragment - 1) / fragment).sum
          val recordCount = UploadValidation.recordLines(raw).size
          Sql.exec(c,"""INSERT INTO ch_revisions(session_id,revision,binding_id,epoch,envelope,message_count,record_count,
            raw_bytes,message_bytes,fragment_count,raw_state,message_chain,message_time)
            VALUES(?,?,?,?,?::jsonb,?,?,?,?,?,decode(?,'hex'),decode(?,'hex'),NULL)""",
            id.session,id.revision,binding,epoch,envelope,input.messages.size,recordCount,rawBytes.length.toLong,messageBytes,fragments,state,chain)
          Sql.exec(c,"INSERT INTO ch_epoch_raw(epoch,byte_offset,content) VALUES(?,0,?)",epoch,raw)
          val keys = (0 until recordCount).flatMap(i => labels(tag,i).map(s => i -> Digest.hash(utf8(s)).hex))
          keys.grouped(128).foreach { batch =>
            val values = batch.map(_ => "(?,?,decode(?,'hex'))").mkString(",")
            val args = batch.flatMap((i,h) => Vector[Sql.Param](epoch,i,h))
            Sql.exec(c,s"INSERT INTO ch_epoch_records(epoch,record_index,record_key) VALUES $values", args*)
          }
      }
      array.grouped(64).zipWithIndex.foreach { (batch, chunk) =>
        val json = io.circe.Json.arr(batch*).noSpaces
        val offset = chunk * 64
        ep match {
          case Some(epoch) => Sql.exec(c,"""INSERT INTO ch_epoch_messages(epoch,position,message_id,value)
            SELECT ?,(m.n-1+?)::integer,m.value->>'id',m.value FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY m(value,n)""",epoch,offset,json)
          case None => Sql.exec(c,"""INSERT INTO ch_messages(session_id,revision,position,message_id,value)
            SELECT ?,?,(m.n-1+?)::integer,m.value->>'id',m.value FROM jsonb_array_elements(?::jsonb) WITH ORDINALITY m(value,n)""",
            id.session,id.revision,offset,json)
        }
      }
    }
    id -> ep
  }

  // Compare both ways. The owning identities and bindings are run-local; compare the columns once they
  // are matched by the same input and the known native owner/epoch/revision keys. Include physical sizes,
  // compression and text, not just jsonb equality (which does not compare the display scale of numbers).
  private def compareInlets(f: PostgresTransferFenceFixture.Fixture): Unit = {
    val r = new Random(80792L)
    Vector(true,false).foreach { legacy =>
      val tag = s"pair-$legacy"
      val messages = generated(93,r,tag)
      val input = inlet(messages,legacy,tag)
      val (product,pe) = writeProduct(f,input)
      val (native,ne) = writeNative(f,input,tag,legacy,"b")
      f.db.transaction { c =>
        def differences(label: String, query: String, a: Vector[Sql.Param], b: Vector[Sql.Param]): Unit = {
          val q = s"WITH a AS ($query),b AS ($query) SELECT count(*) FROM ((TABLE a EXCEPT ALL TABLE b) UNION ALL (TABLE b EXCEPT ALL TABLE a)) differences"
          val n = Sql.one(c,q,(a ++ b)*)(_.getLong(1)).get
          println(s"native-inlet $legacy $label inequalities=$n")
          require(n == 0, s"native inlet differs in $label")
        }
        val a = Vector[Sql.Param](product.session,product.revision)
        val b = Vector[Sql.Param](native.session,native.revision)
        differences("sources", "SELECT source_key,revision,published,tombstone FROM ch_sources WHERE id=?", a.take(1),b.take(1))
        differences("cut", """SELECT to_jsonb(r)-ARRAY['session_id','binding_id','epoch','snapshot','envelope'],
          (epoch IS NULL),snapshot::text,envelope::text,pg_column_size(snapshot),pg_column_compression(snapshot),
          pg_column_size(envelope),pg_column_compression(envelope) FROM ch_revisions r WHERE session_id=? AND revision=?""",a,b)
        val values = "position,message_id,value::text,pg_column_size(value),pg_column_compression(value)"
        if (legacy) differences("messages", s"SELECT $values FROM ch_messages WHERE session_id=? AND revision=?", a,b)
        else {
          val pa = Vector[Sql.Param](pe.get); val na = Vector[Sql.Param](ne.get)
          differences("epochs", "SELECT raw_path,candidates FROM ch_epochs WHERE id=?",pa,na)
          differences("messages", s"SELECT $values FROM ch_epoch_messages WHERE epoch=?",pa,na)
          differences("record-keys", "SELECT record_index,record_key FROM ch_epoch_records WHERE epoch=?",pa,na)
          differences("raw", "SELECT byte_offset,content FROM ch_epoch_raw WHERE epoch=?",pa,na)
        }
      }
    }
    println("native-inlet intentional differences: generated session/epoch/binding identities and the probe's owning account")
  }

  private def fixture(f: PostgresTransferFenceFixture.Fixture, size: Int, product: Boolean): Vector[Cut] = {
    val random = new Random(80792L)
    def history(rows: Int, legacy: Boolean): Vector[Cut] = {
      var left = rows
      val widths = if (product) Vector(1, 0, 3, 33, 96) else Vector(1, 0, 3, 33, 96, 298, 511, 769, 1095)
      Iterator.continually(widths).flatten.takeWhile(_ => left > 0).zipWithIndex.map { (width,index) =>
        val n = width.min(left); left -= n
        val tag = s"$legacy-$index"
        val messages = generated(n,random,tag)
        val input = inlet(messages,legacy,tag).copy(requestId = uuid(s"request:$tag"))
        val (id, epoch) = if (product) writeProduct(f,input) else writeNative(f,input,tag,legacy,"a")
        expected(id,epoch,messages,tag)
      }.toVector
    }
    val epoch = size * 17 / 100
    history(epoch, legacy = false) ++ history(size - epoch, legacy = true)
  }

  private def floors(o: Open, k: Kind, repetitions: Int): (Double, Double, Double) = {
    def time(label: String)(body: PostgresTransferFence.ReadSession => Any): Double = elapsed(s"floor $k $label $repetitions") {
      val t = System.nanoTime()
      (0 until repetitions).foreach(_ => o.checked(body))
      ms(System.nanoTime() - t) / repetitions
    }
    def partition = o.volume.order.partition(o.frozen, k, _ => None)
    val fence = time("fence")(_ => ())
    val lookup = time("lookup")(_ => partition.compared)
    val seek = time("seek")(_ => partition.seek(None, 1))
    println(f"floor $k fence=$fence%.3f lookup=$lookup%.3f seek=$seek%.3f ms/unit")
    (fence, lookup, seek)
  }

  private def walk(o: Open, kind: Kind, phase: String, expected: Vector[Record], fixed: Double, counting: Counting)
    (save: (Option[Cursor], PostgresTransferBlockSeam.ParentPage) => Unit): Unit = elapsed(s"$kind $phase") {
    var after = Option.empty[Cursor]
    var rows = 0; var bytes = 0L; var native = 0L; var candidates = 0L; var pages = 0
    var directory = 0L; var read = 0L
    val timing = scala.collection.mutable.Map.empty[Int, (Long, Int)].withDefaultValue(0L -> 0)
    val layoutRows = scala.collection.mutable.Map.empty[String, Int].withDefaultValue(0)
    val cuts = scala.collection.mutable.Map.empty[String, Int].withDefaultValue(0)
    final class Full { var pages = 0; var nanos = 0L; var statements = 0L; var commits = 0L; var occupancy = 0L
      val sql = scala.collection.mutable.Map.empty[String, Long].withDefaultValue(0L) }
    val full = scala.collection.mutable.Map.empty[String, Full]
    var fullPages = 0; var fullNanos = 0L
    var mixed = 0
    var done = false
    while (!done) {
      var saveNanos = 0L
      val statementsBefore = counting.statements.get; val commitsBefore = counting.commits.get; val sqlBefore = counting.nanos
      val t = System.nanoTime()
      val page = o.checked { s =>
        val p = o.reader.parents(s, o.frozen, kind, after, bounds)
        val saveStart = System.nanoTime(); save(after, p); saveNanos = System.nanoTime() - saveStart
        p
      }
      val spent = System.nanoTime() - t
      val rs = page.read.page.records
      rs.foreach { r =>
        require(rows < expected.size && encode(r) == encode(expected(rows) match {
          case m: Record.Message => m.copy()
          case k: Record.RecordKey => k.copy()
          case _ => throw new IllegalArgumentException("archive measurement record")
        }), s"$kind/$phase differs from accepted input at $rows")
        rows += 1
      }
      val old = timing(rs.size)
      timing(rs.size) = (old._1 + spent, old._2 + 1)
      val layouts = rs.map { r => key(r).parts.head match {
        case Part.Archive(_: ArchiveOrigin.Epoch) => "epoch"
        case Part.Archive(_: ArchiveOrigin.Legacy) => "legacy"
        case _ => "other"
      }}
      layouts.foreach(l => layoutRows(l) += 1)
      if (layouts.distinct.size > 1) mixed += 1
      val next = page.read.page.next
      cuts(if (rs.size == bounds.records) "rows" else if (next.isEmpty) "end-of-data" else "bytes-or-charge") += 1
      if (rs.size == bounds.records) { fullPages += 1; fullNanos += spent }
      if (rs.nonEmpty) {
        val shape = full.getOrElseUpdate(layouts.distinct.sorted.mkString("+") + s" x${rs.size}", new Full)
        shape.pages += 1; shape.nanos += spent; shape.occupancy += page.read.frameBytes
        shape.statements += counting.statements.get - statementsBefore; shape.commits += counting.commits.get - commitsBefore
        counting.nanos.foreach { (family, n) => shape.sql(family) += n - sqlBefore.getOrElse(family, 0L) }
      }
      read += spent; directory += saveNanos; pages += 1
      bytes += page.read.frameBytes; native += page.read.nativeBytes; candidates += page.read.candidates
      after = next; done = after.isEmpty
    }
    require(rows == expected.size, s"$kind/$phase short walk: $rows/${expected.size}")
    val wall = ms(read)
    println(f"$kind $phase records=$rows rows/s=${1000 * rows / wall}%.3f frame-bytes=$bytes " +
      f"frame-MB/s=${bytes / (1000 * wall)}%.3f candidates=$candidates charged-native=$native units=$pages " +
      f"directory-ms=${ms(directory)}%.3f checked-ms=$wall%.3f occupied=${timing.toVector.sortBy(_._1).map { case (n, (sum, p)) =>
        f"$n:$p:${ms(sum) / p}%.3f:${ms(sum) / p - fixed}%.3f" }.mkString(",")} (rows:pages:gross-ms:own-ms) " +
      s"layout-rows=$layoutRows mixed-pages=$mixed cuts=$cuts full-pages=$fullPages full-ms=${ms(fullNanos)}")
    if (counting.profiling) full.toVector.sortBy(_._1).filter(_._2.pages >= 5).foreach { (layout, shape) =>
      val n = shape.pages.toDouble
      val sql = shape.sql.values.sum
      println(f"$kind $phase PROFILE pages of $layout (${shape.pages}): statements=${shape.statements / n}%.1f commits=${shape.commits / n}%.1f " +
        f"frame-KB=${shape.occupancy / n / 1024}%.1f whole-ms=${ms(shape.nanos) / n}%.3f sql-ms=${ms(sql) / n}%.3f " +
        shape.sql.toVector.sortBy(_._1).map((k, v) => f"$k-ms=${ms(v) / n}%.3f").mkString(" ") +
        f" outside-sql-ms=${(ms(shape.nanos) - ms(sql)) / n}%.3f (rendering, framing, directory, driver)")
    }
  }

  private def census(o: Open): Unit = {
    val k = Kind.Message
    elapsed("compare Message projected positions including durable advance") {
      var units = 0; var censusUnits = 0; var inCensus = false
      var nanos = 0L; var done = false
      while (!done) {
        val t = System.nanoTime()
        val through = o.checked { s =>
          done = o.reader.compareStep(s, o.frozen, k)
          o.volume.order.partition(o.frozen, k, _ => None).compared
        }
        val spent = System.nanoTime() - t
        if (inCensus || (through match { case Frontier.At(3, _, _, _) => true; case _ => false })) {
          inCensus = true; nanos += spent; censusUnits += 1
        }
        units += 1
      }
      println(s"compare Message units=$units projection-units=$censusUnits projection-checked-ms=${ms(nanos)}")
    }
  }

  /** What the plant holds, read back: stored and text widths, compression, per table. */
  private def shape(f: PostgresTransferFenceFixture.Fixture): Unit = f.db.transaction { c =>
    Vector("ch_epoch_messages", "ch_messages").foreach { table =>
      val summary = Sql.one(c, s"""SELECT count(*),coalesce(min(pg_column_size(value)),0),coalesce(round(avg(pg_column_size(value))),0),
        coalesce(max(pg_column_size(value)),0),count(*) FILTER (WHERE pg_column_compression(value) IS NOT NULL),
        count(*) FILTER (WHERE pg_column_compression(value) IS NOT NULL AND pg_column_size(value)>8188),
        coalesce(max(octet_length(value::text)),0) FROM $table""")(r => (1 to 7).map(r.getLong).toVector).get
      println(s"shape $table rows=${summary(0)} stored-min=${summary(1)} stored-avg=${summary(2)} stored-max=${summary(3)} " +
        s"compressed=${summary(4)} compressed-above-8188=${summary(5)} text-max=${summary(6)}")
    }
  }

  def main(args: Array[String]): Unit = {
    if (args.toVector == Vector("largest")) PostgresFrozenTransferArchiveMeasurements.main(Array("compact-projection"))
    else {
      val count = args.headOption.fold(10000)(_.toInt)
      val product = args.contains("product")
      val initial = PgFixtures.config()
      require(initial.jdbcUrl.startsWith("jdbc:postgresql://127.0.0.1:"))
      if (!product) PostgresTransferFenceFixture.owned { f =>
        f.db.initialize()
        compareInlets(f)
      }
      PostgresTransferFenceFixture.owned { f =>
        f.db.initialize()
        val cuts = elapsed(s"plant product=$product")(fixture(f, count, product))
        val messages = cuts.flatMap(_.records).sortBy(key)(using keyOrder)
        val keys = cuts.flatMap(_.keys).sortBy(key)(using keyOrder)
        println(s"shape seed=80792 cuts=${cuts.map(_.records.size)} messages=${messages.size} keys=${keys.size} " +
          s"legacy=${cuts.filter(_.origin.isInstanceOf[ArchiveOrigin.Legacy]).map(_.records.size).sum}")
        shape(f)
        val counting = new Counting
        Using.resource(Database.withFactory(f.config, f.db.profiles, counting)) { db => useWith(db) { o =>
          val kinds = o.orderKinds.toVector.sortBy(_.ordinal)
          kinds.foreach(k => elapsed(s"prepare $k")(while (!o.step(k, comparison = false)) ()))
          kinds.foreach { k =>
            if (k == Kind.Message) census(o)
            else elapsed(s"compare $k")(while (!o.step(k, comparison = true)) ())
          }
          val messageFixed = floors(o, Kind.Message, 80)._2
          val keyFixed = floors(o, Kind.RecordKey, 80)._2
          walk(o, Kind.Message, "record", messages, messageFixed, counting)((after, page) => o.volume.record(Kind.Message, after, bounds, page))
          o.reopen()
          walk(o, Kind.Message, "compare", messages, messageFixed, counting)((after, page) => o.volume.compare(Kind.Message, after, bounds, page.read.page))
          o.volume.publish(); o.reopen()
          walk(o, Kind.Message, "copy", messages, messageFixed, counting)((_, _) => ())
          walk(o, Kind.RecordKey, "copy", keys, keyFixed, counting)((_, _) => ())
          // Profiling pass: the same read-only walks with the statement families timed (a separate pass, not a wall run).
          counting.profiling = true
          walk(o, Kind.Message, "copy-profile", messages, messageFixed, counting)((_, _) => ())
          walk(o, Kind.RecordKey, "copy-profile", keys, keyFixed, counting)((_, _) => ())
          counting.profiling = false
          val freshMessages = messages.map(r => r.copy())
          elapsed("first framing fresh Message records")(println(s"bytes=${freshMessages.iterator.map(r => encode(r).size.toLong).sum} records=${freshMessages.size}"))
          val freshKeys = keys.map(r => r.copy())
          elapsed("first framing fresh RecordKey records")(println(s"bytes=${freshKeys.iterator.map(r => encode(r).size.toLong).sum} records=${freshKeys.size}"))
        }}
      }
    }
  }
}
