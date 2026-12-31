package ponygirls.wire

import baboon.runtime.shared.{BaboonBinCodec, BaboonCodecContext, LEDataInputStream, LEDataOutputStream}
import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import scala.util.Try

/** One compact Baboon value per already size-bounded transport frame. */
object Ueba {
  val MediaType = "application/x-baboon-ueba"

  def encode[A](codec: BaboonBinCodec[A], value: A): Array[Byte] = {
    val bytes = new ByteArrayOutputStream()
    val output = new LEDataOutputStream(bytes) {
      override def writeDouble(number: Double): Unit = {
        require(number.isFinite, "invalid UEBA F64")
        super.writeDouble(number)
      }
    }
    codec.encode(BaboonCodecContext.Compact, output, value)
    bytes.toByteArray
  }

  def decode[A](codec: BaboonBinCodec[A], bytes: Array[Byte]): Either[Throwable, A] = Try {
    val frame = new ByteArrayInputStream(bytes)
    val input = new LEDataInputStream(frame) {
      override def available(): Int = frame.available()
      override def readDouble(): Double = {
        val number = super.readDouble()
        require(number.isFinite, "invalid UEBA F64")
        number
      }
    }
    val result = codec.decode(BaboonCodecContext.Compact, input).toTry.get
    require(frame.available() == 0, "trailing UEBA bytes")
    result
  }.toEither

  // The pinned generator otherwise accepts non-zero option/boolean markers and negative counts,
  // and allocates strings before checking that the frame contains their bytes.
  def flag(input: LEDataInputStream): Boolean = input.readUnsignedByte() match {
    case 0 => false
    case 1 => true
    case _ => throw new IllegalArgumentException("invalid UEBA flag")
  }

  def header(input: LEDataInputStream): Either[Throwable, Int] = Try {
    require(input.readUnsignedByte() == 0, "expected compact UEBA")
    0
  }.toEither

  def count(input: LEDataInputStream): Int = {
    val n = input.readInt()
    require(n >= 0 && n <= input.available(), "invalid UEBA collection length")
    n
  }

  def string(input: LEDataInputStream): String = {
    var shift = 0
    var size = 0
    var part = input.readUnsignedByte()
    while ((part & 0x80) != 0) {
      require(shift < 28, "invalid UEBA length")
      size |= (part & 0x7f) << shift
      shift += 7
      part = input.readUnsignedByte()
    }
    require((shift == 0 || part != 0) && (shift < 28 || part <= 7), "invalid UEBA length")
    size |= part << shift
    require(size <= input.available(), "truncated UEBA string")
    val bytes = new Array[Byte](size)
    input.readFully(bytes)
    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString
  }
}
