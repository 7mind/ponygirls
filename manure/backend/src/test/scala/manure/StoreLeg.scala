package manure

import cats.effect.{IO,Resource}

/** What a case may need of the store it runs on beyond a deployment's store and the two root ports over it. A
  * contract registers a case that needs one of these on the legs that offer it ([[StoreLeg.offers]]) and on no
  * other; a case that needs none is registered on every leg.
  */
enum LegOffer:
  /** The fixture of a backend ([[StoreLeg.resource]]): the stores of the service and a service over them. */
  case Backend
  /** A start of the service over a deployment's store ([[Deployment.start]]). */
  case Start
  /** A store that shows who is connected to it, and a second client of it (`DeploymentStore.client`): the guard of
    * [[RootMigrationStore]] by a sample of the connected clients. */
  case ClientSample

/** The store a contract suite runs on: one leg of the suite. A contract (`…Contract(leg: StoreLeg)`) states its cases
  * against the ports and takes from its leg what it needs of a store, which is the five members below and nothing
  * else; the suites that run it name their leg (`final class …MemorySuite extends …Contract(MemoryLeg)`).
  *
  * '''A further leg''' is added in a file of its own: an object of this trait, which gives the fixture of a backend
  * and a deployment over its store ([[BackendFixture]] over its [[StoreBackend]], [[Deployment]] over its
  * [[DeploymentStore]]), and beside it the suites that run the contracts on it, as `SharedKindsLegs.scala` holds
  * those of the shared kinds. No contract's file is edited for it, with one exception: a case that needs what a leg
  * does not offer is registered by what it needs ([[LegOffer]]), on the line that registers it and nowhere else.
  */
trait StoreLeg:
  /** The leg's name, for messages; a leg is printed as its name. */
  def name: String
  /** Whether the store is the in-memory one. A case tells that store what to do where the ports leave a store a
    * choice ([[MemoryChoices]], `BackendFixture.memory`), so the cases and the parts of cases that do so are of the
    * legs that answer yes, and of no other. */
  def memory: Boolean
  /** The fixture of a backend on this leg's store: a payload root with its lease, the stores, and a service over
    * them. */
  def resource: Resource[IO,BackendFixture]
  /** A deployment on this leg's store, for the cases that start the service more than once, or use the store beside
    * its starts. */
  def deployment: Resource[IO,Deployment]
  /** What this leg offers of [[LegOffer]]: a case that needs one of them runs on the legs whose answer holds it. */
  def offers: Set[LegOffer]
  /** The configured address and account a root-migration plan must record. */
  def expectedMigrationAddress(config: Config): (String,String) = (config.database.jdbcUrl,config.database.user)
  override def toString: String = name

/** The in-memory store (`MemoryStore`), as [[BackendFixture]] builds its fixtures over it; the kinds of the root
  * lease and of the gate are the running suite's ([[SharedKinds]]). */
object MemoryLeg extends StoreLeg:
  val name = "memory"
  val memory = true
  val offers: Set[LegOffer] = LegOffer.values.toSet
  def resource: Resource[IO,BackendFixture] = BackendFixture.resource(false)
  def deployment: Resource[IO,Deployment] = BackendFixture.deployment(false)

/** PostgreSQL, on a database of the owned cluster that the fixture creates and drops, as the runtime role. */
object PostgresLeg extends StoreLeg:
  val name = "postgres"
  val memory = false
  val offers: Set[LegOffer] = LegOffer.values.toSet
  def resource: Resource[IO,BackendFixture] = BackendFixture.resource(true)
  def deployment: Resource[IO,Deployment] = BackendFixture.deployment(true)
