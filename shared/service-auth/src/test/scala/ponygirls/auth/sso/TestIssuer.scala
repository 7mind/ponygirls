package ponygirls.auth.sso

import io.circe.{Json, JsonObject}
import java.net.URI
import java.nio.charset.StandardCharsets.{US_ASCII, UTF_8}
import java.security.{KeyPair, KeyPairGenerator, Signature}
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import scala.collection.concurrent.TrieMap
import scala.jdk.CollectionConverters.*

/** Test tooling: an OpenID issuer as a function of the memory transport, or mounted on `TlsHosts`. It serves its
  * discovery document and key set, and a token endpoint that takes one client authentication, checks the redirect
  * address and the PKCE verifier against what the authorization request gave, and takes a code once. A fault is a
  * value given to it. All state is the instance's. */
final class TestIssuer(val issuer: String, clock: Clock, val clientId: String, client: TestIssuer.Client, first: TestIssuer.Key)
  extends (ProviderRequest => ProviderResponse) {
  import TestIssuer.*

  private final case class Grant(claims: JsonObject, redirect: String, challenge: String, nonce: String)
  private val grants = TrieMap.empty[String, Grant]
  private val codes = new AtomicInteger
  private val received = new ConcurrentLinkedQueue[ProviderRequest]
  private val signing = new AtomicReference[Key](first)
  private val tokens = new ConcurrentLinkedQueue[String]

  /** How the next tokens differ from honest ones. */
  @volatile var forged: Forged = Forged(identity, identity, Signing.Own)
  /** The discovery document and the published keys, each as the suite changes it. */
  @volatile var discovery: JsonObject => JsonObject = identity
  @volatile var published: Vector[JsonObject] => Vector[JsonObject] = identity
  /** The answer of the token endpoint to an accepted exchange, as the suite changes it. */
  @volatile var answer: JsonObject => Json = Json.fromJsonObject
  /** Answers given instead of the issuer's own, by path. */
  @volatile var instead: PartialFunction[String, ProviderResponse] = PartialFunction.empty

  /** Every request received at `path`. */
  def requests(path: String): Vector[ProviderRequest] = received.asScala.toVector.filter(_.url.getPath == URI.create(issuer).getPath + path)
  def assertions: Vector[String] = requests("/token").flatMap(_.form.collect { case ("client_assertion", assertion) => assertion })
  /** Every ID token it made. */
  def issued: Vector[String] = tokens.asScala.toVector
  /** From now on tokens are signed with `key`, the only key published. */
  def rotate(key: Key): Unit = signing.set(key)

  /** What the authorization endpoint does for a browser that arrives at `address` with `person` signed in: the code. */
  def authorize(address: URI, person: JsonObject): String = {
    val query = TlsHosts.query(address)
    require(address.toString.startsWith(issuer + "/authorize?") && query.get("response_type").contains("code") && query.get("client_id").contains(clientId) &&
      query.get("scope").exists(_.split(' ').contains("openid")) && query.get("code_challenge_method").contains("S256"), "no authorization request of this client")
    val code = "code-" + codes.incrementAndGet()
    grants.put(code, Grant(person, query("redirect_uri"), query("code_challenge"), query("nonce")))
    code
  }

  def apply(request: ProviderRequest): ProviderResponse = {
    received.add(request)
    val path = request.url.getPath.stripPrefix(URI.create(issuer).getPath)
    instead.applyOrElse(path, (_: String) => path match {
      case "/.well-known/openid-configuration" => json(200, Json.fromJsonObject(discovery(JsonObject(
        "issuer" -> Json.fromString(issuer), "authorization_endpoint" -> Json.fromString(issuer + "/authorize"),
        "token_endpoint" -> Json.fromString(issuer + "/token"), "jwks_uri" -> Json.fromString(issuer + "/keys"),
        "id_token_signing_alg_values_supported" -> Json.arr(Json.fromString("RS256"))))))
      case "/keys" => json(200, Json.obj("keys" -> Json.fromValues(published(Vector(signing.get.jwk)).map(Json.fromJsonObject))))
      case "/token" if request.method == ProviderMethod.PostForm => token(request)
      case _ => json(404, Json.obj())
    })
  }

  private def token(request: ProviderRequest): ProviderResponse = {
    val form = request.form.toMap
    val authorization = request.headers.collectFirst { case (name, value) if name.equalsIgnoreCase("Authorization") => value }
    val authenticated = client match {
      case Client.Basic(secret) => authorization.flatMap(basic).contains(clientId -> secret) && !form.contains("client_secret") && !form.contains("client_assertion")
      case Client.Post(secret) => authorization.isEmpty && form.get("client_id").contains(clientId) && form.get("client_secret").contains(secret) && !form.contains("client_assertion")
      case Client.Assertion => authorization.isEmpty && !form.contains("client_secret") && form.get("client_id").contains(clientId) &&
        form.get("client_assertion_type").contains("urn:ietf:params:oauth:client-assertion-type:jwt-bearer") && form.contains("client_assertion")
    }
    if (!authenticated) json(401, Json.obj("error" -> Json.fromString("invalid_client")))
    else form.get("code").filter(_ => form.get("grant_type").contains("authorization_code")).flatMap(grants.remove)
      .filter(grant => form.get("redirect_uri").contains(grant.redirect) && form.get("code_verifier").map(challenge).contains(grant.challenge)) match {
        case None => json(400, Json.obj("error" -> Json.fromString("invalid_grant")))
        case Some(grant) =>
          val now = clock.instant().getEpochSecond
          val claims = grant.claims.deepMerge(JsonObject("iss" -> Json.fromString(issuer), "aud" -> Json.fromString(clientId),
            "iat" -> Json.fromLong(now), "exp" -> Json.fromLong(now + 300), "nonce" -> Json.fromString(grant.nonce)))
          val token = signed(claims)
          tokens.add(token)
          json(200, answer(JsonObject("token_type" -> Json.fromString("Bearer"), "access_token" -> Json.fromString("access-of-" + form("code")),
            "id_token" -> Json.fromString(token))))
      }
  }

  private def signed(claims: JsonObject): String = {
    val key = signing.get
    val header = forged.header(JsonObject("alg" -> Json.fromString("RS256"), "typ" -> Json.fromString("JWT"), "kid" -> Json.fromString(key.id)))
    val content = segment(Json.fromJsonObject(header)) + "." + segment(Json.fromJsonObject(forged.claims(claims)))
    content + "." + (forged.signing match {
      case Signing.Own => encode(key.sign(content))
      case Signing.Of(other) => encode(other.sign(content))
      case Signing.Hmac =>
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(new SecretKeySpec(key.pair.getPublic.getEncoded, "HmacSHA256"))
        encode(mac.doFinal(content.getBytes(US_ASCII)))
      case Signing.Text(text) => text
    })
  }
}

object TestIssuer {
  enum Client {
    case Basic(secret: String)
    case Post(secret: String)
    case Assertion
  }
  enum Signing {
    case Own
    /** With another key, under the header the issuer's own key would get. */
    case Of(key: Key)
    /** HMAC-SHA256 under the bytes of the public key. */
    case Hmac
    /** This text as the third segment. */
    case Text(text: String)
  }
  final case class Forged(header: JsonObject => JsonObject, claims: JsonObject => JsonObject, signing: Signing)

  final class Key(val id: String, val pair: KeyPair) {
    private def public = pair.getPublic.asInstanceOf[RSAPublicKey]
    private def unsigned(value: java.math.BigInteger): String = encode(value.toByteArray.dropWhile(_ == 0))
    def jwk: JsonObject = JsonObject("kty" -> Json.fromString("RSA"), "use" -> Json.fromString("sig"), "kid" -> Json.fromString(id),
      "n" -> Json.fromString(unsigned(public.getModulus)), "e" -> Json.fromString(unsigned(public.getPublicExponent)))
    def sign(content: String): Array[Byte] = {
      val signer = Signature.getInstance("SHA256withRSA")
      signer.initSign(pair.getPrivate)
      signer.update(content.getBytes(US_ASCII))
      signer.sign()
    }
  }
  def key(id: String, bits: Int): Key = {
    val generator = KeyPairGenerator.getInstance("RSA")
    generator.initialize(bits)
    new Key(id, generator.generateKeyPair())
  }

  def encode(bytes: Array[Byte]): String = Base64.getUrlEncoder.withoutPadding().encodeToString(bytes)
  /** Escaped, so that half a surrogate pair travels as the escape a parser reads it from. */
  def segment(json: Json): String = encode(io.circe.Printer.noSpaces.copy(escapeNonAscii = true).print(json).getBytes(UTF_8))
  /** A compact token that nobody signed: for a client's assertion, of which only the claims are read here. */
  def unsigned(claims: Json): String = segment(Json.obj("alg" -> Json.fromString("RS256"))) + "." + segment(claims) + "." + encode("signature".getBytes(UTF_8))
  def json(status: Int, body: Json): ProviderResponse = ProviderResponse(status, Some("application/json"), body.noSpaces.getBytes(UTF_8))
  /** RFC 7636, section 4.2, made here and not by the code under test. */
  def challenge(verifier: String): String = encode(java.security.MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(US_ASCII)))
  /** The id and the secret of `Authorization: Basic`, each form-decoded after the split (RFC 6749, section 2.3.1). */
  private def basic(header: String): Option[(String, String)] = scala.util.Try {
    new String(Base64.getDecoder.decode(header.stripPrefix("Basic ")), UTF_8).split(":", -1).map(java.net.URLDecoder.decode(_, UTF_8))
  }.toOption.filter(_ => header.startsWith("Basic ")).collect { case Array(id, secret) => id -> secret }
}
