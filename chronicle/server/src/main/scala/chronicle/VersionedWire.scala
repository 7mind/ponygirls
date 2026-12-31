package chronicle

import baboon.runtime.shared.BaboonBinCodec
import chronicle.api.*
import ponygirls.wire.Ueba

/** The sole supported protocol codec boundary, scoped to the application DI graph. */
final class VersionedWire {
  def decode[A](codec: BaboonBinCodec[A],bytes: Array[Byte]): A =
    Ueba.decode(codec,bytes).fold(_ => throw DomainError("invalid","invalid payload"),identity)

  /** The initial frame always carries the opt-in bit. Never probe a second codec on malformed input. */
  def decodeOffer(bytes: Array[Byte]): (ClientEnvelope,Boolean) = {
    val offer=decode(ArchiveHelpOffer.codecUeba,bytes)
    (ClientEnvelope(offer.requestId,offer.operation),offer.wantArchiveReader)
  }
  def decodeClient(version: String,bytes: Array[Byte]): ClientEnvelope = {
    Check(version==Wire.versions.current,"version-mismatch","unsupported API version")
    decode(ClientEnvelope.codecUeba,bytes)
  }
  def encodeServer(version: String,envelope: ServerEnvelope): Array[Byte] = {
    Check(version==Wire.versions.current,"version-mismatch","unsupported API version")
    Ueba.encode(ServerEnvelope.codecUeba,envelope)
  }
}
