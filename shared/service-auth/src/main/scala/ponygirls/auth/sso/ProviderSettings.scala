package ponygirls.auth.sso

import cats.syntax.all.*
import io.circe.{Json, JsonObject}
import java.net.URI
import java.nio.file.Path
import ponygirls.auth.boundary.DigestReader
import scala.util.Try

/** The settings of a kind, or an object inside them, read member by member. A member that is `null` is absent. A
  * fault names the member by its path inside the settings, and never a value. */
private[sso] final class SettingsObject private (members: JsonObject, at: String) {
  private type Read[A] = Either[SignInConfigFault, A]
  def fault(name: String, reason: SignInConfigReason): SignInConfigFault = SignInConfigFault(at + name, reason)
  private def member(name: String): Option[Json] = members(name).filterNot(_.isNull)
  private def read[A](name: String)(as: Json => Option[A]): Read[Option[A]] =
    member(name).traverse(value => as(value).toRight(fault(name, SignInConfigReason.Malformed)))

  def has(name: String): Boolean = member(name).nonEmpty
  def string(name: String): Read[Option[String]] = read(name)(_.asString)
  def required(name: String): Read[String] = string(name).flatMap(_.toRight(fault(name, SignInConfigReason.Required)))
  def forbidden(names: String*): Read[Unit] = names.find(has).map(fault(_, SignInConfigReason.Forbidden)).toLeft(())
  def strings(name: String): Read[Option[Vector[String]]] = read(name)(_.asArray.flatMap(_.traverse(_.asString)))
  /** The members of an object whose values are all strings, in their order. */
  def texts(name: String): Read[Option[Vector[(String, String)]]] =
    read(name)(_.asObject.flatMap(_.toVector.traverse((key, value) => value.asString.map(key -> _))))
  def obj(name: String, known: Vector[String]): Read[Option[SettingsObject]] =
    member(name).traverse(SettingsObject.of(_, known, at + name))
  def objects(name: String, known: Vector[String]): Read[Option[Vector[SettingsObject]]] =
    read(name)(_.asArray).flatMap(_.traverse(_.zipWithIndex.traverse((value, index) => SettingsObject.of(value, known, s"$at$name[$index]"))))
  def json(name: String): Option[Json] = member(name)
  def positive(name: String): Read[Option[Long]] = read(name)(_.asNumber.flatMap(_.toLong).filter(_ > 0))

  /** A text of 1 to 255 characters without a control character. */
  def plain(name: String): Read[Option[String]] =
    string(name).flatMap(_.traverse(text => Either.cond(SettingsObject.plain(text), text, fault(name, SignInConfigReason.Malformed))))
  /** A file of provider sign-in: an absolute path that the service admits. No file is opened. */
  def file(name: String, files: DigestReader): Read[Option[Path]] =
    string(name).flatMap(_.traverse(text => Try(Path.of(text)).toOption.filter(files.admitsPath).toRight(fault(name, SignInConfigReason.Malformed))))
  /** An `https` URL without user information, query or fragment. */
  def url(name: String): Read[Option[URI]] =
    string(name).flatMap(_.traverse(text => SettingsObject.url(text).toRight(fault(name, SignInConfigReason.Malformed))))
}
private[sso] object SettingsObject {
  /** `json` as an object with no member outside `known`; `at` is its path inside the settings, empty for the settings. */
  def of(json: Json, known: Vector[String], at: String): Either[SignInConfigFault, SettingsObject] = {
    val inside = if (at.isEmpty) at else at + "."
    json.asObject.toRight(SignInConfigFault(at, SignInConfigReason.Malformed)).flatMap { members =>
      members.keys.find(!known.contains(_)).map(unknown => SignInConfigFault(inside + unknown, SignInConfigReason.Unknown(known)))
        .toLeft(new SettingsObject(members, inside))
    }
  }
  def plain(text: String): Boolean = text.nonEmpty && text.length <= 255 && !text.exists(_.isControl)
  def url(text: String): Option[URI] = Try(new URI(text)).toOption.filter { uri =>
    uri.getScheme == "https" && uri.getHost != null && uri.getRawUserInfo == null && uri.getRawQuery == null && uri.getRawFragment == null
  }
}

/** The texts of an identity as a provider reported them. */
private[sso] object IdentityText {
  private def paired(text: String): Boolean = text.codePoints().noneMatch(point => point >= 0xd800 && point <= 0xdfff)
  /** A scope or a subject: 1 to 255 UTF-16 units, so at most as many characters, of well-formed text without a control
    * character. */
  def keyPart(text: String): Boolean = SettingsObject.plain(text) && paired(text)
  /** A text for display: kept when it is a string, without control characters and unpaired surrogates, cut to 254. */
  def display(value: Option[Json]): Option[String] = value.flatMap(_.asString).map { text =>
    val kept = new java.lang.StringBuilder
    val points = text.codePoints().filter(point => !Character.isISOControl(point) && !(point >= 0xd800 && point <= 0xdfff)).iterator()
    var room = true
    while (room && points.hasNext) {
      val point = points.nextInt()
      room = kept.length + Character.charCount(point) <= 254
      if (room) kept.appendCodePoint(point)
    }
    kept.toString
  }.filter(_.nonEmpty)
}
