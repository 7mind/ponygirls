package chronicle

import io.circe.{Decoder,DecodingFailure,HCursor}
import izumi.distage.model.definition.{Activation,Axis}
import ponygirls.storage.Store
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
  enum Scan(val word: String) {
    case Exact extends Scan("exact")
    case Approximate extends Scan("approximate")
  }
  final case class SharedIndex(within: FiniteDuration,scan: Scan) extends Settings {
    Check(within.length>0,"config","search index deadline must be positive")
    def choice: AxisChoiceDef = Shared
    def startLine: String = {
      val base=s"search index=$sharedWord indexDeadlineMs=${within.toMillis}"
      scan match {
        case Scan.Exact => base
        case Scan.Approximate => s"$base indexScan=${scan.word}"
      }
    }
  }

  private val invalidSection = "search must be an object"
  private val invalidIndex = s"""search.index must be "$legacyWord" or "$sharedWord""""
  private val maxDeadlineMs = Long.MaxValue / NANOSECONDS.convert(1L,MILLISECONDS)
  private val invalidDeadline = s"search.indexDeadlineMs must be an integer in 1..$maxDeadlineMs"
  private val missingDeadline = s"""search.indexDeadlineMs is required with search.index "$sharedWord""""
  private val invalidScan = s"""search.indexScan must be "${Scan.Exact.word}" or "${Scan.Approximate.word}""""
  private val memoryExact = "search.indexScan approximate is unsupported: the in-memory index ranks exactly"
  private val postgresOnly = "search.indexScan approximate requires storage: postgresql"
  private val nativeShared = s"search.index must be $sharedWord on the selected storage"
  val namedFailures: Set[String] = Set(invalidSection,invalidIndex,invalidDeadline,missingDeadline,invalidScan,memoryExact,postgresOnly,nativeShared)

  def read(cursor: HCursor,storage: Store.AxisChoiceDef): Decoder.Result[Settings] = {
    val section=cursor.downField("search")
    val index=section.downField("index")
    val deadline=section.downField("indexDeadlineMs")
    val scan=section.downField("indexScan")
    for {
      _ <- Either.cond(section.focus.forall(_.isObject),(),DecodingFailure(invalidSection,section.history))
      choice <- index.focus.fold[Decoder.Result[AxisChoiceDef]](Right(Legacy))(_.asString.flatMap(words.get)
        .toRight(DecodingFailure(invalidIndex,index.history)))
      milliseconds <- deadline.focus.fold[Decoder.Result[Option[Long]]](Right(None))(_.asNumber.flatMap(_.toLong)
        .filter(ms => ms>0 && ms<=maxDeadlineMs).map(Some(_)).toRight(DecodingFailure(invalidDeadline,deadline.history)))
      policy <- scan.focus.fold[Decoder.Result[Scan]](Right(Scan.Exact))(_.asString.flatMap(word => Scan.values.find(_.word==word))
        .toRight(DecodingFailure(invalidScan,scan.history)))
      _ <- Either.cond(choice==Shared || (storage!=Store.Mongo && storage!=Store.ClickHouse),(),DecodingFailure(nativeShared,index.history))
      settings <- if(choice==Legacy) Right(LegacyIndex) else milliseconds.map(ms => SharedIndex(ms.millis,policy))
        .toRight(DecodingFailure(missingDeadline,deadline.history))
      _ <- Either.cond(choice==Legacy || policy==Scan.Exact || storage==Store.Postgres,(),
        DecodingFailure(if(storage==Store.Memory) memoryExact else postgresOnly,scan.history))
    } yield settings
  }
}
