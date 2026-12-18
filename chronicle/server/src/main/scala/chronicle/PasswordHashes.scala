package chronicle

import distage.{Activation, ModuleDef}
import izumi.distage.model.definition.Axis
import java.nio.file.Path
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.Store

/** Synchronous: the archive resolves each reference inside its atomic installation, not at graph acquisition. */
private[chronicle] sealed trait PasswordHashes {
  def read(reference: String): Either[RuntimeFailure, PasswordHashes.Hash]
}

private[chronicle] object PasswordHashes {
  final class Hash(val encoded: String) {
    override def toString: String = "PasswordHash(redacted)"
  }
  final class Supplied(val byReference: Map[Path, Hash])

  final class Dummy(supplied: Supplied, config: Config, activation: Activation) extends PasswordHashes {
    // A lone tagged binding can be selected even when its axis was omitted.
    Check((Store.activation(Store.Memory) ++ PasswordInput.activation(PasswordInput.InMemory)).subsetOf(activation),
      "config", "in-memory passwords require explicit memory storage and password selection")
    Check(config.nativeStore.isEmpty && config.listenHost == "127.0.0.1" && !config.allowInsecureHttp &&
      config.allowedOrigin == s"http://127.0.0.1:${config.listenPort}", "config", "in-memory passwords require loopback development")

    def read(reference: String): Either[RuntimeFailure, Hash] =
      supplied.byReference.get(Path.of(reference)).toRight(RuntimeFailure("credential-file"))
  }

  object Files extends PasswordHashes {
    def read(reference: String): Either[RuntimeFailure, Hash] =
      try Right(new Hash(Config.credential(reference)))
      catch { case failure: RuntimeFailure => Left(failure) }
  }
}

/** Internal activation only. The in-memory binding additionally requires Store.Memory and supplied hashes. */
private[chronicle] object PasswordInput extends Axis {
  case object Files extends AxisChoiceDef
  case object InMemory extends AxisChoiceDef
  def activation(choice: PasswordInput.AxisChoiceDef): Activation = Activation(PasswordInput -> choice)
}

private[chronicle] object PasswordModule extends ModuleDef {
  make[PasswordHashes].tagged(PasswordInput.Files).fromValue(PasswordHashes.Files)
  make[ArchiveDeclaration].from[ArchiveDeclaration.Configured]
}
