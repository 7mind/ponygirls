package ponygirls.auth.sso

final case class RuleName private (value: String)
object RuleName {
  def parse(text: String): Option[RuleName] = Option.when(text.matches("[a-z][a-z0-9-]{0,31}"))(new RuleName(text))
}

enum RuleOutcome(val text: String) {
  case Admit extends RuleOutcome("admit")
  case Review extends RuleOutcome("review")
  case Deny extends RuleOutcome("deny")
}

/** `values`: non-empty; the requirement holds when the identity asserts at least one of them for `attribute`. */
final case class Requirement(attribute: AttributeName, values: Set[String])

/** `Everyone`: every identity of the rule's provider, said in so many words. `Asserting`: at least one requirement. */
enum RuleSubject {
  case Everyone
  case Asserting(requirements: Vector[Requirement])
  case Exactly(scope: String, subject: String)
}

final case class AdmissionRule(name: RuleName, provider: ProviderName, subject: RuleSubject, outcome: RuleOutcome)

/** `rule` none: `otherwise` decided. */
final case class Judgement(outcome: RuleOutcome, rule: Option[RuleName])
