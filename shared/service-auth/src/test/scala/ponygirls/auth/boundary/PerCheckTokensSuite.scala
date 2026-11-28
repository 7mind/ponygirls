package ponygirls.auth.boundary

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.Base64
import ponygirls.auth.Secrets
import scala.jdk.CollectionConverters.*

/** BA and Effectual-GoodCommunication: per-check configured tokens built without a load (Manure's start-up validates and
  * reads its users itself). Synthetic credentials in temporary directories. */
final class PerCheckTokensSuite extends munit.FunSuite {
  private def secret(fill: Int) = Base64.getUrlEncoder.withoutPadding.encodeToString(Array.fill[Byte](32)(fill.toByte))
  private val Alice = secret(21)
  private val Bob = secret(22)
  private val directory = FunFixture[Path](_ => Files.createTempDirectory("per-check-tokens-"), dir => {
    val paths = Files.walk(dir)
    try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
  })
  private def write(dir: Path, name: String, value: String): Unit = { Files.writeString(dir.resolve(name), value, StandardCharsets.UTF_8); () }
  private def users(dir: Path): Vector[DeclaredUserConfig] = Vector(
    DeclaredUserConfig("alice", "human", "Alice", Vector(DeclaredTokenConfig("laptop", dir.resolve("alice.sha").toString)), None, None, true, false),
    DeclaredUserConfig("bob", "agent", "Bob", Vector(DeclaredTokenConfig("worker", dir.resolve("bob.sha").toString)), None, None, false, false))

  directory.test("construction succeeds while the digest files do not exist yet; each later check sees the enabled users' files as they are then") { dir =>
    val tokens = ConfiguredTokens.perCheck(users(dir), DigestReader.Bounded)
    assertEquals(tokens.authenticate(Alice), None)
    write(dir, "alice.sha", Secrets.digest(Alice) + "\n")
    write(dir, "bob.sha", Secrets.digest(Bob) + "\n")
    assertEquals(tokens.authenticate(Alice), Some(ConfiguredToken("alice", "human", "laptop")))
    assert(tokens.live("alice", "laptop", Secrets.digest(Alice)), "the configured token is not live")
    assertEquals(tokens.authenticate(Bob), None)
    assert(tokens.configures(Bob), "a disabled owner's token is not configured")
    assertEquals(tokens.listed("bob").map(_.id), Vector("worker"))
    write(dir, "bob.sha", Secrets.digest(Alice) + "\n")
    assertEquals(tokens.authenticate(Alice), Some(ConfiguredToken("alice", "human", "laptop")))
    write(dir, "alice.sha", "malformed\n")
    assertEquals(tokens.authenticate(Alice), None)
    assert(!tokens.live("alice", "laptop", Secrets.digest(Alice)), "a malformed file keeps its token live")
  }
}
