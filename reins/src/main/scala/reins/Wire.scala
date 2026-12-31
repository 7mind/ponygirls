package reins

import baboon.runtime.shared.BaboonBinCodec
import ponygirls.wire.Ueba
import reins.api.{ClientFrame, Failure, VersionInfo}

object Wire {
  val Version = ClientFrame.baboonDomainVersion
  val Protocol = s"reins.ueba.$Version"
  val Versions = VersionInfo(Version, Version)
  val FrameBytes = 1024 * 1024

  // NUL is a valid Unicode scalar, but not valid Reins text (including nested
  // inbox fields). The compact codec already checks UTF-8 and exact framing.
  private def valid(value: Any): Boolean = value match {
    case s: String => !s.contains('\u0000')
    case xs: Iterable[?] => xs.forall(valid)
    case p: Product => p.productIterator.forall(valid)
    case _ => true
  }

  def decode[A](codec: BaboonBinCodec[A], bytes: Array[Byte]): Either[Failure.Invalid.type, A] =
    Ueba.decode(codec, bytes).left.map(_ => Failure.Invalid).filterOrElse(valid, Failure.Invalid)
}
