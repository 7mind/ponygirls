package ponygirls.auth.mongodb

import cats.effect.IO
import java.time.Clock
import ponygirls.auth.{AccountEffects, AccountReads, AccountRules, AccountSnapshot, AccountStorage, AccountStore, DeclaredInstallation, IdentityHistory}
import ponygirls.mongodb.{MongoStore, ReadUnit, WriteUnit}

/** AccountStorage with one MongoDB unit per call. For a service's own unit, use MongoAccounts directly. */
final class MongoAccountStorage(store: MongoStore, clock: Clock, history: (ReadUnit, IdentityHistory) => IdentityHistory, rules: AccountRules,
    effects: WriteUnit => AccountEffects) extends AccountStorage {
  def this(store: MongoStore, clock: Clock, history: (ReadUnit, IdentityHistory) => IdentityHistory, rules: AccountRules) =
    this(store, clock, history, rules, _ => AccountEffects.none)
  def this(store: MongoStore, clock: Clock, history: (ReadUnit, IdentityHistory) => IdentityHistory) =
    this(store, clock, history, AccountRules.standard)

  def initialize: IO[Unit] = IO.blocking(MongoAccounts.initialize(store))
  def transaction[A](work: AccountStore => A): IO[A] = IO.blocking(store.write(view => MongoAccounts.writing(view, clock, history(view, _), rules, effects(view))(work)))
  def read[A](work: AccountReads => A): IO[A] = IO.blocking(store.read(view => MongoAccounts.reading(view, clock, rules)(work)))
  def afterCommit(failure: Throwable): Boolean = false

  def checked[S <: AccountSnapshot[S]](check: (WriteUnit, S) => Unit): DeclaredInstallation[S] = DeclaredInstallation.Own(s => IO.blocking {
    store.write { view =>
      val rows = new UnitRows(view, Some(view))
      MongoAccounts.store(rows, clock, history(view, _), rules, effects(view)).installChecked(s.imperative.isDefined, s.declared, s.users, None)(check(view, s))
      rows.verify()
    }
  })
}
