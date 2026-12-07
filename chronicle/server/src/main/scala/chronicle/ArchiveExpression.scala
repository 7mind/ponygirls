package chronicle

import chronicle.api.{ArchiveQuery, SearchMode, SourceFormat, SourceIdentity}
import java.time.Instant
import java.util.Locale

enum ArchiveStatus {
  case Queued, Running, Failed, Complete, Unscheduled
}

// Source identity alone determines the agent kind; descriptive metadata and raw
// parent-session links are deliberately not classification signals.
enum AgentKind {
  case Main, Subagent
}
object AgentKind {
  def classify(source: SourceIdentity): AgentKind = if(source.subagentId.isDefined) AgentKind.Subagent else AgentKind.Main

  private[chronicle] def sql(source: String,kind: AgentKind): String =
    s"($source->>'subagentId') IS ${if(kind==AgentKind.Main) "NULL" else "NOT NULL"}"
}

enum ArchivePredicate {
  case User(value: String)
  case Tag(value: String)
  case Project(value: String)
  case Branch(value: String)
  case Producer(value: String)
  case Format(value: SourceFormat)
  case Agent(value: AgentKind)
  case Model(value: String)
  case YoloProfile(value: String)
  case Status(value: ArchiveStatus)
  case After(value: Instant)
  case Before(value: Instant)
}

type ArchiveExpression = BooleanExpression[ArchivePredicate]

/** An Archive expression as parsed. `terms`: its distinct text operands in the order of their first occurrence, each
  * with its items; a text node of `expression` holds its term's name ([[TextTerm.name]]). In the modes `Semantic` and
  * `Hybrid` a term is the items that were typed together (ExpressionSyntax.Dialect.Archive); in `Lexical` every term
  * has one item. */
final case class ParsedArchiveExpression(expression: ArchiveExpression, mode: SearchMode, terms: List[TextTerm], candidateFilter: ArchiveExpression) {
  /** The texts of the terms, each once, in the terms' order: what is embedded, one vector a text ([[ArchiveVector]]).
    * Two terms of one text (`a "b c" d` and `a b c d`) share it. */
  def textOperands: List[String] = terms.map(_.text).distinct
  /** The place in `terms` of the term that a text node names. */
  def termIndex(name: String): Int = {
    val index=terms.indexWhere(_.name==name)
    Check(index>=0,"query","unregistered text operand")
    index
  }
}

object ArchiveExpression {
  export BooleanExpression.{True, Text, Field, And, Or, Not}

  def parse(input: String): ParsedArchiveExpression = {
    val parsed=ExpressionSyntax.parse(input,ExpressionSyntax.Dialect.Archive,predicate)
    val candidateFilter=candidateConjuncts(parsed.expression).reduceLeftOption(And.apply).getOrElse(True)
    ParsedArchiveExpression(parsed.expression,parsed.mode.getOrElse(SearchMode.Hybrid),parsed.terms,candidateFilter)
  }

  /** The names of the terms of the text nodes that are not negated, in the tree's order, each as often as it stands. */
  private[chronicle] def positive(value: ArchiveExpression,negated: Boolean): List[String] = value match {
    case Text(text) => if(negated) Nil else List(text)
    case And(left,right) => positive(left,negated)++positive(right,negated)
    case Or(left,right) => positive(left,negated)++positive(right,negated)
    case Not(nested) => positive(nested,!negated)
    case _ => Nil
  }
  /** The places in `parsed.terms` of the terms that stand somewhere not negated, in the order of their first such
    * occurrence. */
  def positiveTerms(parsed: ParsedArchiveExpression): List[Int] = positive(parsed.expression,false).distinct.map(parsed.termIndex)
  /** The texts of those terms, each once. */
  def positiveTextOperands(parsed: ParsedArchiveExpression): List[String] = positiveTerms(parsed).map(index => parsed.terms(index).text).distinct
  def relevanceOrdered(query: ArchiveQuery,parsed: ParsedArchiveExpression): Boolean = query.preferRelevance && positiveTextOperands(parsed).nonEmpty

  private[chronicle] def predicate(field: ExpressionSyntax.Field): ArchivePredicate = field.name match {
    case "user" => ArchivePredicate.User(field.value)
    case "tag" | "tags" => ArchivePredicate.Tag(field.value)
    case "project" => ArchivePredicate.Project(field.value)
    case "branch" => ArchivePredicate.Branch(field.value)
    case "producer" => ArchivePredicate.Producer(field.value)
    case "model" => ArchivePredicate.Model(field.value)
    case "yolo-profile" => ArchivePredicate.YoloProfile(field.value)
    case "agent" => ArchivePredicate.Agent(field.value.toLowerCase(Locale.ROOT) match {
      case "main" => AgentKind.Main
      case "subagent" => AgentKind.Subagent
      case _ => field.valueLocation.invalid("invalid agent")
    })
    case "format" => ArchivePredicate.Format(SourceFormat.all.find(_.toString.toLowerCase(Locale.ROOT)==field.value.toLowerCase(Locale.ROOT)).getOrElse(field.valueLocation.invalid("invalid format")))
    case "status" => ArchivePredicate.Status(field.value.toLowerCase(Locale.ROOT) match {
      case "queued" => ArchiveStatus.Queued
      case "running" => ArchiveStatus.Running
      case "failed" => ArchiveStatus.Failed
      case "complete" => ArchiveStatus.Complete
      case "unscheduled" => ArchiveStatus.Unscheduled
      case _ => field.valueLocation.invalid("invalid status")
    })
    case "after" => ArchivePredicate.After(field.instant)
    case "before" => ArchivePredicate.Before(field.instant)
    case _ => field.location.invalid("unknown field")
  }

  private def candidateConjuncts(expression: ArchiveExpression): List[ArchiveExpression] = expression match {
    case And(left,right) => candidateConjuncts(left)++candidateConjuncts(right)
    case True => Nil
    case other => if(other.containsText) Nil else List(other)
  }
}
