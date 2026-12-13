package chronicle.plugins

import cats.effect.{IO,Resource}
import chronicle.{Config,EmbeddingIdentity,EmbeddingResolution}
import distage.{Module,ModuleDef,Tag}
import ponygirls.retrieval.AdoptedManifest

/** Native process binding, tagged with the store choice. Its input is the selected NativeStoreSettings.
  * Acquire readiness and read once; release the probe before asking a reported provider. Admission of a
  * one-shot operation is a side-effect-free check before readiness or identity. */
private[chronicle] final class StoreLaunch(
    val waited: Resource[IO,IO[StoreLaunch.Observation]],
    val admit: StoreLaunch.Command => IO[Unit])

private[chronicle] object StoreLaunch {
  /** The continuation captures the precise occurrence, not just its adoption; it must not retain a live probe. */
  final class Observation(val saved: Option[AdoptedManifest],val resolve: EmbeddingResolution => Open)

  final class Open(
      val serving: (Config,EmbeddingIdentity) => Serving[?],
      val strict: (Config,Command,String => Unit) => Resource[IO,IO[Boolean]])

  /** The module consumes `A` as the binding for its opened store, which the composition root owns. The binding
    * has a plan before `start` runs. Every native port is built from this one ready value, not a second opener. */
  final class Serving[A: Tag](val start: Resource[IO,Started[A]]) {
    private[chronicle] def binding(ready: IO[A]): Module = new ModuleDef { make[A].fromEffect(() => ready) }
  }

  /** Acquisition has already started the archive. Keep the successful reports for the listener, not for printing
    * during acquisition. `value` can also carry the backend's own private start witness.
    * `faulted` stays pending while the store can serve and fails with the store's fatal failure. */
  final class Started[A](val value: A,val lines: List[String],val faulted: IO[Nothing])

  /** Arguments after the configuration path. The acquired action is strict: no installation or serving activity. */
  final case class Command(name: String,arguments: List[String])
}
