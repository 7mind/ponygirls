import scala.util.Try
import io.circe.Decoder.decodeBoolean
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Switches(
    signup: Boolean,
    approval: Boolean,
    enrollment: Boolean,
    reset: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Switches.baboonDomainVersion
    override def baboonDomainIdentifier: String = Switches.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Switches.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Switches.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Switches.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Switches.baboonMinReaderVersions
  }
  
  object Switches {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Switches"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Switches] = Switches_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Switches] = Switches_UEBACodec.instance
  }
  
  object Switches_JsonCodec extends BaboonJsonCodec.BaseGenerated[Switches, BaboonJsonCodec[Switches]] {
    def encode(ctx: BaboonCodecContext, value: Switches): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "signup" -> Json.fromBoolean(value.signup),
        "approval" -> Json.fromBoolean(value.approval),
        "enrollment" -> Json.fromBoolean(value.enrollment),
        "reset" -> Json.fromBoolean(value.reset)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Switches] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            signup <- getField(jsonObject, "signup").flatMap(v => decodeBoolean(v.hcursor))
            approval <- getField(jsonObject, "approval").flatMap(v => decodeBoolean(v.hcursor))
            enrollment <- getField(jsonObject, "enrollment").flatMap(v => decodeBoolean(v.hcursor))
            reset <- getField(jsonObject, "reset").flatMap(v => decodeBoolean(v.hcursor))
          } yield Switches(signup,approval,enrollment,reset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Switches: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Switches.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Switches.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Switches.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Switches]] = Lazy(Switches_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Switches]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Switches] = LazyInstance.value
  }
  
  
  object Switches_UEBACodec extends BaboonBinCodec.BaseGenerated[Switches, BaboonBinCodec[Switches]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Switches): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      var header: Byte = 0b0000000;
      
      if (ctx.useIndices) {
        header = (header | 0b0000001).toByte
        writer.writeByte(header.toInt)
        val writeMemoryStream = new ByteArrayOutputStream()
        try  {
          val fakeWriter = new LEDataOutputStream(writeMemoryStream)
          try {
            {
              // signup: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.signup)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // approval: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.approval)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // enrollment: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.enrollment)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // reset: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.reset)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
          } finally {
            fakeWriter.close()
          }
          writeMemoryStream.flush()
          writer.write(writeMemoryStream.toByteArray)
        } finally {
            writeMemoryStream.close()
        }
      } else {
        writer.writeByte(header.toInt)
        writer.writeBoolean(value.signup)
        writer.writeBoolean(value.approval)
        writer.writeBoolean(value.enrollment)
        writer.writeBoolean(value.reset)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Switches] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Switches(
            signup = _root_.ponygirls.wire.Ueba.flag(wire),
            approval = _root_.ponygirls.wire.Ueba.flag(wire),
            enrollment = _root_.ponygirls.wire.Ueba.flag(wire),
            reset = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Switches.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Switches.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Switches.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Switches]] = Lazy(Switches_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Switches]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Switches] = LazyInstance.value
  }
}