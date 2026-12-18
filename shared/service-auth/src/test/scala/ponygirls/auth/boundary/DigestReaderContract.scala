package ponygirls.auth.boundary

import distage.{Activation, Lifecycle, ModuleDef}
import distage.StandardAxis.World
import izumi.distage.testkit.model.TestConfig
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.Base64
import ponygirls.auth.Secrets
import ponygirls.testkit.BackendSpec
import zio.{Task, ZIO}

private final class DigestSlot(val path: String, val write: Array[Byte] => Unit, val remove: () => Unit) {
  def put(text: String): Unit = write(text.getBytes(UTF_8))
}
private final class DigestInputs(val primary: DigestSlot, val other: DigestSlot) {
  def users: Vector[DeclaredUserConfig] = Vector(
    DeclaredUserConfig("alice", "human", "Alice", Vector(DeclaredTokenConfig("api", primary.path)), None, None, true, false),
    DeclaredUserConfig("bot", "agent", "Bot", Vector(DeclaredTokenConfig("worker", other.path)), None, None, true, false))
}

abstract class DigestReaderContract extends BackendSpec {
  protected def world: World.AxisChoiceDef
  private def token(n: Int): String = Base64.getUrlEncoder.withoutPadding.encodeToString(Array.fill[Byte](32)(n.toByte))
  private val original = token(1)
  private val replacement = token(2)
  private val peer = token(3)
  private val alice = ConfiguredToken("alice", "human", "api")
  private val bot = ConfiguredToken("bot", "agent", "worker")

  private def files: Lifecycle[Task, DigestInputs] = Lifecycle.make[Task, Path](ZIO.attemptBlocking {
    Files.createTempDirectory("digest-reader-")
  })(dir => ZIO.attemptBlocking {
    Files.deleteIfExists(dir.resolve("primary"))
    Files.deleteIfExists(dir.resolve("other"))
    Files.delete(dir)
  }).evalMap { dir => ZIO.attemptBlocking {
    def slot(path: Path) = new DigestSlot(path.toString, bytes => { Files.write(path, bytes); () }, () => Files.delete(path))
    val inputs = new DigestInputs(slot(dir.resolve("primary")), slot(dir.resolve("other")))
    inputs.primary.put(Secrets.digest(original))
    inputs
  }}

  override protected def config: TestConfig = {
    val base = super.config
    base.copy(activation = base.activation ++ Activation(World -> world), moduleOverrides = base.moduleOverrides ++ DigestReader.module ++ new ModuleDef {
      make[DigestInputs].tagged(World.Real).fromResource(() => files)
      make[DigestReader.Synthetic].tagged(World.Mock).from(() => new DigestReader.Synthetic("primary", Secrets.digest(original)))
      make[DigestInputs].tagged(World.Mock).from { (source: DigestReader.Dummy) =>
        def slot(path: String) = new DigestSlot(path, bytes => source.replace(path, bytes), () => source.remove(path))
        new DigestInputs(slot("primary"), slot("other"))
      }
    })
  }

  private def check(name: String)(body: (DigestReader, DigestInputs) => Unit): Unit = name in {
    (reader: DigestReader, inputs: DigestInputs) => ZIO.attemptBlocking(body(reader, inputs))
  }
  private def load(reader: DigestReader, users: Vector[DeclaredUserConfig], mode: DigestRead): Either[ConfigRefusal, ConfiguredTokens] =
    DeclaredUsers.load(users, DeclaredIdRules.Haystack, mode, reader).map(_.tokens)
  private def loaded(reader: DigestReader, inputs: DigestInputs, mode: DigestRead): ConfiguredTokens =
    load(reader, inputs.users, mode).fold(refusal => fail(s"load refused: $refusal"), identity)

  check("only exact lower-case hex and one optional LF are accepted; unreadable bytes differ from malformed text") { (reader, inputs) =>
    val digest = Secrets.digest(original)
    val slot = inputs.primary
    assert(reader.read(slot.path).contains(digest))
    assert(!reader.toString.contains(digest))
    assertEquals(reader.read(inputs.other.path).map(_ => ()), Left(ConfigRefusal.UnreadableCredentialFile))
    slot.put(digest + "\n")
    assert(reader.read(slot.path).contains(digest))
    Vector("", digest.drop(1), "A" + digest.tail, digest + "\r", digest.dropRight(1) + "\n\n").foreach { value =>
      slot.put(value)
      assertEquals(reader.read(slot.path).map(_ => ()), Left(ConfigRefusal.MalformedCredentialFile))
    }
    Vector((digest + "\r\n").getBytes(UTF_8), (digest + "é").getBytes(UTF_8), Array(0xff.toByte)).foreach { bytes =>
      slot.write(bytes)
      assertEquals(reader.read(slot.path).map(_ => ()), Left(ConfigRefusal.UnreadableCredentialFile))
    }
  }

  check("a rotation revokes the old grant immediately per check but only on the next snapshot load") { (reader, inputs) =>
    inputs.other.put(Secrets.digest(peer))
    val before = loaded(reader, inputs, DigestRead.Snapshot)
    val current = loaded(reader, inputs, DigestRead.PerCheck)
    assertEquals(current.authenticate(original), Some(alice))
    inputs.primary.put(Secrets.digest(replacement) + "\n")
    val after = loaded(reader, inputs, DigestRead.Snapshot)
    assert(before.sameFor(after, bot.userId) && !before.sameFor(after, alice.userId))
    assertEquals(before.authenticate(original), Some(alice))
    assertEquals(before.authenticate(replacement), None)
    assert(before.live(alice.userId, alice.tokenId, Secrets.digest(original)))
    Vector(current, after).foreach { tokens =>
      assertEquals(tokens.authenticate(original), None)
      assert(!tokens.live(alice.userId, alice.tokenId, Secrets.digest(original)))
      assertEquals(tokens.authenticate(replacement), Some(alice))
      assert(tokens.live(alice.userId, alice.tokenId, Secrets.digest(replacement)))
      assert(!tokens.live(bot.userId, bot.tokenId, Secrets.digest(replacement)))
    }
  }

  check("malformation and removal invalidate one token, not its peer, and refuse a fresh load until repaired") { (reader, inputs) =>
    val tokens = ConfiguredTokens.perCheck(inputs.users, reader)
    inputs.other.put(Secrets.digest(peer))
    def invalid(refusal: ConfigRefusal): Unit = {
      assertEquals(tokens.authenticate(original), None)
      assert(!tokens.configures(original) && !tokens.live(alice.userId, alice.tokenId, Secrets.digest(original)))
      assertEquals(tokens.authenticate(peer), Some(bot))
      DigestRead.values.foreach(mode => assertEquals(load(reader, inputs.users, mode).map(_ => ()), Left(refusal)))
    }
    inputs.primary.put("malformed")
    invalid(ConfigRefusal.MalformedCredentialFile)
    inputs.primary.put(Secrets.digest(original))
    assertEquals(tokens.authenticate(original), Some(alice))
    inputs.primary.write(Array(0xff.toByte))
    invalid(ConfigRefusal.UnreadableCredentialFile)
    inputs.primary.put(Secrets.digest(original))
    assertEquals(tokens.authenticate(original), Some(alice))
    inputs.primary.remove()
    invalid(ConfigRefusal.UnreadableCredentialFile)
    inputs.primary.put(Secrets.digest(replacement))
    assertEquals(tokens.authenticate(replacement), Some(alice))
  }

  check("a duplicate digest is configured but grants nobody; disabled owners count at load, not on a check") { (reader, inputs) =>
    inputs.other.put(Secrets.digest(peer))
    val active = loaded(reader, inputs, DigestRead.PerCheck)
    val disabled = inputs.users.updated(1, inputs.users(1).copy(enabled = false))
    val one = ConfiguredTokens.perCheck(disabled, reader)
    assert(one.configures(peer) && one.authenticate(peer).isEmpty)
    inputs.other.put(Secrets.digest(original))
    assert(active.configures(original) && !active.configures(peer))
    assertEquals(active.authenticate(original), None)
    Vector(alice, bot).foreach(owner => assert(!active.live(owner.userId, owner.tokenId, Secrets.digest(original))))
    assertEquals(one.authenticate(original), Some(alice))
    DigestRead.values.foreach(mode => assertEquals(load(reader, disabled, mode).map(_ => ()), Left(ConfigRefusal.DigestAssignedTwice)))
    inputs.other.remove()
    assertEquals(active.authenticate(original), Some(alice))
  }
}

final class DigestReaderDummySpec extends DigestReaderContract { protected def world = World.Mock }
final class DigestReaderFilesSpec extends DigestReaderContract { protected def world = World.Real }
