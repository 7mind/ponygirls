package reins

import baboon.runtime.shared.{BaboonCodecContext, BaboonJsonCodec}
import io.circe.parser.parse
import ponygirls.losslessjson.LosslessJson
import reins.api.{ClientFrame, Failure, VersionInfo}

object Wire {
  val Version = ClientFrame.baboonDomainVersion
  val Protocol = s"reins.$Version"
  val Versions = VersionInfo(Version, Version)
  val FrameBytes = 1024 * 1024
  private val Bounds = LosslessJson.Limits(FrameBytes, 24, 16, 16)
  private val Context = BaboonCodecContext.Default

  def encode[A](codec: BaboonJsonCodec[A], value: A): String = codec.encode(Context, value).noSpaces

  // Baboon accepts extra fields for evolution. A command in the negotiated
  // version must identify exactly one action, including all its fields.
  def decode[A](codec: BaboonJsonCodec[A], raw: String): Either[Failure.Invalid.type, A] = for {
    _ <- LosslessJson.parse(raw, Bounds).left.map(_ => Failure.Invalid)
    json <- parse(raw).left.map(_ => Failure.Invalid)
    value <- codec.decode(Context, json).left.map(_ => Failure.Invalid)
    _ <- Either.cond(codec.encode(Context, value) == json, (), Failure.Invalid)
  } yield value
}
