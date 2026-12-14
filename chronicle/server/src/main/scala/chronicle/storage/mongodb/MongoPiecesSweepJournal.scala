package chronicle.storage.mongodb

import chronicle.{Check, PiecesSweep}
import chronicle.PiecesPreparationJournal.{Attempt, Key, Origin}
import com.mongodb.client.model.Filters
import ponygirls.mongodb.{Doc, Query, ReadUnit}
import ponygirls.retrieval.StageToken

/** Both sweep lanes use the preparation journal's keys, codec and debit rules. */
private[mongodb] object MongoPiecesSweepJournal {
  import MongoPiecesJournalDocs.*
  import PiecesSweep.{Position, PruneKey, Selected}

  private def ordered(p: Position): String = id(p.key, p.number)
  private def candidate(k: Key) = Keys.under(Keys.id(k.session), Keys.id(k.candidate))
  private val descending = Doc("_id" -> Doc.int(-1))

  def seek(unit: ReadUnit, after: Option[Position], through: Option[Position], limit: Int): Vector[Selected] = {
    val terms = Vector(Filters.eq(Open, true)) ++ after.map(p => Filters.gt("_id", ordered(p))) ++
      through.map(p => Filters.lte("_id", ordered(p)))
    val query = Query(Filters.and(terms*)).hinted(ByOpen.keys).sorted(ContentRows.ascending).limited(limit)
    collection.in(unit).all(query).map { row =>
      val a = attempt(row)
      Selected(Position.of(a), a.binding.origin)
    }
  }

  final class Writing(unit: SearchNative.Writing) {
    private val rows = unit.in(collection.name)

    def open(selected: Selected): Option[Attempt] = rows.get(ordered(selected.position)).map(attempt)
      .filter(a => a.open && a.binding.origin == selected.origin)

    def latest(key: Key): Attempt = rows.first(Query(candidate(key)).sorted(descending)).map(attempt)
      .getOrElse(throw chronicle.DomainError("internal", "open pieces checkpoint has no latest ordinal"))

    def isReplacement(a: Attempt, token: StageToken): Boolean = {
      val replacement = replacementKey(a.binding.origin == Origin.PublishedFill, token.version, token.incarnation)
      val query = Query(Filters.and(Filters.eq(Replacement, replacement), candidate(a.key))).hinted(ByReplacement.keys)
        .sorted(descending).projected(ContentRows.keyAlone)
      rows.first(query).exists(_.getString("_id").getValue == id(a.key, a.number))
    }

    private def membership(key: PruneKey) = key.candidate.fold(Keys.under(Keys.id(key.session)))(id =>
      Keys.under(Keys.id(key.session), Keys.id(id)))

    def next(key: PruneKey, after: Option[String]): Option[Attempt] = {
      val range = after.fold(membership(key))(id => Filters.and(membership(key), Filters.gt("_id", id)))
      rows.first(Query(range).hinted(ContentRows.ascending).sorted(ContentRows.ascending)).map(attempt)
    }

    def hasOpen(key: PruneKey): Boolean = {
      val query = Query(Filters.and(Filters.eq(Open, true), membership(key))).hinted(ByOpen.keys).projected(ContentRows.keyAlone)
      rows.first(query).nonEmpty
    }

    def remove(a: Attempt): Unit = unit.journalMutation {
      unit.admit(1L, collection.entries.toLong)
      Check(rows.delete(id(a.key, a.number)), "internal", "swept pieces preparation disappeared")
    }

    def settle(a: Attempt, keepLatest: Boolean, keepStage: Boolean): Unit = {
      if (keepLatest || keepStage) unit.journalMutation {
        val old = document(a)
        val retired = document(a.retired(keepStage))
        val changedKeys = Vector(Open, Visible, Replacement).count(field => old.get(field) != retired.get(field))
        unit.admit(1L, collection.entries.toLong + changedKeys)
        rows.put(retired)
      } else remove(a)
    }
  }
}
