package ponygirls.auth.sso

final class AdmissionSuite extends munit.FunSuite {
  private def provider(text: String): ProviderName = ProviderName.parse(text).getOrElse(fail(s"refused: $text"))
  private def attribute(text: String): AttributeName = AttributeName.parse(text).getOrElse(fail(s"refused: $text"))
  private def name(text: String): RuleName = RuleName.parse(text).getOrElse(fail(s"refused: $text"))
  private val (acme, other) = (provider("acme"), provider("acme-2"))
  private val (groups, tenant) = (attribute("groups"), attribute("tenant"))
  private def asserting(requirements: (AttributeName, Set[String])*): RuleSubject = RuleSubject.Asserting(requirements.toVector.map(Requirement(_, _)))
  private def rule(text: String, subject: RuleSubject, outcome: RuleOutcome): AdmissionRule = AdmissionRule(name(text), acme, subject, outcome)
  private def identity(of: ProviderName, subject: String, asserted: (AttributeName, Set[String])*): ExternalIdentity =
    ExternalIdentity(IdentityKey(of, "tenant-one", subject), IdentityDisplay(None, None, None), Asserted(asserted.toMap))
  private def judged(rules: Vector[AdmissionRule], otherwise: RuleOutcome, who: ExternalIdentity): (RuleOutcome, Option[String]) = {
    val judgement = Admission.judge(rules, otherwise, who)
    (judgement.outcome, judgement.rule.map(_.value))
  }

  test("the first rule that matches decides: a rule that denies or reviews is not skipped for a broader rule that admits after it") {
    val rules = Vector(rule("leavers", asserting(groups -> Set("leavers")), RuleOutcome.Deny), rule("guests", asserting(groups -> Set("guests")), RuleOutcome.Review),
      rule("everyone", RuleSubject.Everyone, RuleOutcome.Admit))
    assertEquals(judged(rules, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set("staff", "leavers"))), (RuleOutcome.Deny, Some("leavers")))
    assertEquals(judged(rules, RuleOutcome.Deny, identity(acme, "s-2", groups -> Set("guests", "staff"))), (RuleOutcome.Review, Some("guests")))
    assertEquals(judged(rules, RuleOutcome.Deny, identity(acme, "s-3", groups -> Set("staff"))), (RuleOutcome.Admit, Some("everyone")))
    // The same rules in another order give the other answer: the order is the rules' own, not the outcomes'.
    assertEquals(judged(rules.reverse, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set("staff", "leavers"))), (RuleOutcome.Admit, Some("everyone")))
  }

  test("a requirement holds on any one of its values, and a rule needs every one of its requirements") {
    val either = Vector(rule("either", asserting(groups -> Set("staff", "board")), RuleOutcome.Admit))
    Vector("staff", "board").foreach(group => assertEquals(judged(either, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set(group, "choir"))), (RuleOutcome.Admit, Some("either"))))
    assertEquals(judged(either, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set("choir"))), (RuleOutcome.Deny, None))
    val both = Vector(rule("both", asserting(tenant -> Set("tenant-one"), groups -> Set("staff")), RuleOutcome.Admit))
    assertEquals(judged(both, RuleOutcome.Deny, identity(acme, "s-1", tenant -> Set("tenant-one"), groups -> Set("staff"))), (RuleOutcome.Admit, Some("both")))
    assertEquals(judged(both, RuleOutcome.Deny, identity(acme, "s-1", tenant -> Set("tenant-one"), groups -> Set("choir"))), (RuleOutcome.Deny, None))
    assertEquals(judged(both, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set("staff"))), (RuleOutcome.Deny, None))
    // A value asserted for another attribute is not a value of this one.
    assertEquals(judged(either, RuleOutcome.Deny, identity(acme, "s-1", tenant -> Set("staff"))), (RuleOutcome.Deny, None))
  }

  test("a rule matches identities of its provider alone, whatever its subject") {
    val rules = Vector(rule("everyone", RuleSubject.Everyone, RuleOutcome.Admit), rule("staff", asserting(groups -> Set("staff")), RuleOutcome.Admit),
      rule("one", RuleSubject.Exactly("tenant-one", "s-1"), RuleOutcome.Admit))
    rules.foreach(one => assertEquals(judged(Vector(one), RuleOutcome.Review, identity(other, "s-1", groups -> Set("staff"))), (RuleOutcome.Review, None), one.name.value))
  }

  test("texts are compared as they are: a value, a scope or a subject in another case, or with a blank, is another one") {
    val staff = Vector(rule("staff", asserting(groups -> Set("Staff")), RuleOutcome.Admit))
    Vector("staff", "STAFF", "Staff ", " Staff").foreach(group => assertEquals(judged(staff, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set(group))), (RuleOutcome.Deny, None), group))
    assertEquals(judged(staff, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set("Staff"))), (RuleOutcome.Admit, Some("staff")))
    val one = Vector(rule("one", RuleSubject.Exactly("tenant-one", "S-1"), RuleOutcome.Admit))
    assertEquals(judged(one, RuleOutcome.Deny, identity(acme, "S-1")), (RuleOutcome.Admit, Some("one")))
    assertEquals(judged(one, RuleOutcome.Deny, identity(acme, "s-1")), (RuleOutcome.Deny, None))
    assertEquals(judged(Vector(rule("one", RuleSubject.Exactly("Tenant-One", "S-1"), RuleOutcome.Admit)), RuleOutcome.Deny, identity(acme, "S-1")), (RuleOutcome.Deny, None))
  }

  test("with no rule that matches, `otherwise` decides and names no rule; a rule that asserts nothing, or a requirement without a value, matches nobody") {
    RuleOutcome.values.foreach(otherwise => assertEquals(judged(Vector.empty, otherwise, identity(acme, "s-1", groups -> Set("staff"))), (otherwise, None)))
    val empty = Vector(rule("nothing", RuleSubject.Asserting(Vector.empty), RuleOutcome.Admit), rule("no-value", asserting(groups -> Set.empty), RuleOutcome.Admit))
    assertEquals(judged(empty, RuleOutcome.Deny, identity(acme, "s-1", groups -> Set("staff"))), (RuleOutcome.Deny, None))
    assertEquals(judged(empty, RuleOutcome.Deny, identity(acme, "s-1")), (RuleOutcome.Deny, None))
  }
}
