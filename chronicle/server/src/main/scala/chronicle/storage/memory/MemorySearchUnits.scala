package chronicle.storage.memory

import chronicle.*
import java.time.Clock
import ponygirls.retrieval.{AdmissionEdge,CollectionBacklog,ManifestCollection,MemoryRetrieval,RetrievalReads,RetrievalUnit}

private[chronicle] final class MemorySearchUnits private[memory] (archive: MemoryArchive,profile: IndexProfile,clock: Clock,
    state: MemorySearchUnits.State,afterMutation: (String,String) => Unit,decoratePieces: RetrievalUnit => RetrievalUnit) extends SearchUnits {
  import MemoryRetrieval.Joint
  import state.{policy,rows}
  private val pieces=MemoryRetrieval.manifest(SessionProjection.piecesNamespace,Some(SearchUnits.profile(profile)),SearchPolicy.candidatesPerLeg,rows,() => clock.instant(),Some(policy))
  private[memory] val publicationProfile=SearchUnits.profile(profile)
  private val heads=MemoryRetrieval.manifest(SessionProjection.headsNamespace,None,SearchPolicy.candidatesPerLeg,rows,() => clock.instant(),Some(policy))
  private def piecesView(joint: Joint): RetrievalUnit = decoratePieces(joint.view(pieces))
  private def refresh(joint: Joint): Unit = joint.set(policy,archive.searchManifestPolicy)

  def read[A](work: (AccountReading,RetrievalReads,RetrievalReads) => A): A =
    readJoined((_,account,pieces,heads) => work(account,pieces,heads))
  private[chronicle] def readJoined[A](work: (MemoryArchive,AccountReading,RetrievalReads,RetrievalReads) => A): A =
    readJoinedUsing(this,() => ()) { (selected,account,joint,scope) =>
      work(archive,account,scope.reads(selected.piecesView(joint)),scope.reads(joint.view(selected.heads)))
    }

  private[memory] def readManifestJoined[A](beforeFence: () => Unit)(work: (MemoryArchive,RetrievalReads,
      PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt]) => A): A =
    readJoinedUsing(archive.publicationSearchUnits,beforeFence) { (selected,_,joint,scope) =>
      val journal=new MemoryPiecesPreparation(joint,state.preparation)
      work(archive,scope.reads(selected.piecesView(joint)),journal.history)
    }

  private[memory] def readArchiveJoined[A](beforeFence: () => Unit)(work: (MemoryArchive,RetrievalReads,RetrievalReads,
      PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt]) => A): A =
    readJoinedUsing(archive.publicationSearchUnits,beforeFence) { (selected,_,joint,scope) =>
      val journal=new MemoryPiecesPreparation(joint,state.preparation)
      work(archive,scope.reads(selected.piecesView(joint)),scope.reads(joint.view(selected.heads)),journal.history)
    }

  private[memory] def readServingJoined[A](beforeFence: () => Unit)(work: (MemoryArchive,RetrievalReads,RetrievalReads,
      PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt],MemoryManifestPublicationAuthority.Restore) => A): A =
    readJoinedUsing(archive.publicationSearchUnits,beforeFence) { (selected,_,joint,scope) =>
      val pieces=scope.reads(selected.piecesView(joint))
      val ordinary=new MemoryPiecesPreparation(joint,state.preparation)
      work(archive,pieces,scope.reads(joint.view(selected.heads)),k => { pieces.layout; ordinary.history(k) },
        id => new HeldRestoreJournal.Reader {
          private val row=new MemoryHeldRestoreJournal(joint,state.heldRestore,id,() => { pieces.layout; () })
          export row.{current,anchor}
        })
    }

  private def readJoinedUsing[A](selected: => MemorySearchUnits,beforeFence: () => Unit)
      (work: (MemorySearchUnits,AccountReading,Joint,SearchUnitsViews.Scope) => A): A = {
    val (answer,observed)=archive.committed {
      archive.accounts.read { account =>
        val observed=archive.searchIndexingEpoch
        // The archive's deployment can change at start; pick its pieces handle under the same lock as standing.
        val handle=selected
        val answer=rows.unit { joint =>
          refresh(joint)
          SearchUnitsViews.scoped(scope => work(handle,scope.readAccount(account),joint,scope))
        }
        (answer,observed)
      }
    }
    beforeFence()
    Check(archive.indexing()==observed,"unavailable",AccessEpochs.indexingChanged)
    answer
  }

  def write[A](work: (AccountUnit,RetrievalUnit,RetrievalUnit) => A): A =
    writeJoined((_,account,pieces,heads) => work(account,pieces,heads))
  private[chronicle] def writeJoined[A](work: (MemoryArchive,AccountUnit,RetrievalUnit,RetrievalUnit) => A): A = archive.committed {
    // The account row undo and the archive undo enclose Rows.unit. The joint exit (which can refuse even if
    // work returned) is their last action; nothing can refuse after the retrieval root has switched.
    def writeFact(scoped: ScopedJoint,fact: AccountAdmission.Fact): Unit = {
      val (joint,scope)=scoped
      scope.mutate {
        val (pieces,heads)=views(joint,scope)
        fact.write(pieces); fact.write(heads)
      }
    }
    archive.accounts.joined[ScopedJoint,A](scopedRows)(scoped => refresh(scoped._1),writeFact) { (account,scoped) =>
      val (joint,scope)=scoped
      refresh(joint)
      val (pieces,heads)=views(joint,scope)
      work(archive,scope.writeAccount(account),pieces,heads)
    }
  }

  private[chronicle] def writePublicationJoined[A](work: (PublicationPieces,AccountReading,RetrievalUnit,RetrievalUnit,PiecesPreparationJournal.Journal) => A): A =
    archive.committed {
      archive.accounts.read { account =>
        scopedRows { (joint,scope) =>
          refresh(joint)
          val (pieces,heads)=views(joint,scope)
          work(archive.publicationPieces,scope.readAccount(account),pieces,heads,new MemoryPiecesPreparation(joint,state.preparation))
        }
      }
    }

  private[memory] def switchPublicationJoined[A](work: (RetrievalUnit,PiecesPreparationJournal.Journal) => A): A =
    archive.committed {
      archive.undoArchive {
        archive.accounts.read { _ =>
          scopedRows { (joint,scope) =>
            refresh(joint)
            val (pieces,_)=views(joint,scope)
            work(pieces,new MemoryPiecesPreparation(joint,state.preparation))
          }
        }
      }
    }

  private[memory] def switchPublicationJoined[A](id: java.util.UUID)(work: (RetrievalUnit,PiecesPreparationJournal.Journal,HeldRestoreJournal.Reader) => A): A =
    archive.committed { archive.undoArchive { archive.accounts.read { _ =>
      heldRestoreUnit(id)((index,ordinary,_,restore) => work(index,ordinary,restore))
    }}}

  private[memory] def observePublicationJoined[A](work: (RetrievalReads,PiecesPreparationJournal.Journal) => A): A =
    archive.committed {
      archive.accounts.read { _ =>
        scopedRows { (joint,scope) =>
          work(scope.reads(piecesView(joint)),new MemoryPiecesPreparation(joint,state.preparation))
        }
      }
    }

  private[memory] def heldProofUnit[A](session: java.util.UUID)(work: (RetrievalReads,MemoryHeldPiecesJournal) => A): A =
    archive.admitHeldProof { scopedRows { (joint,scope) =>
      val read=scope.reads(piecesView(joint))
      // Checking the scoped layout is payload-free and shares this borrow's lifetime and thread guard.
      work(read,new MemoryHeldPiecesJournal(joint,state.heldProof,session,() => { read.layout; () }))
    }}

  /** Caller has already tried archive admission and selected this deployment under that lock. */
  private[memory] def heldRestoreUnit[A](id: java.util.UUID)(work: (RetrievalUnit,PiecesPreparationJournal.Journal,MemoryHeldPiecesJournal,MemoryHeldRestoreJournal) => A): A = scopedRows { (joint,scope) =>
    refresh(joint)
    val index=views(joint,scope)._1
    val check=() => { index.layout; () }
    work(index,new MemoryPiecesPreparation(joint,state.preparation),new MemoryHeldPiecesJournal(joint,state.heldProof,id,check),
      new MemoryHeldRestoreJournal(joint,state.heldRestore,id,check))
  }

  /** A source may be gone even from the archive directory. Both journals keep their own
    * ordered roots on the same joint store as their checkpoints, not a scan of all keys. */
  private[memory] def heldWorkIds(after: Option[java.util.UUID],limit: Int): List[java.util.UUID] = rows.unit { joint =>
    def page[A](root: scala.collection.immutable.TreeMap[java.util.UUID,A]) =
      after.fold(root.keysIterator)(k => root.keysIteratorFrom(k).dropWhile(_==k)).take(limit).toList
    page(joint.get(state.heldProof)) ++ page(joint.get(state.heldRestore).latest)
  }

  /** Archive admission and handle selection enclose this read. No policy refresh in observation. */
  private[memory] def observeHeldRestore[A](id: java.util.UUID)(work: (RetrievalReads,PiecesPreparationJournal.Journal,MemoryHeldPiecesJournal,MemoryHeldRestoreJournal) => A): A = scopedRows { (joint,scope) =>
    val index=scope.reads(piecesView(joint)); val check=() => { index.layout; () }
    work(index,new MemoryPiecesPreparation(joint,state.preparation),new MemoryHeldPiecesJournal(joint,state.heldProof,id,check),
      new MemoryHeldRestoreJournal(joint,state.heldRestore,id,check))
  }

  private[memory] def readCandidate[A](work: (PublicationPieces,RetrievalReads,
    PiecesPreparationJournal.Key => Option[PiecesPreparationJournal.Attempt]) => A): A = archive.committed {
    scopedRows { (joint,scope) =>
      work(archive.publicationPieces,scope.reads(piecesView(joint)),new MemoryPiecesPreparation(joint,state.preparation).latest)
    }
  }

  private[memory] def readForVerify[A](work: (RetrievalReads,RetrievalReads,
    PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt]) => A): A = scopedRows { (joint,scope) =>
    val journal=new MemoryPiecesPreparation(joint,state.preparation)
    // No refresh or write view: the joint reads the already committed root.
    work(scope.reads(piecesView(joint)),scope.reads(joint.view(heads)),journal.history)
  }

  private[memory] def readForHeldVerify[A](work: (RetrievalReads,PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt],
      java.util.UUID => MemoryHeldPiecesJournal,java.util.UUID => HeldRestoreJournal.Reader) => A): A = scopedRows { (joint,scope) =>
    val index=scope.reads(piecesView(joint)); val check=() => { index.layout; () }
    work(index,new MemoryPiecesPreparation(joint,state.preparation).history,
      id => new MemoryHeldPiecesJournal(joint,state.heldProof,id,check),
      id => new MemoryHeldRestoreJournal(joint,state.heldRestore,id,check))
  }

  /** The caller holds the archive lock and undo scope (also the account undo for owner units).
    * Neither admission changes nor detachment consult consent, so no policy refresh is needed. */
  private[memory] def writeOwner[A](work: PiecesPurge.Pending => A): A = scopedRows { (joint,scope) =>
    val pending=new PiecesPurge.Pending
    val answer=work(pending)
    pending.flush(views(joint,scope))
    answer
  }

  /** The start owns the archive lock and both undo scopes; committing the retrieval root is its last effect. */
  private[memory] def reconcileAdmission(enabled: Set[String],edges: Set[AdmissionEdge]): Unit = AccountAdmission.boundary {
    scopedRows { (joint,scope) =>
      val (pieces,heads)=views(joint,scope)
      AccountAdmission.reconcile(enabled,edges,pieces,heads)
    }
  }

  /** The sweep already tried and holds the archive lock; use the same cell as the product writers. */
  private[memory] def sweepJoined[A](work: (RetrievalUnit,MemoryPiecesPreparation) => A): A = scopedRows { (joint,scope) =>
    val (pieces,_)=views(joint,scope)
    work(pieces,new MemoryPiecesPreparation(joint,state.preparation))
  }

  private[chronicle] def collectIndexStep(namespace: PiecesCollection.Namespace): ManifestCollection = archive.committed {
    scopedRows { (joint,scope) =>
      val (pieces,heads)=views(joint,scope)
      val index=namespace match {
        case PiecesCollection.Namespace.Pieces => pieces
        case PiecesCollection.Namespace.Heads => heads
      }
      index.collectManifest(index.collectionCheckpoint)
    }
  }

  private[chronicle] def collectionBacklog(namespace: PiecesCollection.Namespace): CollectionBacklog = archive.committed {
    val index: Joint => RetrievalUnit = namespace match {
      case PiecesCollection.Namespace.Pieces => piecesView
      case PiecesCollection.Namespace.Heads => _.view(heads)
    }
    rows.unit(joint => index(joint).collectionBacklog)
  }

  private type ScopedJoint = (Joint,SearchUnitsViews.Scope)
  private def scopedRows[A](work: ScopedJoint => A): A = rows.unit { joint =>
    SearchUnitsViews.scoped(scope => work((joint,scope)))
  }

  private def views(joint: Joint,scope: SearchUnitsViews.Scope): (RetrievalUnit,RetrievalUnit) =
    (scope.writes(piecesView(joint),op => afterMutation(SessionProjection.piecesNamespace,op)),
      scope.writes(joint.view(heads),op => afterMutation(SessionProjection.headsNamespace,op)))
}

private[chronicle] object MemorySearchUnits {
  /** One state per archive; handles can have different deployment profiles, but do not own rows. */
  private[memory] final class State {
    import MemoryRetrieval.{ManifestPolicy,OwnerPolicy}
    private[MemorySearchUnits] val rows=new MemoryRetrieval.Rows
    private[MemorySearchUnits] val preparation=rows.cell(MemoryPiecesPreparation.State.empty)
    private[MemorySearchUnits] val heldProof=rows.cell(scala.collection.immutable.TreeMap.empty[java.util.UUID,(HeldPiecesWork.Row,Set[java.util.UUID])](using MemoryHeldRestoreJournal.keyOrder))
    private[MemorySearchUnits] val heldRestore=rows.cell(MemoryHeldRestoreJournal.empty)
    // Derived from the archive's preferences under its lock, at entry and on preference writes. Enablement
    // and groups are admission facts, not inputs to Manifest's consent check.
    private[MemorySearchUnits] val policy=rows.cell(ManifestPolicy(OwnerPolicy(false,0L),Map.empty))
  }
}
