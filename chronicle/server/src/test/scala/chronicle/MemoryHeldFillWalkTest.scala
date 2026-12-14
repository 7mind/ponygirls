package chronicle

import java.util.UUID
import chronicle.storage.memory.{MemoryArchive,MemoryHeldFillWalk,MemoryPublications,OpaqueSealCursorFixture}

final class MemoryHeldFillWalkTest extends MemoryHeldWalkCases(MemoryPiecesPreparationFixture)
final class OpaqueSealCursorHeldFillWalkTest extends MemoryHeldWalkCases(OpaqueSealCursorFixture)
private abstract class MemoryHeldWalkCases(backend: PiecesPreparationContract.Backend) extends HeldFillWalkContract(backend) {
  def lane(a: SessionArchive): HeldFillWalk.Lane=new MemoryHeldFillWalk(a.asInstanceOf[MemoryArchive])
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture=storage.memory.MemoryMixedInstallFixture(a)
  protected def nativePointer(a: SessionArchive,id: UUID): Option[UUID]=storage.memory.MemoryMixedInstallFixture.pointer(a,id)
  protected def installForeign(f: PiecesPreparationContract.Fixture,plant: HeldMixedInstallFixture.ForeignInstall): Unit=HeldMixedInstallFixture.genericForeignInstall(f,plant)
  protected def postingPresent(a: SessionArchive,id: UUID): Boolean=storage.memory.MemoryMixedInstallFixture.posting(a,id)
  protected def generationRetired(a: SessionArchive,generation: UUID): Boolean=storage.memory.MemoryMixedInstallFixture.retired(a,generation)
  for(removeKey <- List(false,true)) test(s"unfenced source-row loss is found with its directory key removed=$removeKey") {
    fixture { f =>
      val ids=List(publish(f,3)._1,publish(f,2)._1).sortBy(_.toString)
      val id=ids.head; val archive=f.startTransitionProfile(next)._1.asInstanceOf[MemoryArchive]; val l=lane(archive)
      val h=HeldSearchVerifyContract.prepare(l.switch,id,8).asInstanceOf[HeldRestorePreparation.Outcome.Prepared]
      def saved=l.switch.read(id,None)(v => (v.journal.current,v.source.checkpoint(),v.journal.anchor(h.token.stage.incarnation,h.token.stage.version),
        v.index.stageStatus(h.token.stage),PiecesSwitch.point(v.index,id.toString)))
      val before=saved
      archive.locked {
        val field=classOf[MemoryArchive].getDeclaredFields.find(_.getName.endsWith("searchVerifyIds")).get; field.setAccessible(true)
        val directory=field.get(archive).asInstanceOf[scala.collection.immutable.TreeMap[String,(String,String)]]
        val sources=classOf[MemoryArchive].getDeclaredMethod("sources").invoke(archive).asInstanceOf[scala.collection.mutable.Map[(String,String),?]]
        assert(sources.remove(directory(id.toString)).nonEmpty); if(removeKey) field.set(archive,directory-id.toString)
      }
      assertEquals(scan(l),Map(id->HeldFillWalk.Result.UnfencedWork(id,HeldFillWalk.MissingAuthority.SourceRow),ids.last->HeldFillWalk.Result.Installed))
      assertEquals(saved,before)
    }
  }
  for(ordinary <- List(false,true)) test(s"contended memory ${if(ordinary) "ordinary fill" else "directory seek"} refuses without waiting") {
    fixture { f =>
      val id=publish(f,2)._1; val archive=f.archive.asInstanceOf[MemoryArchive]; val l=lane(archive)
      var peer=Option.empty[java.util.concurrent.Future[Option[StorageFailureClass]]]
      try archive.locked {
        val (thread,task)=UploadHooks.started("contended-held-walk") {
          try { if(ordinary) l.ordinary(id) else l.seek(None,1); None } catch { case e: StorageFailure => Some(e.failureClass) }
        }; peer=Some(task)
        assert(UploadHooks.await(task.isDone || archive.waitingForLock(thread))); assert(task.isDone)
        assertEquals(UploadHooks.outcome(task),Some(StorageFailureClass.ConflictWithWriter))
      } finally peer.foreach(UploadHooks.outcome(_))
    }
  }
  test("each ordinary fill borrow still yields if contention begins after the owner lookup") {
    fixture { f =>
      val (id,_)=publish(f,2); val archive=f.archive.asInstanceOf[MemoryArchive]
      val ordinary=storage.memory.WalkBorrowFixture(archive,id,PiecesPreparationContract.Owner)
      val g=f.archive.session(PiecesPreparationContract.Owner,id).view.generationId.get
      val k=PiecesPreparationJournal.Key(id,g)
      val calls=List[() => Unit](() => ordinary.read(_ => ()),() => ordinary.unit(_ => ()),() => ordinary.finish(_ => ()),() => { ordinary.observe(k,0); () })
      calls.foreach { call =>
        var peer=Option.empty[java.util.concurrent.Future[Option[StorageFailureClass]]]
        try archive.locked {
          val (thread,task)=UploadHooks.started("contended-held-ordinary-borrow") {
            try { call(); None } catch { case e: StorageFailure => Some(e.failureClass) }
          }; peer=Some(task)
          assert(UploadHooks.await(task.isDone || archive.waitingForLock(thread))); assert(task.isDone)
          assertEquals(UploadHooks.outcome(task),Some(StorageFailureClass.ConflictWithWriter))
        } finally peer.foreach(UploadHooks.outcome(_))
      }
    }
  }
  def dropPosting(a: SessionArchive,id: java.util.UUID): Unit = {
    val archive=a.asInstanceOf[MemoryArchive]; archive.locked {
      val published=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
      assert(published.entries.remove(id).nonEmpty)
    }
  }
  def rawClearPointer(a: SessionArchive,id: java.util.UUID): Unit = {
    val archive=a.asInstanceOf[MemoryArchive]
    archive.locked {
      val published=classOf[MemoryArchive].getDeclaredMethod("published").invoke(archive).asInstanceOf[scala.collection.mutable.Map[java.util.UUID,?]]
      assert(published.remove(id).isDefined)
    }
  }
}

package storage.memory {
  /** The very lane selected after the walk's materialized owner lookup. Each operation
    * must still try admission anew rather than inheriting the lookup's (now released) lock. */
  private[chronicle] object WalkBorrowFixture {
    def apply(a: MemoryArchive,id: UUID,owner: String): PiecesFill.Lane=new MemoryPiecesFill(a,id,owner)
  }
}
