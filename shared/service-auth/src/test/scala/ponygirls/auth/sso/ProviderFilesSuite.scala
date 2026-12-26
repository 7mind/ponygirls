package ponygirls.auth.sso

import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import ponygirls.auth.Secrets
import ponygirls.auth.boundary.{DigestReader, KeyFilePolicy}

/** The three readers of provider sign-in's files, on the reader of files and on the mock world's. */
abstract class ProviderFilesContract extends munit.FunSuite {
  /** A reader, and the absolute path at which it finds `content`. */
  protected def holding[A](content: Array[Byte])(body: (DigestReader, Path) => A): A
  private def read(content: String)(reader: (DigestReader, Path) => Option[String]): Option[String] = holding(content.getBytes(UTF_8))(reader)

  private lazy val (hosts, closeHosts) = TlsHosts.resource.allocated.unsafeRunSync()
  override def afterAll(): Unit = closeHosts.unsafeRunSync()

  test("a client secret is 1 to 512 printable ASCII characters without white space, with at most one final line feed") {
    def secret(content: String) = read(content)(_.clientSecret(_))
    val longest = "!~" + "s" * 510
    Vector("s", longest, "p@ss:w0rd/+=").foreach { valid =>
      assertEquals(secret(valid), Some(valid))
      assertEquals(secret(valid + "\n"), Some(valid))
    }
    Vector("", "\n", longest + "x", "two words", "tab\there", "line\r\n", "line\n\n", "\nline", "sécret", "nul\u0000").foreach { refused =>
      assertEquals(secret(refused), None, refused.length)
    }
  }

  test("trust anchors are PEM that holds a certificate, within 64 KiB, answered as read") {
    def anchors(content: String) = read(content)(_.trustAnchors(_))
    val certificate = hosts.anchors
    assertEquals(anchors(certificate), Some(certificate))
    assertEquals(anchors(certificate + certificate), Some(certificate + certificate))
    assertEquals(anchors("no certificate\n"), None)
    assertEquals(anchors(certificate.replace("-----BEGIN CERTIFICATE-----", "-----BEGIN CERTIFICATE-----\nAAAA")), None)
    val copies = 64 * 1024 / certificate.length
    assert(anchors(certificate * copies).nonEmpty, "anchors within the bound are refused")
    assertEquals(anchors(certificate * (copies + 1)), None)
  }

  test("a client's assertion is three non-empty base64url segments within 8192 bytes, answered without its final line feed") {
    def assertion(content: String) = read(content)(_.clientAssertion(_))
    val longest = "h_-9.c." + "s" * (8192 - 7)
    Vector("h.c.s", longest).foreach(valid => assertEquals(assertion(valid), Some(valid)))
    assertEquals(assertion("h.c.s\n"), Some("h.c.s"))
    Vector("", "h.c", "h.c.s.x", "h..s", ".c.s", "h.c.", "h.c.s\n\n", "h.c.s\r\n", "h.c.s=", "h.c+.s", "h.c .s", longest + "s").foreach { refused =>
      assertEquals(assertion(refused), None, refused.take(12))
    }
  }

  test("a relative path names no file of provider sign-in") {
    holding("secret".getBytes(UTF_8)) { (reader, path) =>
      val relative = Path.of("").toAbsolutePath.relativize(path)
      assertEquals(reader.admitsPath(path) -> reader.admitsPath(relative), true -> false)
      assertEquals(Vector(reader.clientSecret(relative), reader.trustAnchors(relative), reader.clientAssertion(relative)), Vector(None, None, None))
    }
  }
}

final class FileProviderFilesSuite extends ProviderFilesContract {
  private lazy val directory = Files.createTempDirectory("provider-files-")
  protected def holding[A](content: Array[Byte])(body: (DigestReader, Path) => A): A = {
    val file = Files.write(directory.resolve("file"), content)
    try body(DigestReader.Bounded, file) finally Files.delete(file)
  }
  override def afterAll(): Unit = {
    super.afterAll()
    Files.delete(directory)
  }

  test("an absent file is no secret, no anchors and no assertion") {
    val absent = directory.resolve("absent")
    assertEquals(Vector(DigestReader.Bounded.clientSecret(absent), DigestReader.Bounded.trustAnchors(absent), DigestReader.Bounded.clientAssertion(absent)),
      Vector(None, None, None))
  }
}

final class SyntheticProviderFilesSuite extends ProviderFilesContract {
  private def reader(path: Path, content: Array[Byte]): DigestReader =
    new DigestReader.Dummy(new DigestReader.Synthetic("unused-digest", Secrets.digest("unused")).withCredential(path, new String(content, UTF_8)))
  protected def holding[A](content: Array[Byte])(body: (DigestReader, Path) => A): A = {
    val path = Path.of("/run/credentials/provider-file")
    body(reader(path, content), path)
  }

  // The policies refuse the Nix store, where a suite can write no file: on the mock world's reader alone.
  test("a reader within a policy reads no file of provider sign-in that the policy does not admit, and the other files as before") {
    val stored = Path.of("/nix/store/synthetic/provider-file")
    val assertion = "h.c.s"
    Vector(KeyFilePolicy.LiteralStorePrefix, KeyFilePolicy.NormalizedPath).foreach { policy =>
      val plain = reader(stored, assertion.getBytes(UTF_8))
      val confined = plain.within(policy)
      assertEquals(plain.admitsPath(stored) -> confined.admitsPath(stored), true -> false)
      assertEquals(Vector(plain.clientSecret(stored), plain.clientAssertion(stored)), Vector(Some(assertion), Some(assertion)))
      assertEquals(Vector(confined.clientSecret(stored), confined.trustAnchors(stored), confined.clientAssertion(stored)), Vector(None, None, None))
      val admitted = Path.of("/run/credentials/provider-file")
      assertEquals(reader(admitted, assertion.getBytes(UTF_8)).within(policy).clientAssertion(admitted), Some(assertion))
    }
  }
}
