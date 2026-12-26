package ponygirls.auth.sso

import ponygirls.auth.ImperativePolicy

final class ProviderUsernameSuite extends munit.FunSuite {
  /** Texts of what a provider can report, drawn with a fixed seed from letters of both cases, digits, the two marks of
    * a username, blanks, `@`, letters with marks, a combining mark, a ligature, a letter without a decomposition and a
    * character outside the basic plane, of 0 to 80 units. */
  private def reported: Vector[String] = {
    val alphabet = Vector("a", "b", "z", "A", "Q", "0", "7", "-", "_", ".", " ", "@", "\u00e9", "\u00dc", "\u0301", "\ufb03", "\u00f8", "\uD835\uDD18", "\u4e2d")
    val random = new java.util.Random(20261226L)
    Vector.fill(4000)(Vector.fill(random.nextInt(41))(alphabet(random.nextInt(alphabet.size))).mkString)
  }

  test("every candidate of every reported text is a username of at most 32 characters") {
    val bases = (reported.flatMap(ProviderUsername.base) ++ reported.map(text => ProviderUsername.base(IdentityDisplay(Some(text), None, None)))).distinct
    assert(bases.exists(_.length == 32) && bases.exists(_.length == 3), "the texts reach both ends of a username's length")
    bases.foreach { base =>
      ProviderUsername.candidates(base).foreach(candidate => assert(ImperativePolicy.validUsername(candidate) && candidate.length <= 32, s"$candidate of $base"))
    }
  }

  test("a reported text is fitted: the local part of an address, marks dropped, lower-cased, other runs one dash, from its first letter on, without trailing marks") {
    assertEquals(ProviderUsername.base("Zo\u00e9.M\u00fcller@example.org"), Some("zoe-muller"))
    assertEquals(ProviderUsername.base("zoe@example.org@elsewhere.example"), Some("zoe"))
    assertEquals(ProviderUsername.base("42 - Dora   the_Explorer!!"), Some("dora-the_explorer"))
    assertEquals(ProviderUsername.base("e\u0301milie"), Some("emilie"))
    assertEquals(ProviderUsername.base("o\ufb03ce"), Some("office"))
    assertEquals(ProviderUsername.base("a" * 31 + "-" + "b" * 8), Some("a" * 31))
    // Fewer than three characters remain, or none at all.
    Vector("", "@example.org", "al", "al@example.org", "12345", "\u4e2d\u6587", "x--", "9a_").foreach(text => assertEquals(ProviderUsername.base(text), None, text))
  }

  test("the base is of the login, else of the address, else of the name, the first that is usable; `user` when none is") {
    def base(login: Option[String], email: Option[String], name: Option[String]): String = ProviderUsername.base(IdentityDisplay(login, name, email))
    assertEquals(base(Some("dora"), Some("d.explorer@example.org"), Some("Dora Explorer")), "dora")
    assertEquals(base(Some("42"), Some("d.explorer@example.org"), Some("Dora Explorer")), "d-explorer")
    assertEquals(base(None, Some("@example.org"), Some("Dora Explorer")), "dora-explorer")
    assertEquals(base(Some("\u4e2d\u6587"), None, Some("\u4e2d")), ProviderUsername.Fallback)
    assertEquals(base(None, None, None), ProviderUsername.Fallback)
  }

  test("a suffix takes its room from the end of a base of full length, and never leaves a mark before its dash") {
    val full = "a" * 28 + "-" + "bcd"
    assertEquals(ProviderUsername.candidates(full).slice(1, 3) ++ ProviderUsername.candidates(full).takeRight(1),
      Vector("a" * 28 + "-b-2", "a" * 28 + "-b-3", "a" * 28 + "-20"))
    assertEquals(ProviderUsername.candidates("a" + "_" * 31)(1), "a-2")
  }
}
