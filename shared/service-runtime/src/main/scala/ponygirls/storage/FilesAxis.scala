package ponygirls.storage

import izumi.distage.model.definition.{Activation, Axis}

/** Where a service keeps its file bytes, independently of [[Store]]. The service owns the default for `files`. */
object Files extends Axis {
  case object Filesystem extends AxisChoiceDef
  case object InStore extends AxisChoiceDef

  /** The sole mapping for `files`. A method, so the nested choices are not read during initialization of this axis. */
  def words: Map[String, Files.AxisChoiceDef] = Map("filesystem" -> Filesystem, "store" -> InStore)
  def word(choice: Files.AxisChoiceDef): String = words.collectFirst { case (word, selected) if selected == choice => word }.getOrElse(
    throw new IllegalStateException("files axis invariant: every choice has a configuration word"))
  def choice(word: String): Option[Files.AxisChoiceDef] = words.get(word)
  def activation(choice: Files.AxisChoiceDef): Activation = Activation(Files -> choice)
}
