package chronicle.storage.mongodb

import chronicle.{AccessEpochs, AccountReading, AccountUnit, Check, SearchPolicy, SearchUnits, SearchUnitsViews, SessionProjection}
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import ponygirls.retrieval.{RetrievalLayout, RetrievalProfile, RetrievalReads, RetrievalUnit}
import ponygirls.retrieval.mongodb.{MongoRetrieval, PreferenceDocuments, RetrievalLimits}

/** Dark assembly: the caller has prepared the retrieval store. No serving path selects these units. */
private[mongodb] final class MongoSearchUnits(storage: StorageUnits, accounts: MongoAccountUnits, val publicationProfile: RetrievalProfile,
    preferences: PreferenceDocuments, hooks: MongoSearchUnits.Hooks) extends SearchUnits {
  import MongoSearchUnits.Switches

  private def manifest(namespace: String, profile: Option[RetrievalProfile]): MongoRetrieval =
    new MongoRetrieval(namespace, profile, SearchPolicy.candidatesPerLeg, Some(preferences), RetrievalLimits.production, RetrievalLayout.Manifest)
  private val indexes = Vector(manifest(SessionProjection.piecesNamespace, Some(publicationProfile)), manifest(SessionProjection.headsNamespace, None))
  val admission = new MongoSearchAdmission(storage, this)

  def read[A](work: (AccountReading, RetrievalReads, RetrievalReads) => A): A =
    readJoined((_, account, pieces, heads) => work(account, pieces, heads))

  /** Reader-authorized delivery: close the snapshot before checking its epoch on a new one. All views are
    * confined to the thread and lifetime of the callback. */
  def readJoined[A](work: (SearchNative.Reading, AccountReading, RetrievalReads, RetrievalReads) => A): A = {
    val (answer, epoch) = storage.reading { unit =>
      val epoch = Epochs.indexing(unit)
      (readOn(unit)(work), epoch)
    }
    hooks.beforeFence()
    Check(storage.reading(Epochs.indexing) == epoch, "unavailable", AccessEpochs.indexingChanged)
    answer
  }

  /** An internal snapshot for candidate pages, journal witnesses and verification, not reader-authorized delivery. */
  def readForFill[A](work: (SearchNative.Reading, AccountReading, RetrievalReads, RetrievalReads) => A): A =
    storage.reading(readOn(_)(work))

  private def readOn[A](unit: ReadUnit)(work: (SearchNative.Reading, AccountReading, RetrievalReads, RetrievalReads) => A): A =
    accounts.joinReading(unit) { account =>
      SearchUnitsViews.scoped { scope =>
        SearchNative.reading(unit) { native =>
          work(native, scope.readAccount(account), scope.reads(indexes(0).reads(unit)), scope.reads(indexes(1).reads(unit)))
        }
      }
    }

  def write[A](work: (AccountUnit, RetrievalUnit, RetrievalUnit) => A): A =
    writeJoined(Switches.Pair)((_, account, pieces, heads) => work(account, pieces, heads))

  /** Native journal/archive writes declare their documents and index entries to this same unit, once, before writing.
    * All mutations and final authority checks must finish inside the joint callback. The native borrow has the same
    * lifetime and thread discipline as `readJoined`. */
  def writeJoined[A](switches: Switches)(work: (SearchNative.Writing, AccountUnit, RetrievalUnit, RetrievalUnit) => A): A =
    storage.writing { unit =>
      jointOn(unit, switches) { (scope, pieces, heads) =>
        val effects = MongoSearchAdmission.Effects.Joined(fact => scope.mutate { fact.write(pieces); fact.write(heads) })
        accounts.joinChanges(unit, effects) { (account, _) =>
          SearchNative.writing(unit, scope)(native => work(native, scope.writeAccount(account), pieces, heads))
        }
      }
    }

  def jointOn[A](unit: WriteUnit, switches: Switches)(work: (SearchUnitsViews.Scope, RetrievalUnit, RetrievalUnit) => A): A =
    MongoRetrieval.joint(unit, indexes, Map(SessionProjection.piecesNamespace -> switches.pieces, SessionProjection.headsNamespace -> switches.heads)) { views =>
      SearchUnitsViews.scoped { scope =>
        def view(at: Int): RetrievalUnit = scope.writes(views(at), op => hooks.afterMutation(indexes(at).namespace, op))
        work(scope, view(0), view(1))
      }
    }
}

private[mongodb] object MongoSearchUnits {
  final case class Switches(pieces: Int, heads: Int)
  object Switches {
    val Pair = Switches(1, 1)
    val Facts = Switches(0, 0)
  }
  final case class Hooks(afterMutation: (String, String) => Unit, beforeFence: () => Unit)
  object Hooks {
    val none = Hooks((_, _) => (), () => ())
  }
}
