package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{AccountFixtures, Auth, PostgresLifecycle}
import chronicle.api.{ClientEnvelope, Operation, Result, Scope}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport.*
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.auth.mongodb.MongoAccountTransferData
import ponygirls.mongodb.{ServerSuite, TestDatabase}

final class PostgresToMongoAuthorityTest extends ServerSuite {
  private def deployment(source: Inputs): MongoTransfer.Deployment = {
    val b = source.binding
    MongoTransfer.Deployment(Set(PostgresLifecycle.searchFillSchema._2), b.deployment, b.accountKeyIdentity,
      b.adoption, b.policy, source.declaration.users, source.keyId)
  }

  /** Authority kinds only, with the extra family list replaced by none. This is not the normal transfer entrance:
    * the installed registry family requires an OwnerTarget for every staged User. */
  private def openAuthorityOnly(db: TestDatabase, source: Inputs): Resource[IO, MongoTransfer] =
    MongoTransfer.open(db.endpoint, ServerSuite.Limits, deployment(source), Wide, families = Vector.empty)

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
        openAuthorityOnly(mongo, source).use { target => for {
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

  database.test("a product-written enabled PostgreSQL user is refused before MongoDB promotion") { mongo =>
    postgres { config => started(config) { db =>
      val source = inputs(config, db)
      MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, deployment(source), Wide).use { target => for {
        empty <- pristine(target)
        slice <- capture(db, source.binding, empty.head.target, Authority)
        staged <- copy(target, slice, Wide)
        result <- fill(target, slice.reservation, Wide, staged).attempt
        _ <- IO {
          result match {
            case Left(TransferFailure(Refusal.UnrepresentableStaging, Some(Kind.AdmissionAccount), _)) => ()
            case _ => fail(s"expected admission-account refusal, got $result")
          }
          val products = MongoTransferAuthority.collections.map(_.name) ++ MongoAccountTransferData.catalogue.keys
          products.foreach(name => assert(mongo.rows(name).isEmpty, s"refused transfer promoted $name"))
        }
      } yield () }.unsafeRunSync()
    }}
  }
}
