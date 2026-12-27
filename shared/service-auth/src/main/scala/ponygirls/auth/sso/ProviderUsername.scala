package ponygirls.auth.sso

import java.text.Normalizer
import ponygirls.auth.ImperativePolicy

/** The username of an account that a first provider sign-in makes: derived from what the provider reports, never
  * asked of the person, and never derived again. Pure: which candidate is free is the creating unit's to judge. */
object ProviderUsername {
  /** The candidates of one sign-in: the base, then the base with the suffixes `-2` to `-20`. */
  val Attempts = 20
  /** The base when nothing the provider reported is usable. */
  val Fallback = "user"
  private val MaximumLength = 32
  private def withoutTrailingMarks(text: String): String = text.reverse.dropWhile(c => c == '-' || c == '_').reverse

  /** A reported text fitted to the username pattern, when at least three characters of it remain: what precedes the
    * first `@`, in compatibility decomposition without its combining marks, `A` to `Z` lower-cased, every run of
    * other characters one `-`, from its first letter on, cut to 32 characters, without trailing `-` and `_`. */
  def base(source: String): Option[String] = {
    val local = source.takeWhile(_ != '@')
    val plain = ImperativePolicy.fold(Normalizer.normalize(local, Normalizer.Form.NFKD).replaceAll("\\p{M}", ""))
    val fitted = withoutTrailingMarks(plain.replaceAll("[^a-z0-9_-]+", "-").dropWhile(c => c < 'a' || c > 'z').take(MaximumLength))
    Option.when(fitted.length >= 3 && ImperativePolicy.validUsername(fitted))(fitted)
  }
  /** The base of what a provider reported: of the login, else of the address, else of the name, the first that is
    * usable; `user` when none is. */
  def base(display: IdentityDisplay): String = (display.login ++ display.email ++ display.name).iterator.flatMap(base).nextOption().getOrElse(Fallback)
  /** The candidates of a base, in the order they are tried. Before a suffix is added the base is cut, so that the
    * candidate has at most 32 characters, and loses its trailing `-` and `_`. */
  def candidates(base: String): Vector[String] = base +: (2 to Attempts).toVector.map { number =>
    val suffix = s"-$number"
    withoutTrailingMarks(base.take(MaximumLength - suffix.length)) + suffix
  }
}
