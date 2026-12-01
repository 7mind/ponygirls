package chronicle

import chronicle.api.Scope
import java.util.UUID

/** A user as a deployment declares it: its id, its login, whether it is enabled and an administrator, and its password
  * hash. */
final case class DeclaredUser(id: String,login: String,enabled: Boolean,admin: Boolean,credential: String) {
  override def toString: String = s"DeclaredUser($id,$login,$enabled,$admin,redacted)"
}
/** A token as a deployment configures it: its id, its owner, its name and grants, and the hash of its secret. */
final case class ConfiguredToken(id: UUID,owner: String,name: String,scopes: List[Scope],operateJobs: Boolean,hash: String) {
  override def toString: String = s"ConfiguredToken($id,$owner,$name,$scopes,$operateJobs,redacted)"
}
/** What a deployment declares to its archive at a start. A start reads each member when it reaches the step that
  * needs it, inside its first phase, and at most once: a member that cannot be read (a credential file that is
  * missing or not a credential, a configuration that does not validate) fails with its own error, `config`, and
  * refuses the start there, so that the first phase leaves nothing. */
trait ArchiveDeclaration {
  /** The profiles this deployment executes; `preferred` is the target of an owner that has none yet. */
  def profiles: IndexProfileCatalog
  /** The declared users. A user that is not among them is no user of this deployment from the start on, whatever an
    * earlier start declared: it is kept, disabled, with everything it owns. */
  def users: List[DeclaredUser]
  /** Whether the deployment's imperative accounts are switched on; while they are off, such accounts stay disabled
    * (suspended: their rows, tokens and data are kept). */
  def accountsEnabled: Boolean
  /** The configured tokens: all of them, and no two with one secret. */
  def tokens: List[ConfiguredToken]
}
object ArchiveDeclaration {
  /** What `config` declares, with `profiles` for the profiles it executes: the users with the password hashes of
    * their hash files, the master switch of the imperative accounts, and the static tokens with the hashes of their
    * token files (the configuration validated first). */
  def of(config: Config,profiles: IndexProfileCatalog): ArchiveDeclaration = {
    val catalog=profiles
    new ArchiveDeclaration {
      def profiles: IndexProfileCatalog = catalog
      def users: List[DeclaredUser] = DeclaredUsers.declared(config)
      def accountsEnabled: Boolean = config.accountsEnabled
      def tokens: List[ConfiguredToken] = StaticTokens.configured(config)
    }
  }
}
/** What `reseedClaimOrder` did: the unfinished jobs it wrote, and how many of them it filed as bulk work. */
final case class ClaimOrderReseed(rows: Int,bulk: Int) {
  def line: String = s"claim order reseed rows=$rows bulk=$bulk fresh=${rows-bulk}"
}

/** The archive's life outside its requests: what a process does to it before it serves (`start`), the operator's
  * command that renews the claim order (`reseedClaimOrder`), and two counts for the start's log. `Main` takes it; the
  * layout of the store and its migrations are each backend's own and no part of this port.
  *
  * '''A start is a sequence of phases, not one unit.''' Each phase is atomic: it takes effect whole or leaves
  * nothing. Each is exclusive across processes while it runs: of two phases, of two starts or of a start and a
  * `reseedClaimOrder`, of any processes on one store, one takes effect after the other (a store that cannot make the
  * later one wait fails it with the store's `conflict-with-writer`, and nothing of it exists). The start as a whole is
  * neither: between two of its phases a phase of another process's start can take effect, and a start that fails in a
  * later phase leaves its earlier phases in effect. Every phase is idempotent, so a start that failed after a phase is
  * completed by starting again, and a start repeated with the same declaration changes nothing that a port answers,
  * but for the security epoch ([[AccessEpochs]]), which a start may advance.
  *
  * '''The first phase''' prepares the store for this release and reconciles it with the declaration, in this order;
  * a refusal at any point of it, the declaration's own among them, leaves the store as it was:
  *  - the unfinished jobs (Queued or Running) of revisions older than their source's head end superseded: Failed
  *    `superseded-revision` under a new fence, without a lease, whatever lease they had (they are the previous
  *    process's; a process that starts beside a serving one ends that one's such jobs too); the partial answers kept
  *    for superseded jobs are removed. Complete and Failed jobs stay as they are, and so does every job of a head;
  *  - every unfinished job that has no time since which it waits, or no class, is given the missing one (JobClaims,
  *    ''The store's clock''): it waits from this phase's one time; it is bulk work when it is a member of its owner's
  *    current rebuild or was retried, else fresh work. A value a job has is not changed;
  *  - the declaration's profiles are registered. A registered profile or embedding space is immutable: a declaration
  *    that describes one of the same name otherwise is refused, `config`;
  *  - the users are reconciled: every user the store knows is disabled, then each declared user is written with its
  *    login, whether it is enabled and its credential (a declared user the store did not know is new; one whose
  *    credential changed loses its browser sessions). So a user that the declaration no longer has, or declares
  *    disabled, is disabled and keeps everything it owns. A declared id or login that an imperative account has taken
  *    refuses the start. While the imperative accounts are switched on, each active one is enabled again with its own
  *    credential;
  *  - the configured tokens are reconciled: each is added, or written again with its secret's hash, name and grants
  *    (its time of creation kept), and a configured token that the declaration no longer has is removed; issued tokens
  *    stay. Refused, `config`: an owner with more tokens than TokenPolicy.maximumPerOwner, a configured id or secret
  *    that an issued token has;
  *  - the browser sessions of every disabled user and every session past its end are deleted;
  *  - every user without an owner target gets the declaration's preferred profile as its target, at epoch 0. A target
  *    that exists is not changed.
  * '''The later phases''' are the backend's own (PostgreSQL: the backfill of revisions an earlier release stored
  * without their projection, in committed batches, and the index of the head's literal-search candidates): they
  * change nothing that a port answers, and each may refuse the start, `migration-required`, with the operator's
  * remedy.
  *
  * A failure of the store itself is a [[StorageFailure]]; a refusal of the start is a DomainError (`config`,
  * `migration-required`, or the account plane's own code). */
trait ArchiveLifecycle {
  /** Starts the archive for `declaration` (above). `report` receives the start's progress lines once the whole start
    * has succeeded, and none of a start that failed: one line, [[ArchiveLifecycle.startFillLine]], with the number of
    * jobs whose claim-order values the first phase filled. */
  def start(declaration: ArchiveDeclaration,report: String => Unit): Unit
  /** The operator's renewal of the claim order (`reseed-claim-order`, with the server stopped): every unfinished job,
    * whatever values it has, waits from one time, this call's, and is filed bulk or fresh as a start's first phase
    * files a job without a class. One atomic unit, exclusive with a start's phase as the phases are with each other.
    * It converges: a second call files every job as the first did and changes nothing but the time. It changes no
    * job's state, fence, run or attempts. `migration-required` on a store that no start of this release prepared. */
  def reseedClaimOrder(): ClaimOrderReseed
  /** How many imperative accounts are active: suspended while the deployment's imperative accounts are switched off. */
  def activeImperativeAccounts(): Int
  /** How many imperative accounts hold a second-factor secret sealed with another key than `keyId`: they need an
    * administrator's reset. */
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int
}
object ArchiveLifecycle {
  /** A start's progress line: the unfinished jobs whose claim-order values its first phase filled. */
  def startFillLine(rows: Int): String = s"claim order start fill rows=$rows"
}
