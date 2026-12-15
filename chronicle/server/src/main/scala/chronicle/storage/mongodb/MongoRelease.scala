package chronicle.storage.mongodb

import chronicle.{NativeRelease, NativeStoreSettings}
import chronicle.TransferCommandBindings.{FilesOpener, Opener}
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.Manifest.Bounds
import io.circe.{ACursor, Decoder, DecodingFailure, HCursor}
import java.util.UUID
import scala.util.Try

/** MongoDB's release decisions, and nothing else ([[NativeRelease]]). In this revision MongoDB IS released
  * (`chronicle/docs/mongodb-operator.md` states its standing, its codes and its limits):
  *  - `selection`: admitted; its verbs take the route of [[MongoDarkDispatch.Released]] over the file `Main` read
  *    (`Main.ownedServing`, `Main.ownedCommand` beneath it);
  *  - `settings`: the validated section, and a directory that a completed file-placed transfer handed off, selected by
  *    its DEDICATED member `inheritedFiles` (the directory and the complete pin the operator took from the transfer,
  *    never read from the database or the directory), served under the production bounds that the shipped
  *    `migrate-store` runs under;
  *  - `storeTransfer`, `filesTransfer`: MongoDB's endpoint for each placement whose rehearsal is merged (the Store placement;
  *    the Files placement below). */
private[chronicle] object MongoRelease extends NativeRelease {
  val selection: NativeRelease.Selection = NativeRelease.Selection.Admitted(MongoDarkDispatch.Released)

  private val InheritedKey = "inheritedFiles"
  private val Members = Set("directory", "pin")
  private val PinMembers = Set("version", "archive", "nonce", "device", "inode")
  private[chronicle] val Inherited = NativeStoreSettings.invalid(InheritedKey)
  private[chronicle] val InheritedDirectory = NativeStoreSettings.invalid(s"$InheritedKey.directory")
  private[chronicle] val InheritedPin = NativeStoreSettings.invalid(s"$InheritedKey.pin")
  /** `inheritedFiles` names the directory of the bytes alone: `files` and `data_dir` stay unset beside it. */
  private[chronicle] val InheritedExcludes = s"$InheritedKey excludes files and data_dir: an inherited directory is selected by $InheritedKey alone"

  /** The MongoDB settings the server takes from a validated section: as read, or, with `inheritedFiles`, the inherited
    * directory `{"directory": ABSOLUTE, "pin": {"version", "archive", "nonce", "device", "inode"}}` (exactly these members,
    * every one required, nothing defaulted). */
  def settings(cursor: HCursor, read: NativeStoreSettings.Mongo): Decoder.Result[NativeStoreSettings.Mongo] = {
    val member = cursor.downField(InheritedKey)
    def refuse[A](reason: String, at: ACursor = member): Decoder.Result[A] = Left(DecodingFailure(reason, at.history))
    def exactly(at: ACursor, keys: Set[String], reason: String): Decoder.Result[HCursor] =
      at.success.filter(_.keys.exists(_.toSet == keys)).toRight(DecodingFailure(reason, at.history))
    member.focus match {
      case None => Right(read)
      case Some(_) if cursor.downField("files").focus.nonEmpty || cursor.downField("data_dir").focus.nonEmpty => refuse(InheritedExcludes)
      case Some(_) => for {
        section <- exactly(member, Members, Inherited)
        where = section.downField("directory")
        text <- where.as[String].left.map(_ => DecodingFailure(InheritedDirectory, where.history))
        directory <- NativeStoreSettings.absolute(where, s"$InheritedKey.directory", text)
        pinned <- exactly(section.downField("pin"), PinMembers, InheritedPin)
        pin <- Try {
          def uuid(key: String): UUID = {
            val value = pinned.get[String](key).toTry.get
            val parsed = UUID.fromString(value)
            require(parsed.toString == value)
            parsed
          }
          def number(key: String): Long = { val n = pinned.get[Long](key).toTry.get; require(n >= 0L); n }
          RootBinding(pinned.get[Int]("version").toTry.get, uuid("archive"), uuid("nonce"), number("device"), number("inode"))
        }.toEither.left.map(_ => DecodingFailure(InheritedPin, pinned.history))
      } yield read.copy(placement = NativeStoreSettings.Placement.Inherited(directory, pin, Bounds.Production))
    }
  }
  /** The failures of `settings` that name their member. */
  def namedFailures: Set[String] = Set(Inherited, InheritedDirectory, InheritedPin, InheritedExcludes)

  val storeTransfer: Option[Opener] = Some(MongoCommandEndpoint.opener)
  val filesTransfer: Option[FilesOpener] = None
}
