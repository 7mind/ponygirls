package chronicle

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import distage.{Module,ModuleDef}
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.runtime.CheckedIO
import ponygirls.storage.Store
import ponygirls.testkit.CatsFixture
import scala.collection.immutable.SeqMap
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import EmbeddingChangeCount.{Destination,Lines,Missed,Moment,Outcome,Owner,Unselected}
import EmbeddingChangeCountCases.{fields,one,publishedBy}
import EmbeddingChangeReportModule.{Archive,Callbacks,ManualClock,Target}

abstract class EmbeddingChangeReportContract(choice: Store.AxisChoiceDef) extends ChronicleStoreSpec(choice) {
  protected val owners=List("a","b","c")
  protected val sources=List("c","a","a")
  protected def archive(config: Config)(run: (Config,List[UUID],Module) => Unit): Unit

  protected def report(cfg: Config,graph: Module): CheckedIO[EmbeddingChangeReport.Failure,Boolean] =
    ChronicleInjector().produceGet[EmbeddingChangeReport[CheckedIO]](graph,Store.activation(choice))
      .use(_.run(cfg.profile,EmbeddingResolution.declared(cfg,None).decision,0))

  private type Run = Callbacks => CheckedIO[EmbeddingChangeReport.Failure,Boolean]
  private def check(name: String)(body: (List[UUID],Run) => IO[Unit]): Unit = name in {
    (runtime: IORuntime,fixture: CatsFixture) => configured(defaultBound,fixture) { config =>
      archive(config) { (cfg,ids,inputs) =>
        def run(callbacks: Callbacks): CheckedIO[EmbeddingChangeReport.Failure,Boolean] = {
          val graph=EmbeddingChangeReportModule ++ inputs ++ new ModuleDef { make[Callbacks].fromValue(callbacks) }
          report(cfg,graph)
        }
        body(ids,run).unsafeRunSync()(using runtime)
      }
    }
  }

  check("each session is observed once in list order before the line of its owner, including empty owners") { (ids,run) =>
    val events=new ConcurrentLinkedQueue[Either[Moment,String]]()
    val callbacks=Callbacks({
      case m @ (Moment.Listed | Moment.Before(_) | Moment.Classed(_,_)) => events.add(Left(m)); ()
      case _ => ()
    },line => fields(line).get("owner").foreach(owner => events.add(Right(owner))))
    run(callbacks).map { answer =>
      val grouped=sources.zip(ids).groupMap(_._1)(_._2)
      val expected=owners.flatMap { owner =>
        grouped.getOrElse(owner,Nil).sortBy(_.toString).flatMap { id =>
          List(Left(Moment.Before(id)),Left(Moment.Classed(id,Outcome.Verified)))
        } :+ Right(owner)
      }
      assertEquals(answer,Right(true))
      assertEquals(events.asScala.toList,Left(Moment.Listed) :: expected)
    }
  }

  check("a timeout from the observer before a unit is a terminal refusal, not a missed session") { (_,run) =>
    val refusal=StorageFailure(StorageFailureClass.DeadlineExceeded,None,new IllegalStateException("observer"))
    val lines=new ConcurrentLinkedQueue[String]()
    val callbacks=Callbacks({ case Moment.Before(_) => throw refusal; case _ => () },line => { lines.add(line); () })
    run(callbacks).map { answer =>
      assert(answer.left.exists(_ eq refusal))
      assert(!lines.asScala.exists(line => fields(line).contains("owner")))
    }
  }

  check("a listed observer's refusal stays typed, but its defect fails the effect; neither starts a session") { (_,run) =>
    val refusal=StorageFailure(StorageFailureClass.DeadlineExceeded,None,new IllegalStateException("listed"))
    val defect=new IllegalStateException("listed")
    val begun=new ConcurrentLinkedQueue[UUID]()
    def header(cause: RuntimeException) = Callbacks({
      case Moment.Listed => throw cause
      case Moment.Before(id) => begun.add(id); ()
      case _ => ()
    },_ => ())
    for {
      refused <- run(header(refusal)).attempt
      failed <- run(header(defect)).attempt
    } yield {
      assert(refused.exists(_.left.exists(_ eq refusal)),s"expected a typed refusal, got $refused")
      assert(failed.left.exists(_ eq defect))
      assert(begun.isEmpty)
    }
  }

  check("a refusal printing an owner ends the report on that line with its original identity") { (_,run) =>
    val refusal=DomainError("invalid","report output")
    val printed=new ConcurrentLinkedQueue[String]()
    val callbacks=Callbacks(_ => (),line => {
      printed.add(line)
      if(fields(line).get("owner").contains(owners.head)) throw refusal
    })
    run(callbacks).attempt.map { result =>
      assert(result.exists(_.left.exists(_ eq refusal)),s"expected a typed refusal, got $result")
      assertEquals(fields(printed.asScala.last).get("owner"),Some(owners.head))
    }
  }

  check("a defect in the observer after a unit fails the underlying effect with its original cause") { (_,run) =>
    val defect=new IllegalStateException("observer")
    val callbacks=Callbacks({ case Moment.Classed(_,_) => throw defect; case _ => () },_ => ())
    run(callbacks).attempt.map(answer => assert(answer.left.exists(_ eq defect)))
  }
}

final class EmbeddingChangeReportDummyTest extends EmbeddingChangeReportContract(Store.Memory) {
  private def destination=Destination("next","next-space","test","[]",false)
  private val unselected=Unselected(0,0,0,0,0,0)
  protected def archive(cfg: Config)(run: (Config,List[UUID],Module) => Unit): Unit = {
    val ids=sources.map(_ => UUID.randomUUID())
    val selected=SeqMap.from(owners.map { owner =>
      owner -> Target(cfg.profile,true,sources.zip(ids).collect { case (`owner`,id) => id -> Outcome.Verified }.toMap)
    })
    run(cfg,ids,new ModuleDef { make[Archive].fromValue(Archive(destination,selected,unselected)) })
  }

  "an ordered archive supplies the owner order without imposing the dummy's own collation" in {
    (fixture: CatsFixture) => fixture.run(Fixtures.scopedConfig.use { cfg =>
      val order=List("z","a")
      val selected=SeqMap.from(order.map(owner => owner -> Target(cfg.profile,true,Map.empty)))
      val printed=new ConcurrentLinkedQueue[String]()
      val callbacks=Callbacks(_ => (),line => fields(line).get("owner").foreach(printed.add))
      val graph=EmbeddingChangeReportModule ++ new ModuleDef {
        make[Archive].fromValue(Archive(destination,selected,unselected))
        make[Callbacks].fromValue(callbacks)
      }
      report(cfg,graph).map { result =>
        assertEquals(result,Right(true))
        assertEquals(printed.asScala.toList,order)
      }
    }.timeout(defaultBound))
  }

  "the duration includes the owner lines but not totals, even on an incomplete count" in {
    (fixture: CatsFixture) => fixture.run(Fixtures.scopedConfig.use { cfg =>
      val id=UUID.randomUUID()
      val missed=Outcome.NotWalked(Missed.Lock)
      val held=Target(cfg.profile,true,Map(id -> missed))
      val clock=new ManualClock
      clock.advance(2.minutes)
      val spent=7.seconds
      val lines=new ConcurrentLinkedQueue[String]()
      val callbacks=Callbacks(_ => (),line => {
        lines.add(line)
        if(fields(line).contains("owner")) clock.advance(spent)
        else if(fields(line).contains("indexing")) clock.advance(1.minute)
      })
      val graph=EmbeddingChangeReportModule.overriddenBy(new ModuleDef {
        make[ManualClock].fromValue(clock)
        make[Archive].fromValue(Archive(destination,SeqMap("a" -> held),unselected))
        make[Callbacks].fromValue(callbacks)
      })
      report(cfg,graph).map { result =>
        assertEquals(result,Right(false))
        assertEquals(lines.asScala.last,Lines.last(List(Owner("a",cfg.profile,true,List(id)) -> List(missed)),spent.toSeconds))
      }
    }.timeout(defaultBound))
  }
}

final class EmbeddingChangeReportPostgresTest extends EmbeddingChangeReportContract(Store.Postgres) {
  protected def archive(config: Config)(run: (Config,List[UUID],Module) => Unit): Unit = PostgresAdapter.database(config) { store =>
    val ids=sources.zipWithIndex.map((owner,i) => publishedBy(store,owner,one(s"source-$i")))
    val resolution=EmbeddingResolution.declared(store.config,store.db.transaction(EmbeddingLedger.saved))
    val count=new EmbeddingChangeCount(store.db,store.config,resolution,Nil,EmbeddingChangeCount.once)
    run(store.config,ids,new ModuleDef { make[EmbeddingChangeCount].fromValue(count) })
  }
}
