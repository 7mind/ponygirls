package chronicle

import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.{Connection,DriverManager}
import java.time.Clock
import java.util.{Properties,UUID}
import java.util.concurrent.{ConcurrentHashMap,CountDownLatch}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.runtime.JdbcConnectionFactory
import scala.util.Using

final class PostgresAccountAdmissionTest extends AccountAdmissionContract {
  protected def fixture(extra: List[String])(run: Store => Unit): Unit = {
    PostgresAdapter.required()
    val initial=config(extra)
    val catalog=IndexProfileCatalog.current(initial)
    val changed=next(initial)
    val nextCatalog=IndexProfileCatalog.current(changed)
    val testClock=Clock.systemUTC()
    Fixtures.ownSchema(initial,catalog) { (schema,_) =>
      val observer=new Writes
      val atFence=new AtomicReference[Option[() => Unit]](None)
      val backends=new ConcurrentHashMap[Thread,Int]
      val connections=factory(schema,atFence,backends)
      Using.resources(Database.withFactory(initial,catalog,connections),Database.withFactory(changed,nextCatalog,connections)) { (db,deployed) =>
        db.initialize()
        val budget=new JobBudget(JobLimits.production,testClock)
        val seam=new PostgresSearchUnits(db,indexing,observer.seen)
        val accountUnits=new PostgresAccountUnits(db,() => seam)
        val owners=new PostgresOwnerMutations(accountUnits)
        run(new Store {
          val setup=initial
          val clock=testClock
          val accounts=accountUnits
          val mutations=owners
          def authFor(config: Config): Auth = Auth.over(accounts,mutations,config,budget,clock)
          val auth=authFor(initial)
          val archive=new PostgresArchive(db,initial)
          val port=seam
          val profile=SearchUnits.profile(catalog.preferred)
          val writes=observer
          def read[A](group: Option[UUID])(work: Reading[A]): A = seam.readJoined { (c,account,pieces,heads) =>
            val members=group.fold(Set.empty[String])(id => Sql.rows(c,"SELECT user_id FROM ch_members WHERE group_id=?",id)(_.getString(1)).toSet)
            work(account,members,pieces,heads)
          }
          def readerAtSnapshot(thread: Thread,snapshot: CountDownLatch): Unit = await(snapshot)
          def firstLegacyHold(group: UUID,invitation: UUID,step: LegacyStep): Unit = {
            def groupNowait(): Unit = db.transaction { c =>
              assert(Sql.one(c,"SELECT 1 FROM ch_groups WHERE id=? FOR UPDATE NOWAIT",group)(_ => true).contains(true))
            }
            def invitationNowait(): Unit = db.transaction { c =>
              assert(Sql.one(c,"SELECT 1 FROM ch_invites WHERE id=? FOR UPDATE NOWAIT",invitation)(_ => true).contains(true))
            }
            def held(attempt: => Unit): Unit = assertEquals(intercept[StorageFailure](attempt).failureClass,StorageFailureClass.LockTimeout)
            step match {
              case LegacyStep.InvitationHeld => held(invitationNowait()); groupNowait()
              case LegacyStep.GroupHeld => held(groupNowait()); invitationNowait()
              case other => fail(s"not a first lock: $other")
            }
          }
          def waitingForWriter(thread: Thread,winner: Thread,step: LegacyStep): Unit = {
            val expected=step match {
              case LegacyStep.GroupHeld => "SELECT 1 FROM ch_groups WHERE id=$1 AND owner=$2 FOR UPDATE"
              case LegacyStep.InvitationHeld => "SELECT group_id FROM ch_invites WHERE id=$1 AND target=$2 AND NOT accepted AND expires>now() FOR UPDATE"
              case other => fail(s"not a contended lock: $other")
            }
            val holder=backends.get(winner)
            assert(holder>0,"the winner must hold an active backend")
            val deadline=System.nanoTime()+UploadHooks.patience.toNanos
            def blocked: Boolean = Option(backends.get(thread)).filter(_>0).exists(pid => db.transaction { c =>
              Sql.one(c,"SELECT query,? = ANY(pg_blocking_pids(pid)) FROM pg_stat_activity WHERE pid=?",holder,pid) { r =>
                val statement=r.getString(1)
                r.getBoolean(2) && statement==expected
              }.contains(true)
            })
            var waiting=blocked
            while(!waiting && thread.isAlive && System.nanoTime()<deadline) { Thread.onSpinWait(); waiting=blocked }
            assert(waiting,s"the contender must wait on the winner at $step: $expected")
          }
          def beforeFence[A](run: => A)(pause: () => Unit): A = {
            atFence.set(Some(pause))
            try run finally atFence.set(None)
          }
          // Advance the database clock of this owned schema without changing an invitation row or its TTL.
          def expireInvitations(): Unit = db.transaction { c =>
            val hours=OwnerMutations.invitationHours+1
            Using.resource(c.createStatement())(_.execute(s"CREATE FUNCTION $schema.now() RETURNS timestamptz LANGUAGE SQL STABLE AS 'SELECT pg_catalog.transaction_timestamp() + interval ''$hours hours'''"))
            ()
          }
          def epoch: Long = db.transaction(SecurityEpoch.current)
          def underDefault[A](enabled: Boolean)(work: SearchUnits => A): A = {
            val config=initial.copy(indexingPolicy=initial.indexingPolicy.copy(defaultEnabled=enabled))
            // The namespace is already initialized. The PostgreSQL default belongs to the deployed handle.
            Using.resource(Database.withFactory(config,catalog,connections)) { handle =>
              work(new PostgresSearchUnits(handle,config.indexingPolicy,observer.seen))
            }
          }
          def deployNext(): Auth = {
            deployed.initialize()
            val units=new PostgresSearchUnits(deployed,indexing,observer.seen)
            val accounts=new PostgresAccountUnits(deployed,() => units)
            Auth.over(accounts,new PostgresOwnerMutations(accounts),changed,budget,clock)
          }
        })
      }
    }
  }

  private def factory(schema: String,atFence: AtomicReference[Option[() => Unit]],backends: ConcurrentHashMap[Thread,Int]): JdbcConnectionFactory =
    new JdbcConnectionFactory {
      def open(url: String,properties: Properties): Connection = {
        val options=new Properties(); options.putAll(properties); options.setProperty("currentSchema",s"$schema,pg_catalog,public")
        val c=DriverManager.getConnection(url,options)
        val pid=c.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID
        Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,raw) => {
          val args=Option(raw).getOrElse(Array.empty[AnyRef])
          // Every active DB unit has prepared a statement on its actual calling thread before it blocks.
          if(method.getName=="prepareStatement") backends.put(Thread.currentThread(),pid)
          val fenced=method.getName=="commit" && c.getTransactionIsolation==Connection.TRANSACTION_REPEATABLE_READ
          val answer=try method.invoke(c,args*) catch { case error: InvocationTargetException => throw error.getCause }
          if(fenced) atFence.getAndSet(None).foreach(_())
          if(method.getName=="close") backends.remove(Thread.currentThread())
          answer
        }).asInstanceOf[Connection]
      }
    }
}
