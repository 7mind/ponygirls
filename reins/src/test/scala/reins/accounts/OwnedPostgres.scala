package reins.accounts

import cats.effect.{IO, Resource}
import java.net.{InetAddress, ServerSocket}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.util.{Base64, UUID}
import ponygirls.auth.{Password, Secrets}
import ponygirls.auth.boundary.{DeclaredTokenConfig, DeclaredUserConfig}
import ponygirls.runtime.{JdbcConfig, JdbcDatabase, JdbcLimits}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

private object OwnedPostgres {
  val configuredToken: String = Base64.getUrlEncoder.withoutPadding().encodeToString(Array.tabulate[Byte](32)(_.toByte))
  val configuredId = "fixture-bridge"
  private val Loopback = "127.0.0.1"

  // initdb and pg_ctl find postgres relative to argv[0]; give both absolute paths before clearing the environment.
  private def postgresBin: IO[Path] = IO.blocking {
    val lookup = new ProcessBuilder("sh", "-c", "command -v initdb").start()
    val initdb = Using.resource(lookup.inputReader())(_.readLine())
    require(lookup.waitFor() == 0, "PostgreSQL initdb is not on PATH")
    Path.of(initdb).toRealPath().getParent
  }

  private def command(root: Path, program: Path, args: String*): IO[Unit] = IO.blocking {
    val builder = new ProcessBuilder((program.toString +: args)*)
    builder.environment().clear()
    builder.directory(root.toFile).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(root.resolve("pg.log").toFile))
    val exit = builder.start().waitFor()
    require(exit == 0, s"$program failed ($exit)")
  }

  private def release(bin: Path)(root: Path): IO[Unit] = {
    val data = root.resolve("data")
    IO.blocking(Files.exists(data.resolve("postmaster.pid"))).flatMap { started =>
      if (started) command(root, bin.resolve("pg_ctl"), "-D", data.toString, "-w", "-m", "fast", "stop") else IO.unit
    } *> IO.blocking {
      Using.resource(Files.walk(root))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
    }
  }

  private def setup(root: Path, base: AccountsConfig): IO[AccountsConfig] = IO.blocking {
    def file(value: String): String = {
      val mode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      Files.writeString(Files.createTempFile(root, "fixture-", ".secret", mode), value).toString
    }
    val token = DeclaredTokenConfig(configuredId, file(Secrets.digest(configuredToken)))
    val user = DeclaredUserConfig("fixture-admin", "human", "Fixture", Vector(token), Some(Snapshot.DemoLogin),
      Some(file(Password.hash(Snapshot.DemoPassword.toCharArray))), enabled = true, admin = true)
    val role = "reins_" + UUID.randomUUID().toString.replace("-", "")
    base.copy(allowedOrigin = "https://reins.example.invalid", users = Vector(user), databaseUser = role,
      databasePasswordFile = file(Secrets.generate()), accounts = base.accounts.copy(keyFile = file(Secrets.generate())))
  }

  def transaction[A](config: AccountsConfig)(work: Connection => A): IO[A] = {
    val limits = JdbcLimits(1, 0, 5.seconds, 5.seconds, 10.seconds, 5.seconds, 15.seconds, 20.seconds)
    JdbcDatabase.resource(JdbcConfig(config.jdbcUrl, config.databaseUser, Path.of(config.databasePasswordFile), limits)).use(_.transaction(work))
  }

  def cluster(base: AccountsConfig): Resource[IO, AccountsConfig] = for {
    bin <- Resource.eval(postgresBin)
    root <- Resource.make(IO.blocking(Files.createTempDirectory("reins-postgres-")))(release(bin))
    data = root.resolve("data").toString
    settings <- Resource.eval(setup(root, base))
    _ <- Resource.eval(command(root, bin.resolve("initdb"), "-D", data, "-U", settings.databaseUser, "--pwfile=" + settings.databasePasswordFile,
      "--auth=scram-sha-256", "--locale=C", "--encoding=UTF8", "--no-sync"))
    port <- Resource.eval(IO.blocking(Using.resource(new ServerSocket(0, 1, InetAddress.ofLiteral(Loopback)))(_.getLocalPort)))
    _ <- Resource.eval(command(root, bin.resolve("pg_ctl"), "-D", data, "-l", root.resolve("server.log").toString,
      "-o", s"-h $Loopback -p $port -c unix_socket_directories=''", "-w", "start"))
  } yield settings.copy(jdbcUrl = s"jdbc:postgresql://$Loopback:$port/postgres")
}
