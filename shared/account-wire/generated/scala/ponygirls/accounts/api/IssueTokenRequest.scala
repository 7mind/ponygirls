import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class IssueTokenRequest(
    name: String,
    scopes: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IssueTokenRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = IssueTokenRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IssueTokenRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IssueTokenRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IssueTokenRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IssueTokenRequest.baboonMinReaderVersions
  }
  
  object IssueTokenRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#IssueTokenRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IssueTokenRequest] = IssueTokenRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IssueTokenRequest] = IssueTokenRequest_UEBACodec.instance
  }
  
  object IssueTokenRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[IssueTokenRequest, BaboonJsonCodec[IssueTokenRequest]] {
    def encode(ctx: BaboonCodecContext, value: IssueTokenRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> Json.fromString(value.name),
        "scopes" -> Json.fromValues(value.scopes.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IssueTokenRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield IssueTokenRequest(name,scopes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IssueTokenRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IssueTokenRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssueTokenRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssueTokenRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IssueTokenRequest]] = Lazy(IssueTokenRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IssueTokenRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IssueTokenRequest] = LazyInstance.value
  }
  
  
  object IssueTokenRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[IssueTokenRequest, BaboonBinCodec[IssueTokenRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IssueTokenRequest): Unit = {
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
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // scopes: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.scopes.size)
              value.scopes.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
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
        BaboonBinTools.writeString(writer, value.name)
        writer.writeInt(value.scopes.size)
        value.scopes.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IssueTokenRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IssueTokenRequest(
            name = _root_.ponygirls.wire.Ueba.string(wire),
            scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // scopes: #lst[#str]
      2
    }
  
    def baboonDomainVersion: String = IssueTokenRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssueTokenRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssueTokenRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IssueTokenRequest]] = Lazy(IssueTokenRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IssueTokenRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IssueTokenRequest] = LazyInstance.value
  }
}