package manure

import cats.effect.{IO,Resource}
import distage.{Lifecycle,ModuleDef,TagKK}
import java.nio.file.Path
import manure.storage.ConfinedDirectory
import ponygirls.runtime.{CatsIOInjector,CheckedIO}
import ponygirls.storage.StorageFailure

/** Command and start-up edges. The caller supplies the already selected store and authority; this graph neither
  * chooses a provider nor opens one during provisioning. In particular, approval precedes the first root claim. */
private[manure] object RootIdentityModule extends ModuleDef:
  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[RootOwnership[F]].from[RootOwnership.Impl[F]]
    make[RootIdentityMigration[F]].from[RootIdentityMigration.Impl[F]]
  }
  include(logic[CheckedIO])
  make[RootVolumes[CheckedIO]].from[Volumes]
  make[RootInspection[CheckedIO]].from[Inspection]
  make[RootMigrationFiles[CheckedIO]].from[MigrationFiles]
  make[RootMigrationClaims[CheckedIO]].from[Claims]

  def ownership(config: Config,provider: Option[RootAuthorityProvider]): ModuleDef = new ModuleDef {
    include(RootIdentityModule)
    make[Config].fromValue(config)
    provider match
      case Some(value) =>
        make[RootAuthorityProvider].fromValue(value)
        make[Option[RootVolumes[CheckedIO]]].from((volumes: RootVolumes[CheckedIO]) => Option(volumes))
      case None => make[Option[RootVolumes[CheckedIO]]].fromValue(None)
  }

  def verify(config: Config,files: RootDirectories,state: RootOwnershipState,
    provider: Option[RootAuthorityProvider]): IO[AcceptedRootOwnership] = IO.defer {
    CatsIOInjector().produceGet[RootOwnership[CheckedIO]](ownership(config,provider)).use(_.verify(files,state).flatMap(IO.fromEither))
  }

  def migration(config: Config,store: Resource[IO,RootMigrationStore],provider: RootAuthorityProvider): Lifecycle[IO,RootIdentityMigration[CheckedIO]] =
    CatsIOInjector().produceGet[RootIdentityMigration[CheckedIO]](new ModuleDef {
      include(RootIdentityModule)
      make[Config].fromValue(config)
      make[Resource[IO,RootMigrationStore]].fromValue(store)
      make[RootAuthorityProvider].fromValue(provider)
    })

  def prepare(config: Config,store: Resource[IO,RootMigrationStore],provider: RootAuthorityProvider,continuityEvidence: String): IO[RootMigrationPlan] =
    IO.defer(migration(config,store,provider).use(_.prepare(continuityEvidence).flatMap(IO.fromEither)))

  def applyPlan(config: Config,store: Resource[IO,RootMigrationStore],provider: RootAuthorityProvider,plan: RootMigrationPlan,expectedSha256: String,
    steps: RootMigrationCheckpoints): IO[RootMigrationResult] =
    IO.defer(migration(config,store,provider).use(_.applyPlan(plan,expectedSha256,steps).flatMap(IO.fromEither)))

  private def domain[A](action: => IO[A]): CheckedIO[DomainError,A] =
    IO.defer(action).map[Either[DomainError,A]](Right(_)).recover { case refused: DomainError => Left(refused) }
  private def unit[A](action: => IO[A]): CheckedIO[RootMigrationFailure,A] =
    domain(action).recover[Either[RootMigrationFailure,A]] { case failure: StorageFailure => Left(failure) }

  private final class Volumes(provider: RootAuthorityProvider) extends RootVolumes[CheckedIO]:
    def observe[A](path: Path,root: ConfinedDirectory)(inspect: RootVolumeWitness => A): CheckedIO[DomainError,A] =
      domain(provider.resource(path).use(value => IO.blocking(inspect(value.observe(root)))))

  private final class Inspection(config: Config) extends RootInspection[CheckedIO]:
    def physical(root: ConfinedDirectory): CheckedIO[DomainError,PhysicalRootBinding] = domain(IO.blocking(RootBinding.physical(root)))
    def unmarked(root: ConfinedDirectory): CheckedIO[DomainError,Boolean] =
      domain(IO.blocking(RootOwnership.unmarked(root,config.migrationManifestMaxEntries)))
    def binding(root: ConfinedDirectory,witness: RootVolumeWitness): CheckedIO[DomainError,PortableRootBinding] =
      domain(IO.blocking(RootMarker.binding(root,witness)))
    def preparing(root: ConfinedDirectory): CheckedIO[Nothing,Boolean] =
      IO.blocking(Right(root.hasRootEntryPrefix(RootOwnership.TemporaryPrefix,config.migrationManifestMaxEntries)))

  private final class MigrationFiles(config: Config) extends RootMigrationFiles[CheckedIO]:
    def capture(payload: ConfinedDirectory,control: ConfinedDirectory,record: ImportedDestination,volume: RootVolume): CheckedIO[DomainError,ImportedRootWitness] =
      domain(IO.blocking(ImportReceipt.capture(config,payload,control,record,volume)))
    def validate(payload: ConfinedDirectory,control: ConfinedDirectory,record: ImportedDestination,accepted: ImportedRootWitness): CheckedIO[DomainError,Unit] =
      domain(IO.blocking(ImportReceipt.validate(config,payload,control,record,false,true,Some(accepted))))
    def nonce: CheckedIO[Nothing,Vector[Byte]] = IO.blocking {
      val nonce=new Array[Byte](RootMarker.Bytes)
      new java.security.SecureRandom().nextBytes(nonce)
      Right(nonce.toVector)
    }
    def publish(payload: ConfinedDirectory,plan: RootMigrationPlan,steps: RootMigrationCheckpoints): CheckedIO[DomainError,Unit] =
      domain(IO.blocking(RootIdentityMigration.installMarker(payload,plan,steps,config.migrationManifestMaxEntries)))
    def applied(steps: RootMigrationCheckpoints): CheckedIO[DomainError,Unit] =
      domain(IO.blocking(steps.reached(RootMigrationPoint.AppliedCommitted)))

  private final class Claims(config: Config,store: Resource[IO,RootMigrationStore]) extends RootMigrationClaims[CheckedIO]:
    def use[A](work: (RootDirectories,RootMigrationUnits[CheckedIO]) => CheckedIO[RootMigrationFailure,A]): CheckedIO[RootMigrationFailure,A] = unit {
      val resources = for
        files <- RootDirectories.resource(config,true)
        migration <- store
      yield (files,new Units(migration))
      // A refused command must still release as errored, not as a successful use returning Left.
      resources.use((files,migration) => work(files,migration).flatMap(IO.fromEither))
    }

  private final class Units(store: RootMigrationStore) extends RootMigrationUnits[CheckedIO]:
    def snapshot[A](work: RootMigrationView => A): CheckedIO[RootMigrationFailure,A] = unit(store.snapshot(work))
    def read[A](work: RootMigrationView => A): CheckedIO[RootMigrationFailure,A] = unit(store.read(work))
    def exclusive[A](work: RootMigrationUnit => A): CheckedIO[RootMigrationFailure,A] = unit(store.exclusive(work))
