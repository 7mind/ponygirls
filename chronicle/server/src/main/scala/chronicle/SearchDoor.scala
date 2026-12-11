package chronicle

import io.circe.{Decoder,DecodingFailure,HCursor}
import izumi.distage.model.definition.{Activation,Axis}
import scala.concurrent.duration.*

/** A process serves exactly one implementation of the session search port. */
object SearchDoor extends Axis {
  case object Legacy extends AxisChoiceDef
  case object Shared extends AxisChoiceDef

  private val legacyWord = "legacy"
  private val sharedWord = "shared"
  private def words: Map[String,AxisChoiceDef] = Map(legacyWord -> Legacy,sharedWord -> Shared)
  def activation(settings: Settings): Activation = Activation(SearchDoor -> settings.choice)

  sealed trait Settings {
    def choice: AxisChoiceDef
  }
  case object LegacyIndex extends Settings {
    def choice: AxisChoiceDef = Legacy
  }
  final case class SharedIndex(within: FiniteDuration) extends Settings {
    Check(within.length>0,"config","search index deadline must be positive")
    def choice: AxisChoiceDef = Shared
    def startLine: String = s"search index=$sharedWord indexDeadlineMs=${within.toMillis}"
  }

  private val invalidSection = "search must be an object"
  private val invalidIndex = s"""search.index must be "$legacyWord" or "$sharedWord""""
  private val maxDeadlineMs = Long.MaxValue / NANOSECONDS.convert(1L,MILLISECONDS)
  private val invalidDeadline = s"search.indexDeadlineMs must be an integer in 1..$maxDeadlineMs"
  private val missingDeadline = s"""search.indexDeadlineMs is required with search.index "$sharedWord""""
  val namedFailures: Set[String] = Set(invalidSection,invalidIndex,invalidDeadline,missingDeadline)

  def read(cursor: HCursor): Decoder.Result[Settings] = {
    val section=cursor.downField("search")
    val index=section.downField("index")
    val deadline=section.downField("indexDeadlineMs")
    for {
      _ <- Either.cond(section.focus.forall(_.isObject),(),DecodingFailure(invalidSection,section.history))
      choice <- index.focus.fold[Decoder.Result[AxisChoiceDef]](Right(Legacy))(_.asString.flatMap(words.get)
        .toRight(DecodingFailure(invalidIndex,index.history)))
      milliseconds <- deadline.focus.fold[Decoder.Result[Option[Long]]](Right(None))(_.asNumber.flatMap(_.toLong)
        .filter(ms => ms>0 && ms<=maxDeadlineMs).map(Some(_)).toRight(DecodingFailure(invalidDeadline,deadline.history)))
      settings <- if(choice==Legacy) Right(LegacyIndex) else milliseconds.map(ms => SharedIndex(ms.millis))
        .toRight(DecodingFailure(missingDeadline,deadline.history))
    } yield settings
  }
}
