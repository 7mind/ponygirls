package haystack

import cats.effect.{ExitCode,IO}
import distage.{Activation,ModuleDef}
import distage.StandardAxis.World
import haystack.auth.MainFixtures
import izumi.distage.testkit.model.TestConfig
import java.io.{ByteArrayOutputStream,PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.boundary.DigestReader
import ponygirls.testkit.{BackendSpec,CatsFixture}

final class TransferCredentialsTest extends BackendSpec {
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(activation=base.activation ++ Activation(World -> World.Mock),moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      include(DigestReader.module)
      make[DigestReader.Synthetic].fromValue(new DigestReader.Synthetic("unrelated", "0"*64))
      make[Main]
    })
  }

  "Store transfer checks the command's credential source before selecting a target" in { (command: Main,cats: CatsFixture) => cats.run {
    // Real digests are readable, but the selected reader has none of them. No target is present either.
    fs2.io.file.Files[IO].tempDirectory.use { directory =>
      val dir=directory.toNioPath
      def captured(args: List[String]): IO[(ExitCode,String)] = IO.defer {
        val buffer=new ByteArrayOutputStream()
        val stream=new PrintStream(buffer,true,UTF_8)
        IO(System.err).bracket(original => IO(System.setErr(stream)) *> command.execute(args).map((_,buffer.toString(UTF_8))))(
          original => IO { System.setErr(original); stream.close() })
      }
      for {
        path <- IO.blocking(MainFixtures.file(dir,MainFixtures.valid(dir)).toString)
        real <- Main.run(List("check-config",path))
        expected <- captured(List("check-config",path))
        migrate <- captured(List("migrate-store",path))
        revert <- captured(List("revert-store",path))
        lost <- captured(List("revert-store",path,"--target-unreachable"))
        _ <- IO {
          assertEquals(real,ExitCode.Success)
          assertEquals(expected._1,ExitCode.Error)
          assert(expected._2.nonEmpty)
          assertEquals(List(migrate,revert,lost),List.fill(3)(expected))
        }
      } yield ()
    }
  }}
}
