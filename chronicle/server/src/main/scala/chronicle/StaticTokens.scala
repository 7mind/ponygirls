package chronicle
import java.nio.file.{Files,Path}
import java.nio.file.attribute.PosixFilePermission
import ponygirls.runtime.BoundedSecretFile

/** The tokens that configuration manages, as the configuration gives them: the reading of their token files. A start
  * installs them as rows of the shared account library's token table, marked as managed by configuration, through the
  * library's installation (PostgresLifecycle); the secrets stay in the files, and the store is given their hashes. */
object StaticTokens {
  /** The characters and the lengths of a token file's secret: what a presented bearer value must have, beside the
    * form of the secrets the server makes, to be looked up at all (ChronicleAccounts.rules, `BearerForm.Also`). It
    * states no rule that only the reading of a file applies (the count of distinct characters, below), so that it
    * admits the secret of every row a start has stored. It is asked of whatever a caller presents, the length first. */
  def form(secret: String): Boolean = secret.length>=43 && secret.length<=1024 && secret.matches("[A-Za-z0-9_+/.=-]+")
  private def hash(t: StaticTokenConfig): String = {
    try {
      val path=Path.of(t.tokenFile).toRealPath()
      Check(!path.startsWith(Path.of("/nix/store")) && Files.isRegularFile(path),"config","static token requires runtime credential file")
      val forbidden=Set(PosixFilePermission.OTHERS_READ,PosixFilePermission.OTHERS_WRITE,PosixFilePermission.OTHERS_EXECUTE)
      import scala.jdk.CollectionConverters.*
      Check(Files.getPosixFilePermissions(path).asScala.intersect(forbidden).isEmpty,"config","static token credential must not be world-accessible")
      val secret=BoundedSecretFile.read(path,4096).stripTrailing()
      Check(form(secret) && secret.distinct.length>=16,"config","static token credential must be strong")
      Wire.hash(secret)
    } catch { case d: DomainError => throw d; case _: Exception => throw DomainError("config","cannot load static token credential") }
  }
  /** The tokens `config` configures, each with the hash of its token file's secret, after the configuration's own
    * validation: what a start is declared (ArchiveDeclaration.tokens). */
  def configured(config: Config): List[ConfiguredToken] = {
    config.validate()
    val entries=config.staticTokens.map(t => ConfiguredToken(t.id,t.userId,t.name,t.scopes,t.operateJobs,hash(t)))
    Check(entries.map(_.hash).distinct.size==entries.size,"config","duplicate static token values")
    entries
  }
}
