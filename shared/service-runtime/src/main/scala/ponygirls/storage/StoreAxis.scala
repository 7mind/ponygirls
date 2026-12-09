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

  /** The words of the configuration member `storage`; the one mapping between them and the choices. A method, not a
    * value: the choices are objects nested in this one, so a strict value built while this object initialises holds
    * null for the first; and a lazy value makes Scala's runtime of lazy values call `sun.misc.Unsafe`, for which the
    * JDK prints a warning on the standard error of a native executable at the first such call, here at the start of
    * every service that reads `storage`. */
  def words: Map[String, Store.AxisChoiceDef] = Map("memory" -> Memory, "postgresql" -> Postgres, "mongodb" -> Mongo, "clickhouse" -> ClickHouse)
  /** The word that selects `choice`. */
  def word(choice: Store.AxisChoiceDef): String = words.collectFirst { case (word, selected) if selected == choice => word }.getOrElse(
    throw new IllegalStateException("store axis invariant: every choice has a configuration word"))
  /** The choice a configuration word selects, none for a word that names no store. */
  def choice(word: String): Option[Store.AxisChoiceDef] = words.get(word)
  /** The activation that selects `choice` on this axis. */
  def activation(choice: Store.AxisChoiceDef): Activation = Activation(Store -> choice)
}
