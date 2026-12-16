package chronicle.posix

import java.nio.file.{OpenOption, StandardOpenOption}

/** An inode's identity: Linux st_dev and st_ino as their full unsigned bit patterns in a Long each. Compared as a
  * numeric pair; the JDK's `unix:dev` and `unix:ino` attributes (Longs) of the same inode are equal to these values. */
private[chronicle] final case class PosixIdentity(device: Long, inode: Long)

private[chronicle] enum PosixKind extends java.lang.Enum[PosixKind] {
  case Regular, Directory, Symlink, Other
}

/** The facts of one inode, as the bridge's stat (held descriptor) or statAt (a name, not followed) read them: device,
  * inode, owner uid, the FULL st_mode (type bits, set-user-id, set-group-id, sticky and permission bits) and the link
  * count, each widened without a signed 32-bit step (unsigned 64-bit values keep their bit pattern). */
private[chronicle] final case class PosixStat(device: Long, inode: Long, owner: Long, mode: Long, links: Long) {
  def identity: PosixIdentity = PosixIdentity(device, inode)
  def kind: PosixKind = mode & PosixStat.TypeMask match {
    case PosixStat.RegularType => PosixKind.Regular
    case PosixStat.DirectoryType => PosixKind.Directory
    case PosixStat.SymlinkType => PosixKind.Symlink
    case _ => PosixKind.Other
  }
  def isRegular: Boolean = kind == PosixKind.Regular
  def isDirectory: Boolean = kind == PosixKind.Directory
  /** Set-user-id, set-group-id, sticky and permission bits (mode & 07777). */
  def permissions: Int = (mode & PosixStat.PermissionMask).toInt
  /** Whether the owner is `uid` as the JDK reports a uid (a signed Integer), compared as the unsigned value it encodes. */
  def ownedBy(uid: Int): Boolean = owner == Integer.toUnsignedLong(uid)
  /** Throws [[PosixIdentityMismatch]] unless this inode is `expected`. */
  def requireIdentity(expected: PosixIdentity): Unit = if (identity != expected) throw new PosixIdentityMismatch()
}

private[chronicle] object PosixStat {
  private val TypeMask = Integer.parseInt("170000", 8).toLong
  private val RegularType = Integer.parseInt("100000", 8).toLong
  private val DirectoryType = Integer.parseInt("40000", 8).toLong
  private val SymlinkType = Integer.parseInt("120000", 8).toLong
  private val PermissionMask = Integer.parseInt("7777", 8).toLong

  private[posix] def of(facts: Array[Long]): PosixStat = {
    if (facts == null || facts.length != 5) throw new IllegalStateException("the bridge returned malformed inode facts")
    PosixStat(facts(0), facts(1), facts(2), facts(3), facts(4))
  }
}

/** The access of an existing regular file's channel: exactly these options, no creation, no truncation. */
private[chronicle] enum PosixExisting(private[posix] val writable: Boolean, private[posix] val options: Seq[OpenOption])
    extends java.lang.Enum[PosixExisting] {
  case Read extends PosixExisting(false, Seq(StandardOpenOption.READ))
  case ReadWrite extends PosixExisting(true, Seq(StandardOpenOption.READ, StandardOpenOption.WRITE))
}

/** The access of a newly and exclusively created regular file's channel. */
private[chronicle] enum PosixCreated(private[posix] val options: Seq[OpenOption]) extends java.lang.Enum[PosixCreated] {
  case Write extends PosixCreated(Seq(StandardOpenOption.WRITE))
  case ReadWrite extends PosixCreated(Seq(StandardOpenOption.READ, StandardOpenOption.WRITE))
}

/** A bounded listing: every name, or the statement that the directory has more than `cap` entries (no names). */
private[chronicle] enum PosixListing {
  case Complete(names: Vector[String])
  case Exceeds(cap: Int)
}
