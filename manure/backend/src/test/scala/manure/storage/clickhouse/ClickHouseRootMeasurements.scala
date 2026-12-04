package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Path
import manure.*
import ponygirls.clickhouse.{ClickHouseEngine,FaultProxy,WireCall}

/** What each unit of the two root ports costs on ClickHouse: the statements it sends, in their order, and its time.
  * Not a suite: it asserts nothing and is run by hand, on an owned server, with production's bounds of an engine:
  *
  *   nix develop .#backend --command env MANURE_SOURCE_ROOT="$PWD" MANURE_POSIX_LIBRARY=/path/to/libmanure_posix.so \
  *     python3 nix/tests/with-owned-clickhouse.py \
  *     bash scripts/backend-sbt.sh 'manureServer/Test/runMain manure.storage.clickhouse.ClickHouseRootMeasurements'
  *
  * Three engines a round, as three processes have them: a start (`observe` on a database without tables, `migrate`,
  * `observe`, `initialize` that adopts), a second start on the store as the first left it (`observe`, `migrate`,
  * `initialize` on the stored binding), and the root-identity commands (`snapshot`, `read`, an exclusive unit that
  * begins, one that finishes, one that only reads its view). The first unit of an engine pays what a process pays
  * once: the read of the tables' definitions, the writer's registration and its check of the chain.
  *
  * Every statement is the engine's: this storage sends none of its own, and reads by the engine's one statement for
  * several keys (`getAll`). The statements are told by a proxy before the server, through which every engine of a
  * round sends; the times are taken through it as well. Each line of the output names the host's 1-minute load.
  */
object ClickHouseRootMeasurements:
  private val Rounds = 15
  private def load: String = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head)
  private val volume = RootVolumeWitness(RootVolume("storage.example.test","computedisk-original"),"pod","claim","volume",Path.of("/data"))
  private def plan(database: RootMigrationDatabase,legacy: PhysicalRootBinding): RootMigrationPlan =
    RootMigrationPlan(database,Path.of("/payload"),None,legacy,legacy,volume,None,None,Vector.tabulate(RootMarker.Bytes)(_.toByte),"measured")
  /** A statement by what it is for the engine. */
  private def named(call: WireCall): String =
    val text = call.parameter("query").getOrElse(call.text)
    List("SELECT count() AS present FROM system.tables" -> "laidOut","CREATE TABLE IF NOT EXISTS incarnation" -> "create incarnation",
      "CREATE TABLE IF NOT EXISTS control" -> "create control","SELECT groupArray(name) AS names" -> "definitions","INSERT INTO incarnation" -> "register",
      "SELECT ifNull((SELECT seq FROM control" -> "head and clock","SELECT weight, arrayMap(r -> r.1, kept) AS kinds" -> "the unit's reads (getAll)",
      "INSERT INTO control" -> "block","SELECT groupArray(commit_id) AS holders FROM control" -> "read-back",
      "SELECT groupArray(n1) AS floors" -> "the recorded floor","SELECT arrayMap(link -> link.1, links) AS slots" -> "a page of the chain")
      .collectFirst { case (prefix,name) if text.startsWith(prefix) => name }.getOrElse("[" + text.replaceAll("\\s+"," ").take(60) + "]")
  private def spread(samples: Vector[Long]): String =
    val sorted = samples.sorted
    f"median ${sorted(sorted.size / 2) / 1e6}%.0f ms, least ${sorted.head / 1e6}%.0f, most ${sorted.last / 1e6}%.0f (n=${sorted.size})"

  def main(arguments: Array[String]): Unit =
    println(s"measurements of the root ports on ClickHouse: $Rounds rounds, a database each; load $load at the start")
    val measured = Vector.fill(Rounds)(round.unsafeRunSync())
    measured.head.map(_._1).foreach { unit =>
      val of = measured.flatMap(_.filter(_._1 == unit))
      val statements = of.map(_._2).distinct
      println(s"$unit: ${of.head._2.size} statements; ${spread(of.map(_._3))}; load $load")
      statements.foreach(sent => println("    " + sent.mkString("; ")))
    }

  /** One round: each unit by its name, the statements it sent and its time in nanoseconds. */
  private def round: IO[Vector[(String,List[String],Long)]] =
    ClickHouseLeg.owned.flatMap((deployment,store) => RootDirectories.resource(deployment.config,true).tupleRight(store)).use { (files,store) =>
      Resource.fromAutoCloseable(IO(new FaultProxy(store.database.server.uri))).use { proxy =>
        val config = ClickHouseLeg.config(store.database)
        val engine = ClickHouseEngine.resource(config.copy(endpoint = config.endpoint.copy(uri = proxy.uri)))
        def measure[A](unit: String,call: IO[A]): IO[(String,List[String],Long)] = for
          before <- IO(proxy.calls.size)
          started <- IO.monotonic
          _ <- call
          ended <- IO.monotonic
        yield (unit,proxy.calls.drop(before).map(named),(ended - started).toNanos)
        val own = RootBinding.physical(files.payload)
        for
          first <- engine.use { one =>
            val root = new ClickHouseRootBinding(one,files.lease)
            List(measure("a start, observe on a database without tables",root.observe()),measure("a start, migrate",root.migrate()),
              measure("a start, observe after migrate (the same engine)",root.observe()),measure("a start, initialize that adopts",root.initialize(_.adopt(own)))).sequence
          }
          second <- engine.use { two =>
            val root = new ClickHouseRootBinding(two,files.lease)
            List(measure("a second start, observe",root.observe()),measure("a second start, migrate",root.migrate()),
              measure("a second start, initialize on the stored binding (the mark alone)",root.initialize(_ => ()))).sequence
          }
          commands <- engine.use { three =>
            val port = new ClickHouseRootMigration(three,store.database.endpoint)
            for
              snapshot <- measure("the commands, snapshot",port.snapshot(identity))
              view <- port.snapshot(identity)
              first = plan(view.database,own)
              rest <- List(measure("the commands, read",port.read(identity)),measure("the commands, an exclusive unit that begins",port.exclusive(_.begin(first))),
                measure("the commands, an exclusive unit that finishes",port.exclusive(_.finish(first))),
                measure("the commands, an exclusive unit that only reads its view",port.exclusive(_.view))).sequence
            yield snapshot :: rest
          }
        yield (first ++ second ++ commands).toVector
      }
    }
