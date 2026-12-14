package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.std.Hotswap
import cats.effect.unsafe.implicits.global
import chronicle.{AccountFixtures, Auth, DomainError, Fixtures as ProductFixtures, Identity, IndexProfileCatalog, JobBudget, JobLimits, PostgresArchive, PostgresLifecycle, ReadBudget}
import chronicle.api.{ClientEnvelope, Operation, Result, Scope}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.auth.mongodb.MongoAccountTransferData
import ponygirls.mongodb.{ServerSuite, TestDatabase}

final class PostgresToMongoAuthorityTest extends ServerSuite {
  private def deployment(source: Inputs, indexingDefault: Boolean): MongoTransfer.Deployment = {
    val b = source.binding
    MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
      b.adoption, b.policy, source.declaration.users, source.keyId, indexingDefault, source.declaration.profiles)
  }

  /** Authority kinds only, with the extra family list replaced by none. This is not the normal transfer entrance:
    * the installed registry family requires an OwnerTarget for every staged User. */
  private def openAuthorityOnly(db: TestDatabase, source: Inputs, indexingDefault: Boolean): Resource[IO, MongoTransfer] =
    MongoTransfer.open(db.endpoint, ServerSuite.Limits, deployment(source, indexingDefault), Wide, families = Vector.empty)

  database.test("the authority-only frozen PostgreSQL slice survives native MongoDB import with no extra families") { mongo =>
    postgres { config =>
      started(config) { db =>
        val auth = new Auth(db, config)
        val (_, owner) = AccountFixtures.session(auth, "a")
        val issued = auth.mutate(owner, ClientEnvelope(UUID.randomUUID(), Operation.MintToken("for transfer", List(Scope.Read))))
          .asInstanceOf[Result.Token].result.token.id
        auth.mutate(owner, ClientEnvelope(UUID.randomUUID(), Operation.RevokeToken(issued)))
        db.transaction { c =>
          IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy).setChoice("a", IndexingChoice.Disable)
        }
      }
      val disabled = config.copy(users = config.users.map(_.copy(enabled = false)))
      started(disabled) { db =>
        val source = inputs(disabled, db)
        openAuthorityOnly(mongo, source, config.indexingPolicy.defaultEnabled).use { target => for {
          empty <- pristine(target)
          slice <- capture(db, source.binding, empty.head.target, Authority)
          _ <- IO {
            assert(slice.rows(Kind.User).nonEmpty && slice.rows(Kind.User).forall {
              case row: Record.User => !row.enabled
              case _ => false
            })
            Vector(Kind.Token, Kind.Mutation, Kind.Preference).foreach(k => assert(slice.rows(k).nonEmpty, s"missing retained $k"))
          }
          staged <- copy(target, slice, Wide)
          _ <- fill(target, slice.reservation, Wide, staged)
          _ <- verify(target, slice, Single)
        } yield () }.unsafeRunSync()
      }
    }
  }

  private def promoteWithRecovery(mongo: TestDatabase, slice: Slice, copied: Progress, initial: MongoTransfer,
    reopen: IO[MongoTransfer], arm: MongoTransfer.Step => Unit): IO[Verified] = {
    val r = slice.reservation
    val finalGroup = MongoTransferStage.id(key(slice.rows(Kind.Group).last))
    def beforeMember(t: MongoTransfer, at: Progress): IO[Progress] = IO.defer {
      val reached = at.phase match {
        case Phase.Link(p) =>
          val pos = MongoTransferControl.position(p)
          pos.promoting && pos.last == finalGroup
        case _ => false
      }
      if (reached) IO.pure(at)
      else if (at.sequence.value >= 512) IO.raiseError(new AssertionError("member promotion not reached"))
      else t.fill(r, at, Wide).flatMap(e => beforeMember(t, e.next))
    }
    def interrupted(work: IO[JournalEntry]): IO[Unit] = work.attempt.map {
      case Left(TransferFailure(Refusal.Interrupted, _, _)) => ()
      case Left(other) => throw other
      case _ => fail("expected interrupted member promotion")
    }
    val reader = mongo.store()
    val collection = Sharing.members.name
    for {
      _ <- IO {
        val products = MongoTransferAuthority.collections.map(_.name) ++ MongoAccountTransferData.catalogue.keys
        products.foreach(name => assert(mongo.rows(name).isEmpty, s"copy promoted $name"))
      }
      at <- beforeMember(initial, copied)
      head <- IO.blocking(reader.read(_.head))
      _ <- IO(arm(MongoTransfer.Step.Products))
      _ <- interrupted(initial.fill(r, at, Wide))
      afterAbort <- reopen
      abandoned <- afterAbort.committed(r, at.sequence)
      rolledBack <- afterAbort.journal(r)
      _ <- IO {
        assertEquals(abandoned, None)
        assertEquals(rolledBack, at)
        assertEquals(reader.read(_.head), head)
        assert(mongo.rows(collection).isEmpty)
      }
      _ <- IO(arm(MongoTransfer.Step.Link))
      _ <- interrupted(afterAbort.fill(r, at, Wide))
      fresh <- reopen
      saved <- fresh.committed(r, at.sequence).map(_.getOrElse(fail("member receipt missing after reopen")))
      durable <- fresh.journal(r)
      _ <- IO {
        assertEquals(durable, saved.next)
        assertEquals(saved.next.sequence, at.sequence.next)
        assertEquals(reader.read(_.head), head + 1)
        assertEquals(mongo.rows(collection).size, 1)
      }
      replay <- fresh.fill(r, at, Wide)
      _ <- IO {
        assertEquals(replay, saved)
        assertEquals(reader.read(_.head), head + 1)
        assertEquals(mongo.rows(collection).size, 1)
      }
      _ <- fill(fresh, r, Wide, durable)
      verified <- verify(fresh, slice, Single)
    } yield verified
  }

  database.test("default MongoDB import retains PostgreSQL credentials, membership and disabled-user denial") { mongo =>
    postgres { original =>
      val memberId = "b&"
      val disabledId = "b/"
      val config = original.copy(users = original.users.map {
        case u if u.id == "b" => u.copy(id = memberId)
        case u if u.id == "c" => u.copy(id = disabledId)
        case u => u
      })
      val payload = ProductFixtures.snapshot()
      val (browser, bearer, tokenId, disabledBearer, group, session) = started(config) { db =>
        val auth = new Auth(db, config)
        val (_, owner) = AccountFixtures.session(auth, "a")
        val (browser, member) = AccountFixtures.session(auth, "b")
        val (_, disabled) = AccountFixtures.session(auth, "c")
        def mutate(actor: Identity, operation: Operation): UUID =
          auth.mutate(actor, ClientEnvelope(UUID.randomUUID(), operation)).asInstanceOf[Result.Mutation].receipt.entityId.get
        def mint(actor: Identity) = auth.mutate(actor, ClientEnvelope(UUID.randomUUID(), Operation.MintToken("for transfer", List(Scope.Read))))
          .asInstanceOf[Result.Token].result
        val group = mutate(owner, Operation.CreateGroup("transfer sharing"))
        mutate(owner, Operation.CreateGroup("second group"))
        Vector(member, disabled).foreach { reader =>
          val invite = mutate(owner, Operation.Invite(group, reader.user.id))
          mutate(reader, Operation.AcceptInvite(invite, true))
        }
        val issued = mint(member)
        val other = mint(disabled)
        val otherSecret = other.secret.get
        assert(auth.bearer(otherSecret).user.id == disabledId)
        (browser, issued.secret.get, issued.token.id, otherSecret, group, new PostgresArchive(db, config).ingest("a", payload).sessionId)
      }
      val disabled = config.copy(users = config.users.map(u => u.copy(enabled = u.id != disabledId)))
      started(disabled) { db =>
        val pg = new Auth(db, disabled)
        val expectedGroups = pg.groups(pg.browser(browser))
        assert(expectedGroups.groups.exists(g => g.id == group && g.ownerId == "a"))
        assertEquals(intercept[DomainError](pg.bearer(disabledBearer)).code, "unauthorized")
        val archive = new PostgresArchive(db, disabled)
        val expected = archive.messages(memberId, session, 0, 10, None, ReadBudget.unrestricted)
        assert(expected.messages.nonEmpty)
        val pgDenied = intercept[DomainError](archive.messages(disabledId, session, 0, 10, None, ReadBudget.unrestricted)).code
        val source = inputs(disabled, db)
        val armed = new AtomicReference[Option[MongoTransfer.Step]](None)
        val fault = new MongoTransfer.Seam {
          override def after(step: MongoTransfer.Step): Unit = {
            val next = armed.get()
            if (next.contains(step) && armed.compareAndSet(next, None)) throw TransferFailure(Refusal.Interrupted)
          }
        }
        val open = MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment(source, disabled.indexingPolicy.defaultEnabled), Wide, fault)
        Hotswap.create[IO, MongoTransfer].use { handles =>
          val reopen = handles.swap(open)
          val prepared = for {
            target <- Resource.eval(reopen)
            empty <- Resource.eval(pristine(target))
            slice <- MongoTransferSearchAdmissionPair.capture(db, source.binding, empty.head.target, disabled.indexingPolicy.defaultEnabled)
          } yield (target, slice)
          prepared.use { (target, slice) => for {
            _ <- IO {
              assert(slice.rows(Kind.User).exists { case u: Record.User => u.id == disabledId && !u.enabled; case _ => false })
              assert(slice.rows(Kind.Member).contains(Record.Member(group, disabledId)))
              Vector(Kind.AdmissionAccount, Kind.AdmissionMember).foreach(k => assert(slice.rows(k).nonEmpty, s"missing actual $k"))
            }
            staged <- copy(target, slice, Wide)
            verified <- promoteWithRecovery(mongo, slice, staged, target, reopen, step => armed.set(Some(step)))
            fresh <- reopen
            // This is a slice, not evidence to retire PostgreSQL. Only the fixture supplies this matching witness.
            _ <- fresh.complete(verified, Retirement(slice.reservation, verified, UUID.randomUUID()), None)
            _ <- IO.blocking {
              val store = mongo.store()
              val storage = new MongoStorage(store, disabled, IndexProfileCatalog.current(disabled), Limits.production, UnitSeam.none)
              val auth = Auth.over(storage.accounts, storage.mutations, disabled, new JobBudget(JobLimits.production, storage.accountClock), storage.accountClock)
              val identity = auth.bearer(bearer)
              assertEquals(identity.user.id, memberId)
              assertEquals(identity.token.map(_.id), Some(tokenId))
              assertEquals(identity.user.scopes, List(Scope.Read))
              assertEquals(auth.groups(auth.browser(browser)), expectedGroups)
              assertEquals(intercept[DomainError](auth.bearer(disabledBearer)).code, "unauthorized")
              // Lay out only the fixture's empty content collections, not a startup that might reseed authority.
              (ContentPorts.collections :+ JobDocs.collection).foreach(c => store.direct.ensure(c.name, c.indexes))
              val targetSession = storage.ingest("a", payload).sessionId
              assertEquals(storage.messages(memberId, targetSession, 0, 10, None, ReadBudget.unrestricted), expected)
              assertEquals(intercept[DomainError](storage.messages(disabledId, targetSession, 0, 10, None, ReadBudget.unrestricted)).code, pgDenied)
            }
          } yield () }
        }.unsafeRunSync()
      }
    }
  }
}
