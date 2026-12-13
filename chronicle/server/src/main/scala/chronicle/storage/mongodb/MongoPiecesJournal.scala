package chronicle.storage.mongodb

import chronicle.{Check, SessionProjection, StorageFailure, StorageFailureClass}
import chronicle.PiecesPreparationJournal.*
import com.mongodb.client.model.Filters
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoStore, Query}
import ponygirls.retrieval.{DescriptionToken, Incarnation, ManifestPin, StageToken}

private[mongodb] object MongoPiecesJournal {
  import MongoPiecesJournalDocs.*

  private def tooLarge(): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(UnitBounds.State), new IllegalArgumentException("pieces journal exceeds its unit bound"))
  private val descending = Doc("_id" -> Doc.int(-1))
  private class Reader(rows: SearchNative.CollectionReading) {
    private def candidate(key: Key) = Keys.under(Keys.id(key.session), Keys.id(key.candidate))
    final def latest(key: Key): Option[Attempt] = rows.first(Query(candidate(key)).sorted(descending)).map(attempt)
    final def openCount(key: Key): Int = {
      val query = Query(Filters.and(Filters.eq(Open, true), candidate(key))).hinted(ByOpen.keys)
      val size = rows.all(query.projected(ContentRows.keyAlone).limited(AttemptsPerCandidate + 1)).size
      if (size > AttemptsPerCandidate) tooLarge()
      size
    }
    final def replacement(key: Key, fill: Boolean, version: String, life: Incarnation): Option[Attempt] = {
      val same = replacementKey(fill, version, life)
      rows.first(Query(Filters.and(Filters.eq(Replacement, same), candidate(key))).hinted(ByReplacement.keys).sorted(descending)).map(attempt)
    }
    final def history(key: Key): Vector[Attempt] = {
      val result = Vector.newBuilder[Attempt]
      var remaining = MongoStore.DocumentBytes.toLong
      def keep(doc: BsonDocument): Unit = {
        remaining -= ContentRows.size(doc)
        if (remaining < 0L) tooLarge()
        result += attempt(doc)
      }
      val query = Query(Filters.and(Filters.eq(Visible, true), candidate(key))).hinted(ByVisible.keys).sorted(ContentRows.ascending)
      rows.foreach(query)(keep)
      rows.first(Query(candidate(key)).sorted(descending)).filterNot(_.getBoolean(Visible).getValue).foreach(keep)
      result.result()
    }
  }

  /** A snapshot witness; no write handle can be recovered from it. */
  final class Reading private[MongoPiecesJournal] (rows: SearchNative.CollectionReading) {
    private val reader = new Reader(rows)
    def history(key: Key): Vector[Attempt] = reader.history(key)
    def latest(key: Key): Option[Attempt] = reader.latest(key)
  }
  def read(unit: SearchNative.Reading): Reading = new Reading(unit.in(collection.name))

  def write(unit: SearchNative.Writing): Journal = {
    val rows = unit.in(collection.name)
    new Reader(rows) with Journal {
      private val ns = SessionProjection.piecesNamespace
      private def validate(a: Attempt): Unit = {
        val source = a.key.session.toString
        val indexed = a.binding.indexed
        Check(a.open && a.number > 0 && a.pairs >= 0 && a.appended.next >= 0 && a.checked >= 0 &&
          a.description.forall(d => indexed.exists(i => d == DescriptionToken(ns, source, i.incarnation, a.request))) &&
          a.stage.forall(s => indexed.exists(i => a.version.exists(v => s == StageToken(ns, source, i.incarnation, v, s.id)))),
          "internal", "invalid pieces preparation checkpoint")
      }
      private def update(a: Attempt, before: Option[Attempt], removes: Vector[Attempt]): Unit = {
        val row = document(a)
        if (ContentRows.size(row) > MongoStore.DocumentBytes) tooLarge()
        val entries = collection.entries + before.map { old =>
          val previous = document(old)
          Vector(Open, Visible, Replacement).count(field => previous.get(field) != row.get(field))
        }.getOrElse(0)
        unit.admit(1L + removes.size, entries.toLong + removes.size.toLong * collection.entries)
        if (before.isEmpty) rows.insert(row) else rows.put(row)
        removes.foreach(old => Check(rows.delete(id(old.key, old.number)), "internal", "replaced pieces checkpoint disappeared"))
      }
      def record(a: Attempt, replaced: Option[Attempt]): Unit = unit.journalMutation {
        validate(a)
        val previous = latest(a.key)
        val before = previous.filter(_.number == a.number)
        before match {
          case Some(old) =>
            Check(old.open && old.binding == a.binding && old.state == State.Preparing &&
              old.description.forall(a.description.contains) && old.stage.forall(a.stage.contains) && old.pairs <= a.pairs &&
              (old.appended.next < a.appended.next || old.appended == a.appended) && old.checked <= a.checked,
              "internal", "changed or settled pieces preparation checkpoint")
          case None =>
            Check(previous.fold(1L)(_.number.toLong + 1L) == a.number, "internal", "pieces preparation ordinal is not next")
        }
        replaced.foreach { old =>
          val reusable = a.stage.flatMap(t => replacement(a.key, a.binding.origin == Origin.PublishedFill, t.version, t.incarnation))
          Check(old.number < a.number && reusable.contains(old) && old.stage != a.stage, "internal", "pieces replacement anchor changed")
        }
        if (before.isEmpty && openCount(a.key) - replaced.count(_.open) >= AttemptsPerCandidate) tooLarge()
        val obsoleteMarker = previous.filter(old => old.number < a.number && old.state == State.Abandoned && old.stage.isEmpty && old.description.isEmpty)
        update(a, before, (replaced.toVector ++ obsoleteMarker).distinct)
      }
      def switched(a: Attempt, receipt: Receipt): Unit = unit.journalMutation {
        val matches = receipt match {
          case Receipt.Installed(pin) => a.state == State.Sealed && a.stage.exists(t => pin == ManifestPin(t.version, t.id))
          case Receipt.NotIndexed(_, _) => a.state == State.NotIndexable
        }
        Check(matches && a.open && latest(a.key).contains(a), "internal", "pieces switch receipt does not match the current checkpoint")
        update(a.copy(receipt = Some(receipt)), Some(a), Vector.empty)
      }
    }
  }
}
