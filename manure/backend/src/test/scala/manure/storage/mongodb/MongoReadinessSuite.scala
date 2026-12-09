package manure.storage.mongodb

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import manure.plugins.MongoReadiness
import org.bson.Document

final class MongoReadinessSuite extends munit.FunSuite:
  test("a reachable secondary does not make startup ready before a writable primary answers") {
    val secondary = new Document("setName","fixture").append("isWritablePrimary",false)
    val primary = new Document("setName","fixture").append("isWritablePrimary",true)
    (for
      reply <- Ref.of[IO,Document](secondary)
      waiting <- Deferred[IO,Unit]
      continue <- Deferred[IO,Unit]
      _ <- Resource.make(MongoReadiness.awaitPrimary(reply.get,waiting.complete(()) *> continue.get).start)(_.cancel).use { ready =>
        IO.race(ready.joinWithNever,waiting.get).flatMap {
          case Left(_) => IO(fail("startup accepted the secondary"))
          case Right(_) => reply.set(primary) *> continue.complete(()) *> ready.joinWithNever
        }
      }
    yield ()).unsafeRunSync()
  }
