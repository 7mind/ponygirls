package ponygirls.retrieval

import io.circe.{Json,JsonObject}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant

/** What a manifest's publisher says of the model beside its identity: for people and for a display. It takes no part
  * in the identity of a manifest ([[EmbeddingManifest.id]]): the publisher puts everything that changes a vector into
  * the space's `revision`.
  *
  * `weights`: the SHA-256 (64 lowercase hexadecimal digits) of the publisher's list of the weight files it verified.
  * `nativeDimensions`: the width the model computes. `matryoshka`: the widths the model was trained to be cut to, each
  * by keeping the leading components and normalising; distinct, each within `nativeDimensions`. */
final case class ManifestDetails(name: String,weights: String,runtime: String,dtype: String,pooling: String,maxInputTokens: Int,nativeDimensions: Int,matryoshka: List[Int])

/** What an embedding service serves: the space every vector of it lies in, and what its publisher says of the model.
  *
  * '''Identity.''' A manifest's identity is its space's ([[EmbeddingSpace.id]]): model, revision, dimensions, whether
  * the dimensions are sent with a request, both prefixes and the normalization. Vectors made under manifests of one id
  * are comparable; vectors made under manifests of different ids never are. The prefixes and the dimensions are the
  * service's to state, not a caller's to choose: a caller applies the prefixes of the manifest it is bound to and
  * expects vectors of its dimensions.
  *
  * `details` is absent exactly for an identity that a configuration declares; a manifest that a service reports has
  * them. With details, the space's dimensions are the native ones or one of `matryoshka`.
  *
  * '''The document''' (`embedding-manifest-v1`), a JSON object of exactly these members, in this order when written:
  * `format` (the text `embedding-manifest-v1`), `model`, `revision`, `dimensions`, `sendDimensions`, `queryPrefix`,
  * `documentPrefix`, `normalization`, and `details` (absent or null for none): an object of exactly `name`, `weights`,
  * `runtime`, `dtype`, `pooling`, `maxInputTokens`, `nativeDimensions`, `matryoshka`. A whole number is written in
  * digits only, without sign, fraction or exponent. A member beyond these, a missing one, one of another type and a
  * value outside the bounds below are refused: nothing of a manifest is guessed. */
final case class EmbeddingManifest(space: EmbeddingSpace,details: Option[ManifestDetails]) {
  def id: String = space.id
  /** The manifest's bounds: those of its space ([[EmbeddingSpace.validate]]), model and revision of at most
    * [[EmbeddingManifest.MaxNameLength]] characters, prefixes of at most [[EmbeddingManifest.MaxPrefixLength]], and
    * for details: texts of 1 to [[EmbeddingManifest.MaxNameLength]] characters, `weights` of 64 lowercase hexadecimal
    * digits, at least one input token, native dimensions of 1 to [[EmbeddingManifest.MaxNativeDimensions]] that are at
    * least the space's, at most [[EmbeddingManifest.MaxWidths]] distinct Matryoshka widths within the native ones, and
    * the space's dimensions among them unless they are the native ones; no character of U+007F to U+009F in any text
    * (model, revision, a prefix, a text of the details); every text encodable as UTF-8 (no unpaired surrogate: such a text has no bytes of its own,
    * and its id would be another text's); and a document ([[json]], compact) of at most
    * [[EmbeddingManifest.MaxBytes]] bytes, so that every valid manifest can be written and read back. Else
    * `model-identity`. */
  def validate(): Unit = {
    import EmbeddingManifest.*
    try space.validate() catch { case _: RetrievalError => refuse("the manifest's embedding space is invalid") }
    check(space.model.length<=MaxNameLength && space.revision.length<=MaxNameLength,"the manifest's model or revision is too long")
    check(space.queryPrefix.length<=MaxPrefixLength && space.documentPrefix.length<=MaxPrefixLength,"a prefix of the manifest is too long")
    val texts=List(space.model,space.revision,space.queryPrefix,space.documentPrefix)++details.toList.flatMap(d => List(d.name,d.weights,d.runtime,d.dtype,d.pooling))
    check(texts.forall(_.forall(c => c<DeleteControl || c>LastC1Control)),"a text of the manifest holds a control character of U+007F to U+009F")
    check(texts.forall(text => UTF_8.newEncoder().canEncode(text)),"a text of the manifest cannot be encoded as UTF-8")
    details.foreach { d =>
      check(List(d.name,d.runtime,d.dtype,d.pooling).forall(text => text.nonEmpty && text.length<=MaxNameLength),"a text of the manifest's details is empty or too long")
      check(d.weights.matches("[0-9a-f]{64}"),"the manifest's weights are not a SHA-256")
      check(d.maxInputTokens>=1,"the manifest names no input tokens")
      check(d.nativeDimensions>=1 && d.nativeDimensions<=MaxNativeDimensions && space.dimensions<=d.nativeDimensions,"the manifest's native dimensions are outside their bounds")
      check(d.matryoshka.size<=MaxWidths && d.matryoshka.distinct.size==d.matryoshka.size && d.matryoshka.forall(width => width>=1 && width<=d.nativeDimensions),"the manifest's Matryoshka widths are invalid")
      check(space.dimensions==d.nativeDimensions || d.matryoshka.contains(space.dimensions),"the manifest's dimensions are neither native nor a Matryoshka width")
    }
    check(json.noSpaces.getBytes(UTF_8).length<=MaxBytes,"the manifest is larger than its bound")
  }
  /** The document, members in their order. */
  def json: Json = {
    val identity=List("format"->Json.fromString(EmbeddingManifest.Format),"model"->Json.fromString(space.model),"revision"->Json.fromString(space.revision),
      "dimensions"->Json.fromInt(space.dimensions),"sendDimensions"->Json.fromBoolean(space.sendDimensions),"queryPrefix"->Json.fromString(space.queryPrefix),
      "documentPrefix"->Json.fromString(space.documentPrefix),"normalization"->Json.fromString(space.normalization))
    Json.obj((identity++details.map(d => "details"->Json.obj("name"->Json.fromString(d.name),"weights"->Json.fromString(d.weights),"runtime"->Json.fromString(d.runtime),
      "dtype"->Json.fromString(d.dtype),"pooling"->Json.fromString(d.pooling),"maxInputTokens"->Json.fromInt(d.maxInputTokens),
      "nativeDimensions"->Json.fromInt(d.nativeDimensions),"matryoshka"->Json.arr(d.matryoshka.map(Json.fromInt)*))))*)
  }
}
object EmbeddingManifest {
  val Format = "embedding-manifest-v1"
  /** The most bytes of a manifest's document as UTF-8. */
  val MaxBytes = 16384
  val MaxNameLength = 512
  val MaxPrefixLength = 1024
  val MaxNativeDimensions = 65536
  val MaxWidths = 32
  /** U+007F to U+009F: JSON writers differ in whether they escape these, so no text of a manifest holds one: an id
    * and a document's length are then the same whoever writes them. Every other character is written the same way by every writer that escapes only what JSON requires
    * (the quotation mark, the backslash and U+0000 to U+001F, the last as `\b \f \n \r \t` or `\u00xx` in lower case). */
  private val DeleteControl = '\u007f'
  private val LastC1Control = '\u009f'
  private val identityMembers=List("format","model","revision","dimensions","sendDimensions","queryPrefix","documentPrefix","normalization")
  private val detailMembers=List("name","weights","runtime","dtype","pooling","maxInputTokens","nativeDimensions","matryoshka")
  private def refuse(detail: String): Nothing = throw RetrievalError("model-identity",detail)
  /** A whole number of a document: a JSON number written in digits only. `768.0` and `7.68e2` are not, so that every
    * reader takes the same documents and none has to decide what a fraction or an exponent means for a width. */
  private def wholeNumber(value: Json): Option[Int] = value.asNumber.filter(_.toString.forall(digit => digit>='0' && digit<='9')).flatMap(_.toInt)
  private def check(ok: Boolean,detail: String): Unit = if(!ok) refuse(detail)
  /** The valid manifest of a document, else `model-identity` (never a text of the document). */
  def parse(document: Json): EmbeddingManifest = {
    val fields=document.asObject.getOrElse(refuse("the manifest is no JSON object"))
    def members(value: JsonObject,required: List[String],optional: List[String]): Unit =
      check(required.forall(value.contains) && value.keys.forall(key => required.contains(key) || optional.contains(key)),"the manifest's members are not those of its format")
    def text(value: JsonObject,name: String): String = value(name).flatMap(_.asString).getOrElse(refuse("a member of the manifest is no text"))
    def whole(value: JsonObject,name: String): Int = value(name).flatMap(wholeNumber).getOrElse(refuse("a member of the manifest is no whole number"))
    members(fields,identityMembers,List("details"))
    check(text(fields,"format")==Format,"the manifest is of another format")
    val sent=fields("sendDimensions").flatMap(_.asBoolean).getOrElse(refuse("a member of the manifest is no truth value"))
    val space=EmbeddingSpace(text(fields,"model"),text(fields,"revision"),whole(fields,"dimensions"),sent,text(fields,"queryPrefix"),text(fields,"documentPrefix"),text(fields,"normalization"))
    val details=fields("details").filterNot(_.isNull).map { value =>
      val d=value.asObject.getOrElse(refuse("the manifest's details are no JSON object"))
      members(d,detailMembers,Nil)
      val widths=d("matryoshka").flatMap(_.asArray).getOrElse(refuse("the manifest's Matryoshka widths are no list"))
        .map(width => wholeNumber(width).getOrElse(refuse("a Matryoshka width of the manifest is no whole number"))).toList
      ManifestDetails(text(d,"name"),text(d,"weights"),text(d,"runtime"),text(d,"dtype"),text(d,"pooling"),whole(d,"maxInputTokens"),whole(d,"nativeDimensions"),widths)
    }
    val manifest=EmbeddingManifest(space,details)
    manifest.validate()
    manifest
  }
  /** The valid manifest of a document's text of at most [[MaxBytes]] bytes of UTF-8, else `model-identity`. */
  def parse(text: String): EmbeddingManifest = {
    check(text.length<=MaxBytes && text.getBytes(UTF_8).length<=MaxBytes,"the manifest is larger than its bound")
    parse(io.circe.parser.parse(text).getOrElse(refuse("the manifest is no JSON")))
  }
}

/** How a service came by the manifest it works under: its embedding service reported it, or its configuration declares
  * it (an endpoint that can report nothing). */
enum ManifestSource { case Reported, Declared }

/** One adoption: the manifest an index was built with from `adoptedAt` on, and how the service came by it. */
final case class AdoptedManifest(manifest: EmbeddingManifest,source: ManifestSource,adoptedAt: Instant)

/** The manifests the index of one namespace was built with, in the order of their adoption, inside one unit of work of
  * its caller and whatever stores it. A service reads it at its start, before it opens its index: the manifest adopted
  * last is the one the stored vectors were made under, and the one the service works under while its embedding service
  * cannot be asked. It is a record: what is embedded again after a change follows from the index (the profile each
  * source targets), never from this ledger.
  *
  * Every call takes part in the unit of work the view was obtained in and is atomic with the rest of it; a unit that
  * is abandoned leaves nothing. The ledger grows by one adoption for each change of manifest and is never pruned. */
trait ManifestLedger {
  /** The adoption made last, by the order of the adoptions and not by their times; None before the first. */
  def current: Option[AdoptedManifest]
  /** Records `manifest` as adopted at `at`, and answers the adoption. A manifest of the id of the current adoption is
    * not adopted again: nothing is written and the current adoption is the answer, whatever `source`, `at` and the
    * details are. A manifest that was current earlier is adopted anew. `at` is kept to the microsecond (cut, not
    * rounded).
    *
    * Refused before anything is read or written, in this order: `model-identity` for a manifest outside its bounds
    * ([[EmbeddingManifest.validate]]); `invalid` for an `at` before [[ManifestLedger.FirstTime]] or after
    * [[ManifestLedger.LastTime]] (the times every store keeps). The ledger records what it is given: that a reported
    * manifest has details and a declared one none is its caller's to see to ([[EmbeddingService]]). */
  def adopt(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): AdoptedManifest
  /** The adoptions, the last one first, at most `limit` (1 to [[ManifestLedger.MaxHistory]], else `invalid`). */
  def history(limit: Int): List[AdoptedManifest]
}
object ManifestLedger {
  val MaxHistory = 1000
  /** The first and the last time of an adoption, both included. */
  val FirstTime: Instant = Instant.EPOCH
  val LastTime: Instant = Instant.parse("2200-01-01T00:00:00Z")
}
