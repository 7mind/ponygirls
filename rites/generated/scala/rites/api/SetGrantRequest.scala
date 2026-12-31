import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class SetGrantRequest(
    repositoryId: String,
    userId: String,
    role: Option[GrantRole],
    expectedRevision: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SetGrantRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SetGrantRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SetGrantRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SetGrantRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SetGrantRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SetGrantRequest.baboonMinReaderVersions
  }
  
  object SetGrantRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#SetGrantRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SetGrantRequest] = SetGrantRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SetGrantRequest] = SetGrantRequest_UEBACodec.instance
  }
  
  object SetGrantRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SetGrantRequest, BaboonJsonCodec[SetGrantRequest]] {
    def encode(ctx: BaboonCodecContext, value: SetGrantRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "repositoryId" -> Json.fromString(value.repositoryId),
        "userId" -> Json.fromString(value.userId),
        "role" -> value.role.map(v => GrantRole_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "expectedRevision" -> Json.fromInt(value.expectedRevision)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SetGrantRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            repositoryId <- getField(jsonObject, "repositoryId").flatMap(v => decodeString(v.hcursor))
            userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            role <- getField(jsonObject, "role").flatMap(v => decodeOption(GrantRole_JsonCodec.circeDecoder)(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield SetGrantRequest(repositoryId,userId,role,expectedRevision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SetGrantRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SetGrantRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetGrantRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetGrantRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SetGrantRequest]] = Lazy(SetGrantRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SetGrantRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SetGrantRequest] = LazyInstance.value
  }
  
  
  object SetGrantRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SetGrantRequest, BaboonBinCodec[SetGrantRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SetGrantRequest): Unit = {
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
              // repositoryId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.repositoryId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // userId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.userId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // role: #opt[rites.api/:#GrantRole]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.role.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                GrantRole_UEBACodec.instance.encode(ctx, fakeWriter, value.role.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // expectedRevision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.expectedRevision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.repositoryId)
        BaboonBinTools.writeString(writer, value.userId)
        if (value.role.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          GrantRole_UEBACodec.instance.encode(ctx, writer, value.role.get)
        }
        writer.writeInt(value.expectedRevision)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SetGrantRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SetGrantRequest(
            repositoryId = _root_.ponygirls.wire.Ueba.string(wire),
            userId = _root_.ponygirls.wire.Ueba.string(wire),
            role = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(GrantRole_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            expectedRevision = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // repositoryId: #str
      // userId: #str
      // role: #opt[rites.api/:#GrantRole]
      3
    }
  
    def baboonDomainVersion: String = SetGrantRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetGrantRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetGrantRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SetGrantRequest]] = Lazy(SetGrantRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SetGrantRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SetGrantRequest] = LazyInstance.value
  }
}