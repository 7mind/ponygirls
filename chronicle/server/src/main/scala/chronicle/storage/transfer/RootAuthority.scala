package chronicle.storage.transfer

import chronicle.storage.files.RootBinding
import java.nio.ByteBuffer
import java.util.UUID
import Manifest.*

/** A database decision about one physical root, not authority to touch the directory. */
private[chronicle] enum RootReceipt {
  case Handoff(intent: RootHandoff)
  case Reclaim(proof: RootReclaim)
}

private[chronicle] object RootAuthority {
  /** Full digest for the root stamp. Recomputing this name does not establish a committed intent. */
  def handoffDigest(root: RootBinding, retirement: Retirement): Digest = {
    val r = retirement.reservation
    val v = retirement.verified
    demand(r.placement == Placement.Files(root) && r.frozen.header.archive == root.archive &&
      v.reservation == r && v.readHead.target == r.target && v.verifiedHead.target == r.target && v.readHead != v.verifiedHead,
      Refusal.RootAuthority)
    Manifest.frameDigest("chronicle-root-handoff-v1", root.encode.toVector, r.binding.bytes,
      v.readHead.identity.bytes, v.verifiedHead.identity.bytes, Manifest.uuidBytes(retirement.transition))
  }

  /** Expected intent for comparison only. The transition uses the digest prefix without rewriting UUID bits. */
  def handoff(root: RootBinding, retirement: Retirement): RootHandoff = {
    val bytes = ByteBuffer.wrap(handoffDigest(root, retirement).bytes.toArray)
    RootHandoff(root, retirement, new UUID(bytes.getLong(), bytes.getLong()))
  }
}
