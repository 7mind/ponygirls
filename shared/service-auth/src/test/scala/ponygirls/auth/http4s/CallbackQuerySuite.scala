package ponygirls.auth.http4s

import ponygirls.auth.{AccountFailure, Secrets}
import ponygirls.auth.boundary.CallbackQuery

/** The query of a callback of provider sign-in as a text (sso design R58), for what no request of the plane's suites
  * can carry: an http4s request is not made from a query that is no query. A service whose server hands it the raw
  * text reads it by the same function. */
final class CallbackQuerySuite extends munit.FunSuite {
  private val state = Secrets.generate()
  private def invalid(raw: String)(using munit.Location): Unit = assertEquals(intercept[AccountFailure](CallbackQuery.parse(raw)).code, "invalid")

  test("the four parameters are read decoded, by their decoded names, and nothing else is") {
    val query = CallbackQuery.parse(s"c%6fde=a%2Fb+c%C3%A9&state=$state&iss=https%3A%2F%2Fissuer.example.org&error=access_denied&session_state=x&flag&&")
    assertEquals((query.code, query.state, query.error, query.issuer), (Some("a/b c\u00e9"), Some(state), Some("access_denied"), Some("https://issuer.example.org")))
    assertEquals(CallbackQuery.parse(""), CallbackQuery(None, None, None, None))
  }
  test("a query that is no form-encoded text is refused: an escape that is cut or no hexadecimal, bytes that are no UTF-8, a character that needs an escape") {
    Vector("code=%", "code=%4", "code=%zz", "code=%ff%fe", "code=a b", "code=a\u00e9", "co\tde=a").foreach(raw => invalid(s"$raw&state=$state"))
  }
  test("a parameter given twice under any spelling of its name is refused, and so are a code or a query beyond their bounds and a state that is no secret of this library") {
    invalid(s"code=a&%63ode=b&state=$state")
    invalid(s"code=a&state=$state&st%61te=$state")
    invalid(s"code=${"c" * 4097}&state=$state")
    assertEquals(CallbackQuery.parse(s"code=${"c" * 4096}&state=$state").code.map(_.length), Some(4096))
    invalid(s"state=$state&x=${"p" * 8192}")
    invalid(s"code=a&state=${state.dropRight(1)}")
    invalid("code=a&state=")
  }
}
