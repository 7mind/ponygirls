package ponygirls.runtime

import cats.effect.{Deferred, IO, Ref}
import cats.effect.unsafe.implicits.global
import distage.ModuleDef
import izumi.functional.bio.Error2
import munit.FunSuite
import scala.util.Failure

final class CheckedIOSuite extends FunSuite {
  private def check(body: Error2[CheckedIO] => IO[Unit]): Unit =
    CatsIOInjector().produceGet[Error2[CheckedIO]](new ModuleDef {}).use(body).unsafeRunSync()

  test("typed recovery cannot consume an underlying IO defect") { check { bio =>
    val defect = new IllegalStateException
    val failed: CheckedIO[String, Int] = IO.raiseError(defect)
    def recover(work: CheckedIO[String, Int]) = bio.catchAll(work)(reason => bio.pure(reason.length))
    for {
      fromValue <- recover(bio.fail("rejected"))
      fromDefect <- recover(failed).attempt
      captured <- bio.fromAttempt[Int](throw defect)
      fromTry <- bio.fromTry[Int](Failure(defect))
    } yield {
      assertEquals(fromValue, Right("rejected".length))
      assertEquals(fromDefect, Left(defect))
      assertEquals(captured, Left(defect))
      assertEquals(fromTry, Left(defect))
    }
  }}

  test("each run evaluates the input anew, but not a skipped continuation or an unused refusal") { check { bio =>
    var input = Option.empty[Int]
    val read = bio.fromEither(input.toRight("absent"))
    val doubled = bio.flatMap(read)(n => bio.fromOption[String, Int](throw new IllegalStateException)(Some(n * 2)))
    for {
      _ <- IO { input = Some(7) }
      value <- doubled
      _ <- IO { input = None }
      absent <- doubled
    } yield {
      assertEquals(value, Right(14))
      assertEquals(absent, Left("absent"))
    }
  }}

  test("cancellation reaches the underlying work, runs cleanup once and does not become a refusal") { check { bio =>
    for {
      entered <- Deferred[IO, Unit]
      cleanup <- Ref.of[IO, Int](0)
      work: CheckedIO[String, Unit] = entered.complete(()) *> IO.never
      fiber <- bio.guarantee(work, cleanup.update(_ + 1).as(Right(()))).start
      _ <- entered.get
      _ <- fiber.cancel
      result <- fiber.join
      cleaned <- cleanup.get
    } yield {
      assert(result.isCanceled)
      assertEquals(cleaned, 1)
    }
  }}
}
