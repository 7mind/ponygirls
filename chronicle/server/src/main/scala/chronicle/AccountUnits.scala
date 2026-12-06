package chronicle

import ponygirls.auth.{AccountReads,AccountStore}

/** Chronicle's accounts as units of work: Chronicle's own unit around the store of the shared account library
  * (ponygirls.auth). The library keeps the browser sessions, the tokens, the fingerprints of the declared directory
  * and the imperative accounts. Chronicle keeps beside them its projection of the directory, one row for each user
  * that was ever declared or active, with its login, its credential and whether it is enabled, written in the unit of
  * the account change it mirrors (a start's installation, an operation of the imperative core); and the security
  * epoch ([[AccessEpochs]]). The credential logic ([[Credentials]]) judges every credential by the library's answer
  * and by the projection row: a row that any writer disabled refuses its user's sessions and tokens at once, so that
  * the stricter of the two decides.
  *
  *  - '''A unit that may write''' ([[write]]) is atomic. What it changes of the library's account rows, of the
  *    projection and of the epochs takes effect together when its work returns, for every reader at once; nothing of
  *    it exists when its work throws, and what the work threw is thrown; nothing of it exists when the store refuses
  *    the unit, nor when an activation in it was refused ([[AccountUnit.activated]]), whatever its work then does.
  *  - '''The library's store''' of a unit ([[AccountUnit.accounts]]) is the library's `AccountStore` of this same
  *    unit under Chronicle's rules (ChronicleAccounts.rules): what it reads and writes is the unit's, with the
  *    projection. Each session the unit removes, whichever operation of the library removes it, advances the security
  *    epoch in the unit.
  *  - '''The projection row''' of a user is answered as it stands ([[AccountReading.enabled]],
  *    [[AccountReading.login]], [[AccountReading.credential]]). A unit that shares it ([[AccountUnit.shared]]) also
  *    lets no unit that disables or rewrites the user take effect before it ends: of a unit that shares a user's row
  *    and a unit that writes it, one takes effect after the other, or one fails with the store's
  *    `conflict-with-writer` and nothing of it exists.
  *  - '''A unit that only reads''' ([[read]]) writes nothing and takes no exclusion: its view has no call that
  *    writes or excludes. It reads what units that ended wrote and nothing of any other, each call from a state of
  *    the store; a store may answer every call of the unit from one state and need not. Where the store can, it
  *    waits for no unit that writes, nor they for it.
  *  - '''The mutation mutex''' of an owner ([[AccountUnit.mutex]]): two units that take the mutex of one owner never
  *    overlap. One takes effect after the other, and reads after its call what the earlier one left; or one fails
  *    with the store's `conflict-with-writer`. Of a unit that does not take it the port promises nothing: a store
  *    may run it beside a unit that holds the mutex, and a store that runs one unit at a time runs it after that
  *    unit.
  *
  * '''The views of a unit''' ([[AccountReading]], [[AccountUnit]]) and what the library gives through them (its
  * store or its reads, and its sessions and its imperative core over them) are the unit's alone: usable on the thread
  * that runs the unit's work, and until that work returns. A use after that is not offered. A store may refuse it
  * (the in-memory store refuses a use of its own views) and need not notice it.
  *
  * '''No unit inside a unit.''' The work of a unit begins no other unit of the same units. A store may refuse one
  * (the in-memory store does) or run it as a unit of its own, which sees nothing of the open one and can wait for it
  * until the store's lock bound (PostgreSQL does).
  *
  * '''The order of what a unit takes''' is the logic's, and one for every unit, so that no two wait for each other
  * on a store that excludes by waiting: the mutation mutex, the library's exclusion of the directory and of the
  * owners, the projection row, the credential's row (the library's `pin`).
  *
  * '''Failures of the store.''' A unit fails with what its work threw; every other failure is the store's own, a
  * [[StorageFailure]] of its class. A store may bound how long a unit lasts and how much it changes, and may refuse a
  * unit because another writer committed first ([[StorageFailureClass.ConflictWithWriter]]): nothing of such a unit
  * exists. Any other failure of the store leaves the outcome unknown, the whole unit or nothing. */
trait AccountUnits {
  /** One unit of work that may write. */
  def write[A](work: AccountUnit => A): A
  /** One unit of work that only reads. */
  def read[A](work: AccountReading => A): A
}

/** What a unit of work reads of Chronicle's accounts: the view of a unit that only reads, and the reading half of
  * one that may write. */
trait AccountReading {
  /** The library's reads of this unit under Chronicle's rules. */
  def accounts: AccountReads
  /** Whether the user's projection row is enabled: a plain check, which holds nothing. */
  def enabled(user: String): Boolean
  /** The login of the user's projection row; none unless the row is enabled. */
  def login(user: String): Option[String]
  /** The credential of the user's projection row, the password hash the user was last written with; none unless the
    * row is enabled. */
  def credential(user: String): Option[String]
}

/** A unit of work that may write ([[AccountUnits]]). Every member takes effect with the unit or not at all. */
trait AccountUnit extends AccountReading {
  /** The library's store of this unit under Chronicle's rules. An owner's indexing preferences are asked of it
    * (`AccountStore.indexing`): a store that keeps them elsewhere than the archive's claims and reads judge an
    * owner's indexing by refuses the call. */
  def accounts: AccountStore
  /** Whether the user's projection row is enabled, shared until the unit ends: no unit that disables or rewrites the
    * user takes effect before this one ends ([[AccountUnits]], ''The projection row''). */
  def shared(user: String): Boolean
  /** The mutation mutex of the owner ([[AccountUnits]], ''The mutation mutex''). */
  def mutex(owner: String): Unit

  // ---- Chronicle's part of the imperative core's sessions in the unit (ChronicleSessions) ----

  /** [[shared]], and nothing else: ONE guarantee under two names. Chronicle's sessions of the core ask it by this
    * name for the actor of a unit that holds its actor's session (the indexing dispatcher's). The two members exist
    * only because the PostgreSQL adapter must go on sending the two statements it was sent before the accounts had
    * a port, which differ in what they select and in nothing they guarantee; no other store tells them apart. */
  def sharedActor(user: String): Boolean
  /** Takes the user's projection row for writing, until the unit ends: no other unit shares or writes it before
    * this one ends, and it waits for the units that share it, or one of them fails with the store's
    * `conflict-with-writer`. Answers the row's credential; none when the store has no row of the user. Before a
    * revocation of the user's sessions and before [[updated]]: user rows are taken before session rows. */
  def taken(user: String): Option[String]
  /** A newly active imperative account: its projection row, enabled, with this login and credential, and its owner
    * target at the profile the deployment prefers. Insert only: an id or a login that a projection row holds is
    * refused `username-unavailable` (a ponygirls.auth.AccountFailure), so that nothing is ever adopted. That refusal
    * ends the unit, whether or not its work catches it, and three things then hold. Nothing of the unit exists, of
    * what the work did before the refusal or does after it. A later use of the unit by that work that reaches the
    * store fails, with a failure of the store's own: whatever reads, writes or takes anything of it through this
    * view, or through the library's store and sessions that the view gave the work before the refusal. A use of them
    * that reaches nothing of the store is not promised to fail (to obtain the library's store from this view or
    * sessions from that store; a call that is answered without the store): on PostgreSQL only what sends a statement
    * fails, and the in-memory store, the stricter of the two, refuses every later use of the view, of that
    * store and of those sessions. And the unit's call throws, whatever its work then does: a unit of which nothing
    * exists is not answered as one that took effect. When the work lets the refusal out, the call throws that
    * refusal. When the work caught the refusal and returned, the call raises a failure of the store's own (the
    * owner's decision Q397), a [[StorageFailure]] of the class [[StorageFailureClass.Fault]], and what the work
    * returned is answered to nobody. On PostgreSQL that failure is the JDBC runtime's, which sends no COMMIT for a
    * transaction that the server has marked failed (`database-unavailable`, with the SQLSTATE 25P02 as the
    * failure's state), in the class that [[PostgresFailures.classify]] gives it; the in-memory store raises a
    * failure of the same class. On either store it is a failure after which nothing of the unit exists (on PostgreSQL
    * the server had ended the transaction; the in-memory unit keeps nothing): an exception to the summary's rule that
    * any other failure of the store leaves the outcome unknown, the whole unit or nothing ([[AccountUnits]],
    * ''Failures of the store''). It is the one refusal of this view: a store may learn of the held id or login only
    * as it writes the row (on PostgreSQL the statement that failed has ended the transaction). No other member of
    * the view refuses. */
  def activated(user: String,login: String,credential: String): Unit
  /** Writes the credential of the user's projection row and whether it is enabled; answers whether the store has a
    * row of the user (false: nothing was written). A row that this changes advances the security epoch in the
    * unit. */
  def updated(user: String,credential: String,enabled: Boolean): Boolean
  /** Whether a projection row holds this name as its id or as its login, compared without ASCII case: Chronicle's
    * identity history. Every row of the projection, declared, disabled or no longer declared, is a name that no new
    * account may take. `name` is given in ASCII lower case. */
  def retained(name: String): Boolean
}
