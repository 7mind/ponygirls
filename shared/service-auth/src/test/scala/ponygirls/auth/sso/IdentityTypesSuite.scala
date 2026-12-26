package ponygirls.auth.sso

import io.circe.Json
import java.net.URI
import java.nio.charset.CharacterCodingException
import java.time.Instant

final class IdentityTypesSuite extends munit.FunSuite {
  private def parsed[A](parse: String => Option[A], text: String): A = parse(text).getOrElse(fail(s"refused: $text"))
  private def provider(text: String): ProviderName = parsed(ProviderName.parse, text)
  private def kind(text: String): ProviderKindName = parsed(ProviderKindName.parse, text)

  private val key = IdentityKey(provider("acme"), "tenant-1", "u-17")
  private val onePartAway = Vector(IdentityKey(provider("acme-eu"), "tenant-1", "u-17"),
    IdentityKey(provider("acme"), "tenant-2", "u-17"), IdentityKey(provider("acme"), "tenant-1", "u-18"))

  test("identity keys of equal parts are one key of a map, and a difference in any one part is another key") {
    val declared = Map(key -> "ada")
    assertEquals(declared.get(IdentityKey(provider("acme"), "tenant-1", "u-17")), Some("ada"))
    onePartAway.foreach(other => assertEquals(declared.get(other), None, other))
  }

  test("a name parsed twice is one member of a set") {
    def one[A](parse: String => Option[A], text: String): Unit = assertEquals(Set(parsed(parse, text), parsed(parse, text)).size, 1, text)
    one(ProviderName.parse, "acme")
    one(ProviderKindName.parse, "oidc")
    one(AttributeName.parse, "memberOf")
    one(RuleName.parse, "staff")
    one(ReturnPath.parse, "/notes")
  }

  test("the constructor, `apply` and `copy` of a name are closed to code outside it, which has the parser") {
    assert(compileErrors("""ProviderName("Acme")""").nonEmpty)
    assert(compileErrors("""new ProviderName("Acme")""").nonEmpty)
    assert(compileErrors("""ProviderName.parse("acme").map(_.copy(value = "Acme"))""").nonEmpty)
    assert(compileErrors("""ProviderKindName("Oidc")""").nonEmpty)
    assert(compileErrors("""AttributeName("member-of")""").nonEmpty)
    assert(compileErrors("""RuleName("Staff")""").nonEmpty)
    assert(compileErrors("""ReturnPath("//evil.example")""").nonEmpty)
    assert(compileErrors("""ProviderFingerprint("0")""").nonEmpty)
  }

  test("the digest of a key differs when one part differs, and when two parts share their concatenation") {
    val digests = (key +: onePartAway).map(_.digest)
    assertEquals(digests.distinct, digests)
    assertNotEquals(IdentityKey(provider("acme"), "ab", "c").digest, IdentityKey(provider("acme"), "a", "bc").digest)
    assertNotEquals(IdentityKey(provider("ab"), "c", "u-17").digest, IdentityKey(provider("a"), "bc", "u-17").digest)
  }

  // The digest is the stored key of every identity row, so a change of its form loses every row. The expected text
  // was made outside this code: printf 'identity-v1\0acme-eu\0b7c1é-tenant\0Ада-17' | sha256sum
  test("the digest is SHA-256 over the UTF-8 text of the parts joined by U+0000, in lower-case hexadecimal") {
    assertEquals(IdentityKey(provider("acme-eu"), "b7c1é-tenant", "Ада-17").digest,
      "0f0d55a62abe9c3e864999da0991220478b7b370355a275e1c0b7ddb58f922ac")
  }

  test("a key with an unpaired surrogate has no digest, where a lenient encoding gives it the digest of another key") {
    intercept[CharacterCodingException](IdentityKey(provider("acme"), "tenant-1", "u-\ud83d").digest)
  }

  test("the names of providers, kinds and rules: a lower-case letter, then at most 31 lower-case letters, digits and hyphens") {
    Vector[String => Option[Any]](ProviderName.parse, ProviderKindName.parse, RuleName.parse).foreach { parse =>
      Vector("a", "acme-eu-2", "a" + "9" * 31).foreach(text => assert(parse(text).isDefined, text))
      Vector("", "Acme", "acMe", "2acme", "-acme", "acme_eu", "acme.eu", "acme eu", " acme", "acme\n", "acmé", "a" + "9" * 32)
        .foreach(text => assertEquals(parse(text), None, text))
    }
  }

  test("the name of an attribute: a lower-case letter, then at most 31 letters and digits") {
    Vector("g", "memberOf", "group2", "a" + "Z" * 31).foreach(text => assert(AttributeName.parse(text).isDefined, text))
    Vector("", "MemberOf", "2group", "member-of", "member_of", "member of", "group\n", "groupé", "a" + "Z" * 32)
      .foreach(text => assertEquals(AttributeName.parse(text), None, text))
  }

  test("a return path is a path of the page's own origin") {
    Vector("/", "/notes", "/notes//2?tab=a b", "/заметки", "/" + "a" * 511).foreach(text => assert(ReturnPath.parse(text).isDefined, text))
    Vector("", "notes", "https://evil.example/", "//evil.example", "/\\evil.example", "/notes\\2", "/notes#top", "/\t/evil.example",
      "/\n/evil.example", "/notes\r", "/notes\u0000", "/notes\u007f", "/notes\u0085", "/" + "a" * 512)
      .foreach(text => assertEquals(ReturnPath.parse(text), None, text))
  }

  test("a flow, printed, holds none of its secrets") {
    val flow = Flow(provider("acme"), "state-4f1c", "nonce-9d2e", "verifier-7a3b", parsed(ReturnPath.parse, "/notes"), Instant.parse("2031-03-04T05:06:07Z"))
    val printed = s"$flow"
    Vector(flow.state, flow.nonce, flow.verifier).foreach(secret => assert(!printed.contains(secret), secret))
  }

  test("a provider request, printed, holds none of its headers, of its form or of its address beyond the host") {
    val request = ProviderRequest(ProviderMethod.PostForm, URI.create("https://login.example.org/token-5c8e?hint=6b1d"),
      Vector("Authorization" -> "Basic czNjcjN0"),
      Vector("code" -> "code-2e7f", "code_verifier" -> "verifier-7a3b", "client_secret" -> "secret-1a9c"), Trust.System)
    val printed = s"$request"
    ((request.headers ++ request.form).map(_._2) ++ Vector("token-5c8e", "6b1d")).foreach(secret => assert(!printed.contains(secret), secret))
  }

  test("a fingerprint is one for equal inputs, another when the kind, the settings or one secret differs, and prints without its value") {
    def settings(clientId: String): Json = Json.obj("issuer" -> Json.fromString("https://login.example.org"), "clientId" -> Json.fromString(clientId))
    val built = ProviderFingerprint.of(kind("oidc"), settings("notes"), Vector("secret-1a9c", "anchors-3d5f"))
    assertEquals(ProviderFingerprint.of(kind("oidc"), settings("notes"), Vector("secret-1a9c", "anchors-3d5f")), built)
    Vector(
      ProviderFingerprint.of(kind("github"), settings("notes"), Vector("secret-1a9c", "anchors-3d5f")),
      ProviderFingerprint.of(kind("oidc"), settings("notes-2"), Vector("secret-1a9c", "anchors-3d5f")),
      ProviderFingerprint.of(kind("oidc"), settings("notes"), Vector("secret-8b2d", "anchors-3d5f")),
      ProviderFingerprint.of(kind("oidc"), settings("notes"), Vector("secret-1a9c", "anchors-6e4a")),
      ProviderFingerprint.of(kind("oidc"), settings("notes"), Vector("secret-1a9", "canchors-3d5f")),
      ProviderFingerprint.of(kind("oidc"), settings("notes"), Vector("secret-1a9c"))
    ).foreach(other => assertNotEquals(other, built))
    assert(!s"$built".contains(built.value))
  }
}
