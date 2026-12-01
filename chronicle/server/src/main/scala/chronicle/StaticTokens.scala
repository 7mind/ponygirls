package chronicle
import chronicle.api.*
import java.nio.file.{Files,Path}
import java.nio.file.attribute.PosixFilePermission
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import ponygirls.runtime.BoundedSecretFile

object StaticTokens {
  private def hash(t: StaticTokenConfig): String = {
    try {
      val path=Path.of(t.tokenFile).toRealPath()
      Check(!path.startsWith(Path.of("/nix/store")) && Files.isRegularFile(path),"config","static token requires runtime credential file")
      val forbidden=Set(PosixFilePermission.OTHERS_READ,PosixFilePermission.OTHERS_WRITE,PosixFilePermission.OTHERS_EXECUTE)
      import scala.jdk.CollectionConverters.*
      Check(Files.getPosixFilePermissions(path).asScala.intersect(forbidden).isEmpty,"config","static token credential must not be world-accessible")
      val secret=BoundedSecretFile.read(path,4096).stripTrailing()
      Check(secret.length>=43 && secret.length<=1024 && secret.matches("[A-Za-z0-9_+/.=-]+") && secret.distinct.length>=16,"config","static token credential must be strong")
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
  def reconcile(c: Connection,entries: List[ConfiguredToken]): Unit = {
    // Serializes startup reconciliation with mint/revoke, including identities not yet present.
    Sql.exec(c,"LOCK TABLE ch_tokens IN SHARE ROW EXCLUSIVE MODE")
    entries.groupBy(_.owner).foreach { case (owner,tokens) =>
      val issued=Sql.one(c,"SELECT count(*) FROM ch_tokens WHERE owner=? AND NOT static_config AND NOT revoked",owner)(_.getInt(1)).get
      Check(issued+tokens.size<=TokenPolicy.maximumPerOwner,"config","active issued and configured token owner limit")
    }
    entries.foreach { t =>
      Sql.one(c,"SELECT owner,static_config FROM ch_tokens WHERE id=?",t.id) { r =>
        Check(r.getString(1)==t.owner && r.getBoolean(2),"config","static token ID collision")
      }
      Check(!Sql.one(c,"SELECT id FROM ch_tokens WHERE hash=? AND id<>?",t.hash,t.id)(_ => true).contains(true),"config","static token value collision")
    }
    val configured=entries.map(_.id).toSet
    Sql.rows(c,"SELECT id FROM ch_tokens WHERE static_config")(_.getObject(1,classOf[UUID])).filterNot(configured).foreach(id => Sql.exec(c,"DELETE FROM ch_tokens WHERE id=?",id))
    entries.foreach { t =>
      val created=Sql.one(c,"SELECT info FROM ch_tokens WHERE id=?",t.id)(r => Wire.decode(TokenInfo.codecJson,Sql.json(r,"info")).createdAt).getOrElse(Instant.now().toString)
      val info=TokenInfo(t.id,t.name,t.scopes,created,false)
      // Configuration is authoritative for OperateJobs too: a removed grant is cleared on the next start.
      Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,static_config,operate_jobs) VALUES(?,?,?,?::jsonb,true,?) ON CONFLICT(id) DO UPDATE SET hash=excluded.hash,info=excluded.info,revoked=false,operate_jobs=excluded.operate_jobs",t.id,t.owner,t.hash,Wire.encode(TokenInfo.codecJson,info).noSpaces,t.operateJobs)
    }
  }
}
