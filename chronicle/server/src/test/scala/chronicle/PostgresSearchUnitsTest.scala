package chronicle

import java.sql.Connection
import java.util.concurrent.CountDownLatch
import ponygirls.auth.{IndexingPreference,IndexingPreferenceSql,IndexingService}

final class PostgresSearchUnitsTest extends SearchUnitsContract {
  registerHeldMaintenance(fixtureWithHook)

  protected def fixture(run: JointStore => Unit): Unit = fixtureWithHook((_,_) => (),run)

  private def fixtureWithHook(afterMutation: (String,String) => Unit,run: JointStore => Unit): Unit = {
    PostgresAdapter.required()
    val config=Fixtures.config().copy(indexingPolicy=indexing)
    val catalog=IndexProfileCatalog.current(config)
    Fixtures.ownSchema(config,catalog) { (_,db) =>
      db.initialize()
      val postgres=new PostgresArchive(db,config)
      val accountUnits=new PostgresAccountUnits(db)
      val units=new PostgresSearchUnits(db,indexing,afterMutation)
      db.transaction(units.initialize)
      val seeded=seed(postgres,new PostgresOwnerMutations(accountUnits))
      run(new JointStore {
        def port: SearchUnits = units
        def accounts: AccountUnits = accountUnits
        def archive: SessionArchive = postgres
        val session: Session = seeded
        val profile=SearchUnits.profile(catalog.preferred)
        def read[A](work: Reader[A]): A = readOn(units)(work)
        def readFromAnotherHandle[A](work: Reader[A]): A = readOn(new PostgresSearchUnits(db,indexing))(work)
        def readOn[A](handle: PostgresSearchUnits)(work: Reader[A]): A = handle.readJoined { (c,account,pieces,heads) =>
          work(new Rows(c),account,pieces,heads)
        }
        def write[A](work: Writer[A]): A = units.writeJoined { (c,account,pieces,heads) =>
          OwnerTargets.read(c,owner,true)
          work(new Rows(c) with WritingRows {
            def switchRevision(): Unit =
              Check(Sql.exec(c,"UPDATE ch_sources SET revision=? WHERE id=?",session.previous,session.id)==1,"test","fixture head was not updated")
            def joinMember(): Unit = {
              val joining=new PostgresOwnerMutations.Owning(c,member,db,new PiecesPurge.Pending)
              joining.mutex(member)
              Check(joining.invitation(session.invitation).contains(session.group),"test","fixture invitation is not open")
              joining.accepted(session.invitation,session.group)
            }
          },account,pieces,heads)
        }
        class Rows(c: Connection) extends ReadingRows {
          def revision: Int = postgres.info(c,owner,session.id,None).revision
          def preference: IndexingPreference = IndexingPreferenceSql.store(c,IndexingService.Chronicle,indexing).get(owner)
          def memberJoined: Boolean = new PostgresOwnerMutations.Owning(c,member,db,new PiecesPurge.Pending).memberships(member)>0
        }
        def observerAtBoundary(thread: Thread,inSnapshot: CountDownLatch): Unit = await(inSnapshot)
        def pauseBeforeFence[A](work: Reader[A])(hold: () => Unit): A = read { (rows,account,pieces,heads) =>
          // Commit the preference change before the callback has sent its first statement.
          hold()
          work(rows,account,pieces,heads)
        }
      })
    }
  }
}
