package ponygirls.storage

import izumi.distage.model.definition.{Activation, Axis}

/** The store a service keeps its state in, as a distage axis: a service binds each port once a store, in a module
  * tagged with the choice, and its `Main` turns the configuration member `storage` into the activation of one choice
  * ([[Store.activation]]). */
object Store extends Axis {
  case object Memory extends AxisChoiceDef
  case object Postgres extends AxisChoiceDef
  case object Mongo extends AxisChoiceDef
  case object ClickHouse extends AxisChoiceDef

  /** The words of the configuration member `storage`; the one mapping between them and the choices. Lazy: the choices are
    * objects nested in this one, and a strict map built during its initialisation holds null for the first. */
  lazy val Words: Map[String, Store.AxisChoiceDef] = Map("memory" -> Memory, "postgresql" -> Postgres, "mongodb" -> Mongo, "clickhouse" -> ClickHouse)
  /** The word that selects `choice`. */
  def word(choice: Store.AxisChoiceDef): String = Words.collectFirst { case (word, selected) if selected == choice => word }.getOrElse(
    throw new IllegalStateException("store axis invariant: every choice has a configuration word"))
  /** The choice a configuration word selects, none for a word that names no store. */
  def choice(word: String): Option[Store.AxisChoiceDef] = Words.get(word)
  /** The activation that selects `choice` on this axis. */
  def activation(choice: Store.AxisChoiceDef): Activation = Activation(Store -> choice)
}
