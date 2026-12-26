package ponygirls.auth.sso

import java.time.Instant
import java.util.Base64
import ponygirls.auth.{AccountFailure, SealedTotp, Secrets, TotpVault}

/** The seal of the flow cookie (sso design S13, section 7.2). */
final class FlowSealSuite extends munit.FunSuite {
  private val Now = Instant.parse("2026-12-26T12:00:00Z")
  private val key = Secrets.generate()
  private def vault(keyText: String, service: String): TotpVault = TotpVault.parse(keyText, service).fold(throw _, identity)
  private def seal(service: String): FlowSeal = vault(key, service).flows
  private def provider(name: String): ProviderName = ProviderName.parse(name).get
  private def flow(name: String, returnTo: String): Flow =
    Flow(provider(name), Secrets.generate(), Secrets.generate(), Secrets.generate(), ReturnPath.parse(returnTo).get, Now.plusSeconds(600))
  private def members(flow: Flow) = (flow.provider, flow.state, flow.nonce, flow.verifier, flow.returnTo, flow.expires)

  test("a flow opens with every member under its own service and provider, and under no other service and no other provider") {
    val started = flow("acme", "/notes?tag=\"a b\"&x=\u00e9")
    val value = seal("svc").seal(started)
    assertEquals(seal("svc").open(provider("acme"), value, Now).map(members), Some(members(started)))
    assertEquals(seal("other").open(provider("acme"), value, Now), None)
    assertEquals(seal("svc").open(provider("acme-two"), value, Now), None)
  }
  test("a value with one bit flipped anywhere, and a value sealed under another key, does not open") {
    val value = seal("svc").seal(flow("acme", "/"))
    val (version, encoded) = value.splitAt(value.indexOf('.') + 1)
    val bytes = Base64.getUrlDecoder.decode(encoded)
    bytes.indices.foreach { index =>
      val changed = bytes.clone()
      changed(index) = (changed(index) ^ 1).toByte
      assertEquals(seal("svc").open(provider("acme"), version + Base64.getUrlEncoder.withoutPadding().encodeToString(changed), Now), None, s"byte $index")
    }
    assertEquals(vault(Secrets.generate(), "svc").flows.open(provider("acme"), value, Now), None)
    assert(seal("svc").open(provider("acme"), value, Now).nonEmpty)
  }
  test("a flow opens until its expiry and not at it or after") {
    val started = flow("acme", "/")
    val value = seal("svc").seal(started)
    assert(seal("svc").open(provider("acme"), value, started.expires.minusSeconds(1)).nonEmpty)
    assertEquals(seal("svc").open(provider("acme"), value, started.expires), None)
    assertEquals(seal("svc").open(provider("acme"), value, started.expires.plusSeconds(86400)), None)
  }
  test("a sealed authenticator secret does not open as a flow, and a sealed flow does not open as an authenticator secret") {
    val service = vault(key, "svc")
    // The user's name is the provider's: a seal under the vault's own key and associated data would open here.
    val stored = service.seal("acme", new Array[Byte](20))
    val asFlow = "v1." + Base64.getUrlEncoder.withoutPadding().encodeToString(stored.nonce ++ stored.data)
    assertEquals(service.flows.open(provider("acme"), asFlow, Now), None)
    val bytes = Base64.getUrlDecoder.decode(service.flows.seal(flow("acme", "/")).drop(3))
    intercept[AccountFailure](service.open("acme", SealedTotp(service.keyId, bytes.take(12), bytes.drop(12))))
  }
  test("the largest flow fits a cookie: the name and the value have at most 4096 bytes") {
    // 512 characters of four UTF-8 bytes each, the longest text a return path admits.
    val longest = "/" + "\ud83d\ude00" * 511
    val value = seal("svc").seal(flow("a" * 32, longest))
    assert(seal("svc").open(provider("a" * 32), value, Now).exists(_.returnTo.value == longest))
    val name = "__Host-" + "s" * 64 + "-sso"
    assert(name.length + value.length <= 4096, s"${name.length + value.length} bytes")
  }
}
