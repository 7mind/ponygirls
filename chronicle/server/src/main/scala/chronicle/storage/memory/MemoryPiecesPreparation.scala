package chronicle.storage.memory

import chronicle.{Check,PiecesSweep}
import chronicle.PiecesPreparationJournal.*
import scala.collection.immutable.{TreeMap,TreeSet}
import ponygirls.retrieval.Incarnation
import ponygirls.retrieval.MemoryRetrieval.{Cell,Joint}

private[memory] object MemoryPiecesPreparation {
  import PiecesSweep.{AnchorPosition,Position}
  private val firstCandidate=new java.util.UUID(0,0)

  private final case class Replacement(fill: Boolean,version: String,life: Incarnation)
  private object Replacement {
    def of(a: Attempt): Option[Replacement] = a.stage.map(t => Replacement(a.binding.origin==Origin.PublishedFill,t.version,t.incarnation))
  }
  final class Candidate private (private val visible: TreeMap[Int,Attempt],private val inert: TreeMap[Int,Attempt],
    private val anchors: Map[Replacement,Attempt]) {
    private def lastInert: Option[Attempt] = inert.lastOption.filter((n,_) => visible.lastOption.forall(_._1<n)).map(_._2)
    def history: Vector[Attempt] = visible.valuesIterator.toVector ++ lastInert
    def latest: Option[Attempt] = lastInert.orElse(visible.lastOption.map(_._2))
    def replacement(fill: Boolean,version: String,life: Incarnation): Option[Attempt] = anchors.get(Replacement(fill,version,life))
    def record(a: Attempt,replaced: Option[Attempt]): Candidate = {
      val oldMarker=latest.filter(old => old.state==chronicle.PiecesPreparationJournal.State.Abandoned && old.number<a.number)
      val base=visible -- oldMarker.iterator.map(_.number) -- replaced.iterator.map(_.number)
      new Candidate(base.updated(a.number,a),inert -- replaced.iterator.map(_.number),
        Replacement.of(a).fold(anchors)(r => anchors.updated(r,a)))
    }
    def settle(a: Attempt,last: Boolean,keepStage: Boolean): Candidate = {
      val retired=a.retired(keepStage)
      val shown=if(last && !keepStage) visible.updated(a.number,retired) else visible-a.number
      val saved=if(keepStage) anchors.updated(Replacement.of(a).get,retired)
        else Replacement.of(a).fold(anchors)(r => if(anchors.get(r).contains(a)) anchors-r else anchors)
      new Candidate(shown,if(keepStage) inert.updated(a.number,retired) else inert,saved)
    }
    def removeAnchor(a: Attempt,keepOrdinal: Boolean): Candidate = {
      val replacement=Replacement.of(a).get
      val saved=if(anchors.get(replacement).contains(a)) anchors-replacement else anchors
      val shown=if(keepOrdinal) visible.updated(a.number,a.retired(false)) else visible
      new Candidate(shown,inert-a.number,saved)
    }
    def anchorPosition(n: Int): Option[AnchorPosition] = visible.get(n).flatMap(AnchorPosition.of)
    def prune(n: Int): Candidate = {
      val a=visible(n)
      Check(a.receipt.nonEmpty || (a.state==chronicle.PiecesPreparationJournal.State.Abandoned && a.stage.isEmpty && a.description.isEmpty),
        "internal","cannot prune an open or stage-bearing pieces checkpoint")
      val retained=a.stage.fold(anchors)(_ => anchors -- Replacement.of(a).filter(r => anchors.get(r).contains(a)))
      new Candidate(visible-n,inert,retained)
    }
  }
  object Candidate { def empty: Candidate = new Candidate(TreeMap.empty,TreeMap.empty,Map.empty) }
  final case class State(candidates: Map[Key,Candidate],open: TreeMap[Position,Attempt],prunable: TreeSet[Position],
    stages: TreeMap[AnchorPosition,Attempt])
  object State { val empty: State = State(Map.empty,TreeMap.empty,TreeSet.empty,TreeMap.empty) }
}

private[memory] final class MemoryPiecesPreparation(joint: Joint,cell: Cell[MemoryPiecesPreparation.State]) extends Journal {
  import MemoryPiecesPreparation.Candidate
  import PiecesSweep.{AnchorPosition,Position,PruneKey,PruneResult,Selected}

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

  def nextAnchor(session: java.util.UUID,after: Option[AnchorPosition]): Option[(AnchorPosition,Attempt)] = {
    val start=AnchorPosition(Position(Key(session,MemoryPiecesPreparation.firstCandidate),Int.MaxValue),false,"",Long.MinValue)
    joint.get(cell).stages.iteratorFrom(after.getOrElse(start)).dropWhile((p,_) => after.contains(p))
      .nextOption().filter(_._1.row.key.session==session)
  }

  def removeAnchor(row: AnchorPosition,a: Attempt,keepOrdinal: Boolean): Unit = {
    val s=joint.get(cell)
    val kept=held(a.key).removeAnchor(a,keepOrdinal)
    val candidates=if(kept.latest.isEmpty) s.candidates-a.key else s.candidates.updated(a.key,kept)
    joint.set(cell,s.copy(candidates=candidates,stages=s.stages-row,prunable=if(keepOrdinal) s.prunable+row.row else s.prunable))
  }

  private def from(key: PruneKey): Position = Position(Key(key.session,key.candidate.getOrElse(MemoryPiecesPreparation.firstCandidate)),0)
  private def matches(key: PruneKey,p: Position): Boolean = p.key.session==key.session && key.candidate.forall(_==p.key.candidate)
  def pendingPrune(key: PruneKey): Boolean = {
    val s=joint.get(cell)
    s.prunable.iteratorFrom(from(key)).nextOption().exists(matches(key,_)) || hasOpen(key)
  }
  private def hasOpen(key: PruneKey): Boolean =
    joint.get(cell).open.iteratorFrom(from(key)).nextOption().exists((p,_) => matches(key,p))

  def prune(key: PruneKey,after: Option[Position]): PruneResult = {
    val s=joint.get(cell)
    val lower=from(key)
    val remaining=after.fold(s.prunable.iteratorFrom(lower))(p => s.prunable.iteratorFrom(p).dropWhile(_==p))
    remaining.nextOption().filter(matches(key,_)) match {
      case None =>
        val earlier=after.nonEmpty && s.prunable.iteratorFrom(lower).nextOption().exists(matches(key,_))
        if(earlier || hasOpen(key)) PruneResult.Deferred else PruneResult.Unchanged
      case Some(p) =>
        val candidate=held(p.key)
        val kept=candidate.prune(p.number)
        val candidates=if(kept.latest.isEmpty) s.candidates-p.key else s.candidates.updated(p.key,kept)
        joint.set(cell,s.copy(candidates=candidates,prunable=s.prunable-p,stages=s.stages -- candidate.anchorPosition(p.number)))
        PruneResult.Removed
    }
  }

  def record(a: Attempt,replaced: Option[Attempt]): Unit = {
    val row=held(a.key)
    Check(row.latest.forall(b => b.number!=a.number || b.open),"internal","cannot rewrite a settled pieces preparation")
    val s=joint.get(cell)
    val open=s.open -- replaced.iterator.map(Position.of)
    val oldMarker=row.latest.filter(b => b.state==State.Abandoned && b.stage.isEmpty && b.number<a.number)
    val stages=s.stages -- replaced.flatMap(AnchorPosition.of)
    joint.set(cell,s.copy(candidates=s.candidates.updated(a.key,row.record(a,replaced)),open=open.updated(Position.of(a),a),
      prunable=s.prunable -- oldMarker.iterator.map(Position.of),stages=AnchorPosition.of(a).fold(stages)(stages.updated(_,a))))
  }
  def switched(a: Attempt,receipt: Receipt): Unit = {
    val row=held(a.key)
    Check(row.latest.contains(a) && a.open,"internal","pieces switch receipt not recorded")
    val s=joint.get(cell)
    val committed=a.copy(receipt=Some(receipt))
    joint.set(cell,s.copy(candidates=s.candidates.updated(a.key,row.record(committed,None)),
      open=s.open-Position.of(a),prunable=s.prunable+Position.of(a),stages=AnchorPosition.of(a).fold(s.stages)(s.stages.updated(_,committed))))
  }
  def settle(a: Attempt,last: Boolean,keepStage: Boolean): Unit = {
    val s=joint.get(cell)
    val p=Position.of(a)
    val stages=AnchorPosition.of(a).fold(s.stages)(row => if(keepStage) s.stages.updated(row,a.retired(true)) else s.stages-row)
    joint.set(cell,s.copy(candidates=s.candidates.updated(a.key,held(a.key).settle(a,last,keepStage)),open=s.open-p,
      prunable=if(last && !keepStage) s.prunable+p else s.prunable,stages=stages))
  }
}
