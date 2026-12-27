package ponygirls.auth.sso

/** The admission rules, judged for one identity on what its provider asserts at this sign-in. Pure and total. */
object Admission {
  /** A requirement holds when the identity asserts at least one of its values for its attribute. */
  private def holds(requirement: Requirement, identity: ExternalIdentity): Boolean =
    identity.asserted.values.get(requirement.attribute).exists(asserted => requirement.values.exists(asserted))
  /** A rule matches an identity of its provider: `Everyone` each of them; `Asserting` one for which every requirement
    * holds; `Exactly` the one of that scope and subject. A rule that asserts nothing names nobody (the loader refuses
    * it), so it matches nobody: read as "no requirement fails" it would match everybody of its provider. */
  private def matches(rule: AdmissionRule, identity: ExternalIdentity): Boolean = rule.provider == identity.key.provider && (rule.subject match {
    case RuleSubject.Everyone => true
    case RuleSubject.Asserting(requirements) => requirements.nonEmpty && requirements.forall(holds(_, identity))
    case RuleSubject.Exactly(scope, subject) => scope == identity.key.scope && subject == identity.key.subject
  })
  /** The first rule of the list that matches decides, with its name; when none matches, `otherwise` and no name.
    * Texts are compared as they are, unit by unit: nothing is folded, trimmed or matched by a pattern. */
  def judge(rules: Vector[AdmissionRule], otherwise: RuleOutcome, identity: ExternalIdentity): Judgement =
    rules.find(matches(_, identity)).fold(Judgement(otherwise, None))(rule => Judgement(rule.outcome, Some(rule.name)))
}
