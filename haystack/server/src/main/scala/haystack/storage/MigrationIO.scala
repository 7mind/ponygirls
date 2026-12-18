package haystack.storage

import cats.effect.IO
import cats.effect.implicits.*
import cats.syntax.all.*
import distage.{ModuleDef, TagKK}
import haystack.domain.{Fault, ItemKey}
import ponygirls.auth.AccountRecord
import ponygirls.runtime.{CatsIOInjector, CheckedIO, StartFailure}
import ponygirls.storage.StorageFailure

private[storage] object MigrationIO {
  private def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Migration[F]].from[Migrate[F]]
    make[Reversion[F]].from[Revert[F]]
  }

  def forward(args: StoreMigration): IO[StoreMigration.Summary] = {
    val graph = new ModuleDef {
      include(logic[CheckedIO])
      make[StoreMigration].fromValue(args)
      make[MigrationPorts[CheckedIO]].from[Forward]
    }
    CatsIOInjector().produceGet[Migration[CheckedIO]](graph).use(service => raise(service.run))
  }

  def back(args: StoreReturn): IO[Unit] = {
    val graph = new ModuleDef {
      include(logic[CheckedIO])
      make[StoreReturn].fromValue(args)
      make[ReturnPorts[CheckedIO]].from[Back]
    }
    CatsIOInjector().produceGet[Reversion[CheckedIO]](graph).use(service => raise(service.run))
  }

  // Raise at callback boundaries: exports must roll back, parallel reads must cancel their peers, and a
  // named stage must see the failure (including an inner stage). Only a declared refusal is lifted back.
  private def raise[A](work: CheckedIO[MigrationError, A]): IO[A] = work.flatMap(IO.fromEither)
  private def lift[A](action: IO[A]): CheckedIO[MigrationError, A] =
    action.map[Either[MigrationError, A]](Right(_)).recover {
      case refused: (StoreMigrationRefused | TransferRefused | Fault | StorageFailure) => Left(refused)
      case staged @ StartFailure.StageFailure(_, _, _: (StoreMigrationRefused | TransferRefused | Fault | StorageFailure)) => Left(staged)
    }

  private trait Stages extends MigrationStages[CheckedIO] {
    def stage[A](name: String, work: => CheckedIO[MigrationError, A]) = lift(StartFailure.stage(name, raise(work)))
  }

  private final class Forward(args: StoreMigration) extends Stages with MigrationPorts[CheckedIO] {
    def successor = args.successor
    def activityProjectId = args.activityProjectId
    def report(line: String): CheckedIO[Nothing, Unit] = args.report(line).map(Right(_))
    def after(step: StoreMigration.Step): CheckedIO[Nothing, Unit] = args.after(step).map(Right(_))
    def stopped: CheckedIO[Nothing, Boolean] = args.stopped.map(Right(_))
    def standing = lift(args.source.standing)
    def retire(retirement: Retirement) = lift(args.source.retire(retirement))
    def importState = lift(args.target.importState)
    def beginImport(from: ImportSource, resume: String) = lift(args.target.beginImport(activityProjectId, from, resume))
    def importRevisions(sequence: Long, records: Vector[RevisionSnapshot], resume: String) = lift(args.target.importRevisions(sequence, records, resume))
    def importWrites(sequence: Long, records: Vector[RecordedWrite], resume: String) = lift(args.target.importWrites(sequence, records, resume))
    def importAccounts(sequence: Long, records: Vector[AccountRecord], resume: String) = lift(args.target.importAccounts(sequence, records, resume))
    def completeVerifiedImport(sequence: Long, fence: ImportFence) = lift(args.target.completeVerifiedImport(sequence, fence))

    private def snapshot[A](store: StoreExport, work: MigrationView[CheckedIO] => CheckedIO[MigrationError, A]) =
      lift(store.exporting(args.bounds) { view =>
        raise(work(new MigrationView[CheckedIO] {
          export view.{origin, activityProject, retirement, completionFence}
          def requireUnchanged = lift(view.requireUnchanged)
          def revisions(after: Option[String]) = lift(view.revisions(after))
          def writes(after: Option[String]) = lift(view.writes(after))
          def accounts(after: Option[String]) = lift(view.accounts(after))
        }))
      })
    def sourceExport[A](work: MigrationView[CheckedIO] => CheckedIO[MigrationError, A]) = snapshot(args.source, work)
    def targetExport[A](work: MigrationView[CheckedIO] => CheckedIO[MigrationError, A]) = snapshot(args.target, work)

    private def reads(items: ItemRepository): MigrationReads[CheckedIO] = new MigrationReads[CheckedIO] {
      def allCurrent() = lift(items.allCurrent())
      def history(key: ItemKey) = lift(items.history(key))
      def revision(key: ItemKey, revision: Long) = lift(items.revision(key, revision))
      def observedValues(field: String) = lift(items.observedValues(field))
    }
    def both[A](ask: MigrationReads[CheckedIO] => CheckedIO[MigrationError, A]) =
      lift((raise(ask(reads(args.source.items))), raise(ask(reads(args.target.items)))).parTupled)
    def parallel[A, B](values: Vector[A], limit: Int)(read: A => CheckedIO[MigrationError, B]) =
      lift(values.parTraverseN(limit)(value => raise(read(value))))
    def checkedAfter[A](read: CheckedIO[MigrationError, A], check: CheckedIO[MigrationError, Unit]) =
      lift(raise(read).attempt.flatMap(result => raise(check) *> IO.fromEither(result)))
  }

  private final class Back(args: StoreReturn) extends Stages with ReturnPorts[CheckedIO] {
    def successor = args.successor
    def withoutTarget = args.withoutTarget
    def wrongTarget(successor: String) = args.wrongTarget(successor)
    def report(line: String): CheckedIO[Nothing, Unit] = args.report(line).map(Right(_))
    def after(step: StoreReturn.Step): CheckedIO[Nothing, Unit] = args.after(step).map(Right(_))
    def standing = lift(args.source.standing)
    def restore(retirement: Retirement) = lift(args.source.restore(retirement))
    def target[A](work: Either[String, Option[ReturnTarget[CheckedIO]]] => CheckedIO[MigrationError, A]) =
      lift(args.target.use { reached =>
        raise(work(reached.map(_.map(store => new ReturnTarget[CheckedIO] {
          def importState = lift(store.importState)
          def retireImport(from: ImportSource) = lift(store.retireImport(from))
        }))))
      })
  }
}
