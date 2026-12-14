package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{AccountFixtures, Auth}
import chronicle.api.{ClientEnvelope, Operation, Result, Scope}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.TransferPairSupport.*
import io.circe.Json
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.clickhouse.Engines

final class PostgresToClickHouseAuthorityTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound

  test("the frozen PostgreSQL authority slice survives ClickHouse native import") {
    postgres { initial =>
      val enabled = AccountFixtures.switchedOn(initial)
      val config = enabled.copy(accounts = enabled.accounts.map(a =>
        a.copy(signup = a.signup.copy(requireApproval = true), enrollment = a.enrollment.copy(enabled = true))))
      started(config) { db =>
        val auth = new Auth(db, config)
        val (session, owner) = AccountFixtures.session(auth, "a")
        val (_, member) = AccountFixtures.session(auth, "b")
        def mutate(actor: chronicle.Identity, op: Operation): Result = auth.mutate(actor, ClientEnvelope(UUID.randomUUID(), op))
        val group = mutate(owner, Operation.CreateGroup("transfer group")).asInstanceOf[Result.Mutation].receipt.entityId.get
        val invite = mutate(owner, Operation.Invite(group, "b")).asInstanceOf[Result.Mutation].receipt.entityId.get
        mutate(member, Operation.AcceptInvite(invite, true))
        mutate(owner, Operation.Invite(group, "c"))
        val token = mutate(owner, Operation.MintToken("for transfer", List(Scope.Read, Scope.Raw))).asInstanceOf[Result.Token].result.token.id
        mutate(owner, Operation.RevokeToken(token))
        val dispatch = new AccountFixtures.Dispatcher(auth)
        assertEquals(dispatch.signUpReply(AccountFixtures.username()).status, 202)
        val enrollment = dispatch.request("POST", "/admin/enrollments",
          Some(Json.obj("username" -> Json.fromString(AccountFixtures.username()))), Some(session), Some("a"))
        assertEquals(enrollment.status, 200)
        db.transaction { c =>
          val preferences = IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy)
          preferences.setChoice("a", IndexingChoice.Disable)
          preferences.setOverride("b", IndexingChoice.Enable)
        }
        val source = inputs(config, db)
        val binding = source.binding
        ClickHouseFixture { targetFixture =>
          val engine = Engines.config(targetFixture.db, Engines.Units)
          ClickHouseTransferSliceOpen.resource(engine, source.declaration, binding.placement, binding.accountKeyIdentity, binding.adoption, binding.policy, Wide)
            .use { target => for {
              empty <- pristine(target)
              slice <- capture(db, binding, empty.head.target, Authority ++ Vector(Logical.Adoption, Logical.Space, Logical.Profile, Logical.OwnerTarget))
              _ <- cats.effect.IO(Authority.foreach(k => assert(slice.rows(k).nonEmpty, s"empty source $k")))
              staged <- copy(target, slice, Wide)
              _ <- fill(target, slice.reservation, Wide, staged)
              _ <- verify(target, slice, Single)
            } yield () }.unsafeRunSync()
        }
      }
    }
  }
}
