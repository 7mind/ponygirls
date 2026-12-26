package ponygirls.auth.mongodb

import com.mongodb.client.model.Indexes
import java.time.Clock
import ponygirls.auth.{AccountEffects, AccountFailure, AccountReads, AccountRecord, AccountRules, AccountStore, IdentityHistory, IndexingPolicy, IndexingPreference,
  IndexingService, RepositoryAccountReads, RepositoryAccountStore}
import ponygirls.mongodb.{Doc, Index, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.mongodb.PreferenceDocuments

/** Account views over the caller's MongoDB unit. They do not open a unit or commit independently of the service. */
object MongoAccounts {
  private[mongodb] val Layout = "ponygirls_account_layout"
  private[mongodb] val Fingerprints = "ponygirls_account_fingerprints"
  private[mongodb] val Sessions = "ponygirls_account_sessions"
  private[mongodb] val Tokens = "ponygirls_account_tokens"
  private[auth] val ImperativeUsers = "ponygirls_imperative_users"
  private[mongodb] val Enrollments = "ponygirls_imperative_enrollments"
  private[mongodb] val Preferences = "ponygirls_indexing_preferences"
  /** The identities of provider sign-in, `_id` the digest of the identity's key. Added to layout 1 without a new
    * version: `prepareCollections` creates it on the next start, and nothing older reads it. */
  private[mongodb] val Identities = "ponygirls_account_identities"
  val LayoutVersion = 1
  private val Version = "version"

  // Secondary keys are checked by the row stores and kept unique by the runtime's commit fence. This also allows
  // keys to be moved between documents within a unit (such as replacing an enrollment for the same username).
  private def index(field: String): Index = Index(field, Indexes.ascending(field), false)
  private val Credentials = Vector(index(AccountDocuments.Digest), index(AccountDocuments.Owner))
  private[mongodb] val LayoutIndexes = Map(Layout -> Vector.empty, Fingerprints -> Vector.empty, Sessions -> Credentials, Tokens -> Credentials,
    ImperativeUsers -> Vector.empty, Enrollments -> Vector(index(AccountDocuments.Digest), index(AccountDocuments.Username), index(AccountDocuments.ExpiresAt)),
    Preferences -> Vector.empty, Identities -> Vector.empty)
  private[mongodb] def indexEntries(collection: String): Long = 1L + LayoutIndexes(collection).size

  /** Creates the collections and indexes outside a transaction, then checks or records the layout in a unit. */
  def initialize(store: MongoStore): Unit = {
    store.direct.prepare()
    prepareCollections(store)
    store.write(initializeLayout)
  }

  /** Ensures the account collections and indexes without writing the layout marker. The runtime has been prepared. */
  def prepareCollections(store: MongoStore): Unit =
    LayoutIndexes.toVector.sortBy(_._1).foreach((collection, indexes) => store.direct.ensure(collection, indexes))

  /** Checks or records the layout in the caller's transaction, after collection preparation. */
  def initializeLayout(view: WriteUnit): Unit =
    view.in(Layout).get(Version) match {
      case None => new UnitRows(view, Some(view)).insert(Layout, Doc("_id" -> Doc.text(Version), Version -> Doc.int(LayoutVersion)))
      case Some(document) if Stored(Layout, document).int(Version) == LayoutVersion => ()
      case Some(_) => throw AccountFailure("config")
    }

  /** Whether this snapshot contains any imperative account, session, token, enrollment, preference, identity or declared
    * fingerprint row. The account layout marker alone is not data. */
  def hasData(view: ReadUnit): Boolean =
    LayoutIndexes.keysIterator.filterNot(_ == Layout).exists(name => view.in(name).first(Query.all).nonEmpty)

  private[mongodb] def store(rows: UnitRows, clock: Clock, history: IdentityHistory => IdentityHistory, rules: AccountRules, effects: AccountEffects): RepositoryAccountStore =
    new RepositoryAccountStore(new AccountRows(rows), new ImperativeRows(rows), (service, policy) => new PreferenceRows(rows, service, policy),
      clock, history, rules, effects)

  def writing[A](view: WriteUnit, clock: Clock, history: IdentityHistory => IdentityHistory)(work: AccountStore => A): A =
    writing(view, clock, history, AccountRules.standard)(work)
  def writing[A](view: WriteUnit, clock: Clock, history: IdentityHistory => IdentityHistory, rules: AccountRules)(work: AccountStore => A): A =
    writing(view, clock, history, rules, AccountEffects.none)(work)
  def writing[A](view: WriteUnit, clock: Clock, history: IdentityHistory => IdentityHistory, rules: AccountRules, effects: AccountEffects)(work: AccountStore => A): A = {
    val rows = new UnitRows(view, Some(view))
    val result = work(store(rows, clock, history, rules, effects))
    rows.verify()
    result
  }
  def reading[A](view: ReadUnit, clock: Clock)(work: AccountReads => A): A = reading(view, clock, AccountRules.standard)(work)
  def reading[A](view: ReadUnit, clock: Clock, rules: AccountRules)(work: AccountReads => A): A = {
    val rows = new UnitRows(view, None)
    val result = work(new RepositoryAccountReads(new AccountRows(rows), new ImperativeRows(rows), clock, rules))
    rows.verify()
    result
  }

  def preferenceDocuments(service: IndexingService, policy: IndexingPolicy): PreferenceDocuments =
    PreferenceDocuments(Preferences, PreferenceRows.prefix(service), PreferenceRows.ownerKey, policy.defaultEnabled)
  def preference(view: ReadUnit, service: IndexingService, owner: String): IndexingPreference =
    PreferenceRows.read(new UnitRows(view, None), PreferenceRows.prefix(service) + PreferenceRows.ownerKey(owner)).getOrElse(IndexingPreference.inherited)

  /** Imports one piece in the caller's unit. A refused piece must end that unit without a commit. */
  def imported(view: WriteUnit, records: Vector[AccountRecord]): Unit = MongoAccountImport.take(view, records)

}
