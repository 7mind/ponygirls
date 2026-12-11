package chronicle.storage.memory

import chronicle.{Check,PiecesSweep}
import chronicle.PiecesPreparationJournal.*
import scala.collection.immutable.TreeMap
import ponygirls.retrieval.Incarnation
import ponygirls.retrieval.MemoryRetrieval.{Cell,Joint}

private[memory] object MemoryPiecesPreparation {
  import PiecesSweep.Position

  private final case class Replacement(fill: Boolean,version: String,life: Incarnation)
  private object Replacement {
    def of(a: Attempt): Option[Replacement] = a.stage.map(t => Replacement(a.binding.origin==Origin.PublishedFill,t.version,t.incarnation))
  }
  final class Candidate private (private val visible: TreeMap[Int,Attempt],private val anchors: Map[Replacement,Attempt]) {
    def history: Vector[Attempt] = visible.valuesIterator.toVector
    def latest: Option[Attempt] = visible.lastOption.map(_._2)
    def replacement(fill: Boolean,version: String,life: Incarnation): Option[Attempt] = anchors.get(Replacement(fill,version,life))
    def record(a: Attempt,replaced: Option[Attempt]): Candidate = {
      val oldMarker=latest.filter(old => old.state==chronicle.PiecesPreparationJournal.State.Abandoned && old.number<a.number)
      val base=visible -- oldMarker.iterator.map(_.number) -- replaced.iterator.map(_.number)
      new Candidate(base.updated(a.number,a),Replacement.of(a).fold(anchors)(r => anchors.updated(r,a)))
    }
    def settle(a: Attempt,last: Boolean,keepStage: Boolean): Candidate = {
      val retired=a.retired(keepStage)
      val shown=if(last) visible.updated(a.number,retired) else visible-a.number
      val saved=if(keepStage) anchors.updated(Replacement.of(a).get,retired)
        else Replacement.of(a).fold(anchors)(r => if(anchors.get(r).contains(a)) anchors-r else anchors)
      new Candidate(shown,saved)
    }
  }
  object Candidate { def empty: Candidate = new Candidate(TreeMap.empty,Map.empty) }
  final case class State(candidates: Map[Key,Candidate],open: TreeMap[Position,Attempt])
  object State { val empty: State = State(Map.empty,TreeMap.empty) }
}

private[memory] final class MemoryPiecesPreparation(joint: Joint,cell: Cell[MemoryPiecesPreparation.State]) extends Journal {
  import MemoryPiecesPreparation.Candidate
  import PiecesSweep.{Position,Selected}

  private def held(key: Key): Candidate = joint.get(cell).candidates.getOrElse(key,Candidate.empty)
  def history(key: Key): Vector[Attempt] = held(key).history
  def latest(key: Key): Option[Attempt] = held(key).latest
  def openCount(key: Key): Int = history(key).count(_.open)
  def replacement(key: Key,fill: Boolean,version: String,life: Incarnation): Option[Attempt] = held(key).replacement(fill,version,life)

  def seek(after: Option[Position],through: Option[Position],limit: Int): Vector[Selected] = {
    val open=joint.get(cell).open
    val entries=after.fold(open.iterator)(p => open.iteratorFrom(p).dropWhile(_._1==p))
    val ordering=summon[Ordering[Position]]
    entries.takeWhile((p,_) => through.forall(ordering.gteq(_,p))).take(limit).map((p,a) => Selected(p,a.binding.origin)).toVector
  }
  def open(p: Position): Option[Attempt] = joint.get(cell).open.get(p)

  def record(a: Attempt,replaced: Option[Attempt]): Unit = {
    val row=held(a.key)
    Check(row.latest.forall(b => b.number!=a.number || b.open),"internal","cannot rewrite a settled pieces preparation")
    val s=joint.get(cell)
    val open=s.open -- replaced.iterator.map(Position.of)
    joint.set(cell,s.copy(candidates=s.candidates.updated(a.key,row.record(a,replaced)),open=open.updated(Position.of(a),a)))
  }
  def switched(a: Attempt,receipt: Receipt): Unit = {
    val row=held(a.key)
    Check(row.latest.contains(a) && a.open,"internal","pieces switch receipt not recorded")
    val s=joint.get(cell)
    joint.set(cell,s.copy(candidates=s.candidates.updated(a.key,row.record(a.copy(receipt=Some(receipt)),None)),open=s.open-Position.of(a)))
  }
  def settle(a: Attempt,last: Boolean,keepStage: Boolean): Unit = {
    val s=joint.get(cell)
    joint.set(cell,s.copy(candidates=s.candidates.updated(a.key,held(a.key).settle(a,last,keepStage)),open=s.open-Position.of(a)))
  }
}
