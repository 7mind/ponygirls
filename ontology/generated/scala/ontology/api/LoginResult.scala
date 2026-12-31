import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class LoginResult(
    identity: Identity,
    versions: VersionInfo
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = LoginResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = LoginResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = LoginResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = LoginResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = LoginResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = LoginResult.baboonMinReaderVersions
  }
  
  object LoginResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#LoginResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[LoginResult] = LoginResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[LoginResult] = LoginResult_UEBACodec.instance
  }
  
  object LoginResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[LoginResult, BaboonJsonCodec[LoginResult]] {
    def encode(ctx: BaboonCodecContext, value: LoginResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "identity" -> Identity_JsonCodec.instance.encode(ctx, value.identity),
        "versions" -> VersionInfo_JsonCodec.instance.encode(ctx, value.versions)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, LoginResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            identity <- getField(jsonObject, "identity").flatMap(v => Identity_JsonCodec.circeDecoder(v.hcursor))
            versions <- getField(jsonObject, "versions").flatMap(v => VersionInfo_JsonCodec.circeDecoder(v.hcursor))
          } yield LoginResult(identity,versions)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to LoginResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = LoginResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LoginResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LoginResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[LoginResult]] = Lazy(LoginResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[LoginResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[LoginResult] = LazyInstance.value
  }
  
  
  object LoginResult_UEBACodec extends BaboonBinCodec.BaseGenerated[LoginResult, BaboonBinCodec[LoginResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: LoginResult): Unit = {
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
              // identity: ontology.api/:#Identity
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Identity_UEBACodec.instance.encode(ctx, fakeWriter, value.identity)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // versions: ontology.api/:#VersionInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              VersionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.versions)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        Identity_UEBACodec.instance.encode(ctx, writer, value.identity)
        VersionInfo_UEBACodec.instance.encode(ctx, writer, value.versions)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, LoginResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          LoginResult(
            identity = Identity_UEBACodec.instance.decode(ctx, wire).toTry.get,
            versions = VersionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // identity: ontology.api/:#Identity
      // versions: ontology.api/:#VersionInfo
      2
    }
  
    def baboonDomainVersion: String = LoginResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LoginResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LoginResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[LoginResult]] = Lazy(LoginResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[LoginResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[LoginResult] = LazyInstance.value
  }
}