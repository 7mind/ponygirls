package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.time.Clock
import manure.*
import manure.storage.RootLeaseKind
import ponygirls.auth.{PasswordDerivations,PasswordHasher}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,FaultProxy,Row,WireCall}

/** What the units of a serving storage on ClickHouse cost ([[ClickHouseStorage]]): the start through its start-up
  * port, the unit of work with the fence, and the accounts in the unit, with what a body asks again of a caller it
  * has judged. For each: the statements it sends, in their order, and its time. Not a suite: it asserts nothing and is run by hand, on an owned server, with production's
  * bounds of an engine:
  *
  *   nix develop .#backend --command env MANURE_SOURCE_ROOT="$PWD" MANURE_POSIX_LIBRARY=/path/to/libmanure_posix.so \
  *     python3 nix/tests/with-owned-clickhouse.py \
  *     bash scripts/backend-sbt.sh 'manureServer/Test/runMain manure.storage.clickhouse.ClickHouseUnitMeasurements'
  *
  * Two engines a round, as two processes have them: a first start on a database without tables (`migrate`, the unit
  * of the binding that adopts, with the layouts of the accounts and of the index), and a second start on the store
  * as the first left it, which then serves: its units are measured after its first unit that may write, since the
  * first unit of an engine pays what a process pays once (the writer's registration and its check of the chain).
  * A row of one of the store's kinds stands for the rows of the members to come.
  *
  * The statements are told by a proxy before the server, through which both engines send; the times are taken
  * through it as well. Each line of the output names the host's 1-minute load.
  */
object ClickHouseUnitMeasurements:
  import ManureKinds.Password
  private val Rounds = 15
  private def load: String = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head)
  /** A statement by what it is for the engine. */
  private def named(call: WireCall): String =
    val text = call.parameter("query").getOrElse(call.text)
    List("SELECT countIf(name = 'control') AS control" -> "laidOut","CREATE TABLE IF NOT EXISTS incarnation" -> "create incarnation",
      "CREATE TABLE IF NOT EXISTS control" -> "create control","CREATE TABLE IF NOT EXISTS" -> "create a staged table",
      "SELECT groupArray(name) AS names" -> "definitions","INSERT INTO incarnation" -> "register",
      "SELECT ifNull((SELECT seq FROM control" -> "head and clock","SELECT weight, arrayMap(r -> r.1, kept) AS kinds" -> "several reads (getAll)",
      "SELECT seq, key, deleted" -> "a point read","INSERT INTO control" -> "block","SELECT groupArray(commit_id) AS holders FROM control" -> "read-back",
      "SELECT groupArray(n1) AS floors" -> "the recorded floor","SELECT arrayMap(link -> link.1, links) AS slots" -> "a page of the chain",
      "SELECT (SELECT throwIf(max(n1) > {head:UInt64}" -> "the floor's statement")
      .collectFirst { case (prefix,name) if text.startsWith(prefix) => name }.getOrElse("[" + text.replaceAll("\\s+"," ").take(60) + "]")
  private def spread(samples: Vector[Long]): String =
    val sorted = samples.sorted
    f"median ${sorted(sorted.size / 2) / 1e6}%.0f ms, least ${sorted.head / 1e6}%.0f, most ${sorted.last / 1e6}%.0f (n=${sorted.size})"

  def main(arguments: Array[String]): Unit =
    println(s"measurements of the units of a serving storage on ClickHouse: $Rounds rounds, a database each; load $load at the start")
    val measured = Vector.fill(Rounds)(round.unsafeRunSync())
    measured.head.map(_._1).foreach { unit =>
      val of = measured.flatMap(_.filter(_._1 == unit))
      val statements = of.map(_._2).distinct
      println(s"$unit: ${of.head._2.size} statements; ${spread(of.map(_._3))}; load $load")
      statements.foreach(sent => println("    " + sent.mkString("; ")))
    }

  /** One round: each unit by its name, the statements it sent and its time in nanoseconds. */
  private def round: IO[Vector[(String,List[String],Long)]] =
    ClickHouseLeg.owned.flatMap((deployment,store) => RootDirectories.resource(deployment.config,true,RootLeaseKind.Shared).map((deployment,_,store))).use { (deployment,files,store) =>
      Resource.fromAutoCloseable(IO(new FaultProxy(store.database.server.uri))).use { proxy =>
        val config = ClickHouseLeg.config(store.database)
        val engine = ClickHouseEngine.resource(config.copy(endpoint = config.endpoint.copy(uri = proxy.uri)))
        def storage(engine: ClickHouseEngine): ClickHouseStorage = new ClickHouseStorage(engine,files.lease,ClickHouseStorage.index(deployment.config,None),Clock.systemUTC())
        def measure[A](unit: String,call: IO[A]): IO[(String,List[String],Long)] = for
          before <- IO(proxy.calls.size)
          started <- IO.monotonic
          _ <- call
          ended <- IO.monotonic
        yield (unit,proxy.calls.drop(before).map(named),(ended - started).toNanos)
        val own = RootBinding.physical(files.payload)
        val auth = new Auth(deployment.config.users)
        val derivations = new PasswordDerivations(PasswordHasher.Pbkdf2)
        def row(key: String): Row = Row(Password,key,"a row of the store's own",Columns.empty)
        for
          first <- engine.use { one =>
            val start = storage(one).binding
            List(measure("a first start, migrate (the engine's tables, the layout, the index's staged tables)",start.migrate()),
              measure("a first start, the unit of the binding that adopts (the layouts of the accounts and of the index, the mark)",start.initialize(_.adopt(own)))).sequence
          }
          serving <- engine.use { two =>
            val process = storage(two)
            val units = process.units
            for
              start <- List(measure("a second start, observe",process.binding.observe()),measure("a second start, migrate",process.binding.migrate()),
                measure("a second start, the unit of the binding on the stored binding (the mark alone)",process.binding.initialize(unit => { unit.stored; () }))).sequence
              bringUp <- measure("the accounts, the bring-up and the installation of the declared directory (the process's first unit of work)",
                units.transaction { unit => unit.accounts.initialize(); auth.install(unit.accounts) })
              plain <- List(
                measure("a unit that may write and uses nothing",units.transaction(_ => ())),
                measure("a unit that may write and reads a row",units.transaction(_.rows.get(Password,"a"))),
                measure("a unit that may write and writes a row",units.transaction(_.rows.put(row("a")))),
                measure("a unit that may write, reads two rows and writes one",units.transaction { unit => unit.rows.all(Vector(Password -> "a",Password -> "b")); unit.rows.put(row("b")) }),
                measure("a unit that only reads, a row",units.read(_.rows.get(Password,"a"))),
                measure("a unit that only reads, two rows and a range",units.read(_.rows.read(Vector(Password -> "a",Password -> "b"),Vector(ponygirls.clickhouse.KeyRange(Password,"",None,10,reverse = false))))),
                measure("the accounts, a unit that only reads judges a configured token",units.read(unit => auth.bearer(unit.accounts,deployment.ownerToken))),
                measure("the accounts, a unit that may write judges a configured token (it reconciles first)",units.transaction(unit => auth.bearer(unit.accounts,deployment.ownerToken)))).sequence
              // The sign-in is two units and a derivation between them, which is made with no unit open.
              login <- derivations.deriving { derived => units.transaction { unit =>
                unit.accounts.loginReplacing(if derived.isEmpty then auth.named(unit.accounts) else auth.current(unit.accounts),"owner","fixture-password",derived,None)
              }}
              signIn <- measure("the accounts, a declared sign-in (the unit that names the hash, the derivation, the unit that decides)",derivations.deriving { derived => units.transaction { unit =>
                unit.accounts.loginReplacing(if derived.isEmpty then auth.named(unit.accounts) else auth.current(unit.accounts),"owner","fixture-password",derived,None)
              }})
              issue <- measure("the accounts, a token issued to a session",units.transaction(unit => unit.accounts.issue(auth.current(unit.accounts),login.session.credential,"measured")))
              issued <- units.transaction(unit => unit.accounts.issue(auth.current(unit.accounts),login.session.credential,"measured again"))
              rest <- List(
                measure("the accounts, a unit that only reads judges an issued token",units.read(unit => auth.bearer(unit.accounts,issued.secret))),
                measure("the accounts, a unit that only reads judges a browser session",units.read(unit => auth.browser(unit.accounts,login.session.secret))),
                measure("the creator check in a unit that only reads",units.read(unit => CreatorCheck.created(unit.rows,"nobody"))),
                measure("the creator check in a unit that may write",units.transaction(unit => CreatorCheck.created(unit.rows,"nobody")))).sequence
              // What a body asks again of the caller it has judged (`Auth.live`), as a query does for each of its hits.
              identities <- units.read(unit => (auth.bearer(unit.accounts,deployment.ownerToken).get,auth.bearer(unit.accounts,issued.secret).get,
                auth.browser(unit.accounts,login.session.secret).get))
              live <- List(
                measure("the accounts, a unit that only reads asks whether a configured token is live",units.read(unit => auth.live(unit.accounts,identities._1))),
                measure("the accounts, a unit that only reads asks whether an issued token is live",units.read(unit => auth.live(unit.accounts,identities._2))),
                measure("the accounts, a unit that only reads asks whether a browser session is live",units.read(unit => auth.live(unit.accounts,identities._3))),
                measure("the accounts, a unit that only reads asks ten times whether an issued token is live",
                  units.read(unit => (1 to 10).foreach(_ => auth.live(unit.accounts,identities._2)))),
                measure("the accounts, a unit that may write asks whether an issued token is live",units.transaction(unit => auth.live(unit.accounts,identities._2)))).sequence
            yield start ++ List(bringUp) ++ plain ++ List(signIn,issue) ++ rest ++ live
          }
        yield (first ++ serving).toVector
      }
    }
