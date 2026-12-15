package chronicle.storage.clickhouse

import chronicle.{NativeRelease, NativeStoreSettings}
import chronicle.NativeStoreSettings.Placement
import chronicle.TransferCommandBindings.{FilesOpener, Opener}
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.Manifest.Bounds
import io.circe.{ACursor, Decoder, DecodingFailure, HCursor, Json}
import java.util.UUID
import scala.util.Try

/** ClickHouse's release decisions, and nothing else ([[NativeRelease]]). ClickHouse IS released: the public selector admits
  * it and its verbs take its own route ([[ClickHouseReleaseLaunch]]), both of its `migrate-store` slots are registered (the
  * Store placement's opener and the Files placement's, each after its rehearsal merged), and an inherited directory is
  * selected by a dedicated member of its own ([[settings]]). The hosting modules' decision is
  * `nix/lib/chronicle-clickhouse-release.nix`'s; the operator's statement of the store's standing is
  * `chronicle/docs/clickhouse-operator.md`. */
private[chronicle] object ClickHouseRelease extends NativeRelease {
  val selection: NativeRelease.Selection = NativeRelease.Selection.Admitted(ClickHouseReleaseLaunch)

  /** The member that selects a directory a completed file-placed transfer handed off to this database:
    * `{"directory": ABSOLUTE, "pin": {"version","archive","nonce","device","inode"}}`, exactly these members, every one
    * required, beside an ordinary `files` and `data_dir` that are both absent. Nothing is defaulted or read from the
    * directory or the database: the pin is the operator's, chosen independently of both. The bounds are the transfer
    * command's own (`Bounds.Production`), under which every import of that command was made. */
  private val Key = "inherited"
  private val Members = Set("directory", "pin")
  private val PinMembers = Set("version", "archive", "nonce", "device", "inode")
  private val Malformed = NativeStoreSettings.invalid(Key)
  private val Directory = NativeStoreSettings.invalid(s"$Key.directory")
  private val Pin = NativeStoreSettings.invalid(s"$Key.pin")
  private val Exclusive = s"$Key excludes files and data_dir"

  /** The ClickHouse settings the server takes from a validated section: as read, or an inherited directory. */
  def settings(cursor: HCursor, read: NativeStoreSettings.ClickHouse): Decoder.Result[NativeStoreSettings.ClickHouse] = {
    val member = cursor.downField(Key)
    member.focus match {
      case None => Right(read)
      case Some(_) if cursor.downField("files").focus.nonEmpty || cursor.downField("data_dir").focus.nonEmpty =>
        Left(DecodingFailure(Exclusive, member.history))
      case Some(json) => inherited(json, member).map(placement => read.copy(placement = placement))
    }
  }

  private def inherited(json: Json, where: ACursor): Decoder.Result[Placement] = {
    def failed(text: String) = DecodingFailure(text, where.history)
    def exactly(value: Json, members: Set[String], text: String): Decoder.Result[HCursor] =
      value.asObject.filter(o => o.keys.toSet == members).map(_ => value.hcursor).toRight(failed(text))
    for {
      section <- exactly(json, Members, Malformed)
      directory <- section.get[String]("directory").left.map(_ => failed(Directory))
        .flatMap(value => NativeStoreSettings.absolute(where, s"$Key.directory", value))
        .filterOrElse(path => path.normalize() == path, failed(Directory))
      pinned <- section.downField("pin").focus.toRight(failed(Pin)).flatMap(exactly(_, PinMembers, Pin))
      pin <- (for {
        version <- pinned.get[Int]("version").toOption
        archive <- pinned.get[String]("archive").toOption.flatMap(text => Try(UUID.fromString(text)).toOption.filter(_.toString == text))
        nonce <- pinned.get[String]("nonce").toOption.flatMap(text => Try(UUID.fromString(text)).toOption.filter(_.toString == text))
        device <- pinned.get[Long]("device").toOption.filter(_ >= 0L)
        inode <- pinned.get[Long]("inode").toOption.filter(_ >= 0L)
        binding <- Try(RootBinding(version, archive, nonce, device, inode)).toOption
      } yield binding).toRight(failed(Pin))
    } yield Placement.Inherited(directory, pin, Bounds.Production)
  }

  /** The failures of `settings` that name their member. */
  def namedFailures: Set[String] = Set(Malformed, Directory, Pin, Exclusive)

  val storeTransfer: Option[Opener] = Some(ClickHouseStoreCommandOpener.opener)
  val filesTransfer: Option[FilesOpener] = Some(ClickHouseCommandEndpoint.filesOpener)
}
