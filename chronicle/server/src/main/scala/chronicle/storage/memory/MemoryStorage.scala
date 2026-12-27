package chronicle.storage.memory

import chronicle.*
import java.time.Clock
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO

/** Owns one Chronicle archive in the process. Its ports share sources, publications, jobs, authority and epochs;
  * the request archive and the worker archive are two handles to the same state. Start `lifecycle` before serving.
  * Nothing survives a restart. */
final class MemoryStorage private[chronicle] (state: MemoryArchive,config: Config,
    val catalog: IndexProfileCatalog,clock: Clock,uploadPolicy: UploadPolicy,rawWindowBytes: Int,jobs: JobBudget,passwords: PasswordHashes) {
  private[chronicle] def this(state: MemoryArchive,config: Config,catalog: IndexProfileCatalog,clock: Clock,uploadPolicy: UploadPolicy,rawWindowBytes: Int,jobs: JobBudget) =
    this(state,config,catalog,clock,uploadPolicy,rawWindowBytes,jobs,PasswordHashes.Files)

  private[chronicle] def this(config: Config,catalog: IndexProfileCatalog,clock: Clock,uploadPolicy: UploadPolicy,rawWindowBytes: Int,jobs: JobBudget,passwords: PasswordHashes) =
    this(new MemoryArchive(config,catalog,clock,MemoryVectorForm.Text),config,catalog,clock,uploadPolicy,rawWindowBytes,jobs,passwords)

  def this(config: Config,catalog: IndexProfileCatalog,clock: Clock,uploadPolicy: UploadPolicy,rawWindowBytes: Int,jobs: JobBudget) =
    this(config,catalog,clock,uploadPolicy,rawWindowBytes,jobs,PasswordHashes.Files)

  private[chronicle] def this(config: Config,catalog: IndexProfileCatalog,clock: Clock,uploadPolicy: UploadPolicy,rawWindowBytes: Int,jobs: JobBudget,placement: MemoryFilePlacement.Selection) =
    this(new MemoryArchive(config,catalog,clock,MemoryVectorForm.Text,placement),config,catalog,clock,uploadPolicy,rawWindowBytes,jobs)

  val collectors: CollectorProgressStore = state.collectors
  def archive: SessionArchive & SessionReads = state
  def sessionReads: SessionReads = state
  val workerArchive: WorkerArchive = WorkerArchive(state)
  val raws: RawStore = rawsWithWindow(rawWindowBytes)
  val uploads: UploadStore = uploadsFor(config,uploadPolicy)
  def search: SearchIndex = state
  private[chronicle] lazy val searchUnits: MemorySearchUnits = state.searchUnits(catalog.preferred)
  val embeddingStanding: EmbeddingStanding = new MemoryEmbeddingStanding(state)
  def archiveIndex: ArchiveIndex = state
  def epochs: AccessEpochs = state
  val lifecycle: ArchiveLifecycle = new ArchiveLifecycle {
    def start(declaration: ArchiveDeclaration,report: String => Unit): Unit = state.start(declaration,config.indexingPolicy,report)
    def reseedClaimOrder(): ClaimOrderReseed = state.reseedClaimOrder()
    def activeImperativeAccounts(): Int = state.activeImperativeAccounts()
    def imperativeAccountsSealedByAnotherKey(keyId: String): Int = state.imperativeAccountsSealedByAnotherKey(keyId)
  }
  def maintenance: StorageMaintenance = state
  def accounts: AccountUnits = state.accounts
  def mutations: OwnerMutations = state.accounts
  def reindex: OwnerReindex = state
  lazy val auth: Auth = authFor(config,jobs)
  lazy val runAuthorization: RunAuthorization = authorize(auth,epochs)
  lazy val activity: ActivityIndex = activityFor(catalog,ActivityClaimOrderView.of(config),clock)
  val hints: ExpressionHintIndex = new CorpusExpressionHintIndex(new MemoryExpressionHints(state,clock))

  private[chronicle] def rawsWithWindow(windowBytes: Int): RawStore = state.raws(windowBytes)
  private[chronicle] def uploadsFor(settings: Config,policy: UploadPolicy): UploadStore = state.uploads(settings,policy)
  private[chronicle] def authFor(declared: Config,budget: JobBudget): Auth = Auth.over(accounts,mutations,declared,budget,clock,passwords)
  /** [[authFor]] with the registry of the process's identity providers: the `Auth` of a process that serves. */
  private[chronicle] def authFor(declared: Config,budget: JobBudget,providers: SignInProviders[CheckedIO]): Auth =
    Auth.over(accounts,mutations,declared,budget,clock,passwords,providers)
  private[chronicle] def authorize(withAuth: Auth,readingEpochs: AccessEpochs): RunAuthorization =
    new MemoryRunAuthorization(state,withAuth,readingEpochs)
  private[chronicle] def activityFor(profiles: IndexProfileCatalog,view: ActivityClaimOrderView,observed: Clock): ActivityIndex =
    new MemoryActivity(state,profiles,view,observed)
}
