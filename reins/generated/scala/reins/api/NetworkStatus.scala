import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class NetworkStatus(
    state: NetworkState,
    url: String,
    failure: Option[NetworkFailure],
    detail: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = NetworkStatus.baboonDomainVersion
    override def baboonDomainIdentifier: String = NetworkStatus.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = NetworkStatus.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = NetworkStatus.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = NetworkStatus.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = NetworkStatus.baboonMinReaderVersions
  }
  
  object NetworkStatus {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#NetworkStatus"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[NetworkStatus] = NetworkStatus_JsonCodec.instance
    def codecUeba: BaboonBinCodec[NetworkStatus] = NetworkStatus_UEBACodec.instance
  }
  
  object NetworkStatus_JsonCodec extends BaboonJsonCodec.BaseGenerated[NetworkStatus, BaboonJsonCodec[NetworkStatus]] {
    def encode(ctx: BaboonCodecContext, value: NetworkStatus): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "state" -> NetworkState_JsonCodec.instance.encode(ctx, value.state),
        "url" -> Json.fromString(value.url),
        "failure" -> value.failure.map(v => NetworkFailure_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "detail" -> value.detail.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            state <- getField(jsonObject, "state").flatMap(v => NetworkState_JsonCodec.circeDecoder(v.hcursor))
            url <- getField(jsonObject, "url").flatMap(v => decodeString(v.hcursor))
            failure <- getField(jsonObject, "failure").flatMap(v => decodeOption(NetworkFailure_JsonCodec.circeDecoder)(v.hcursor))
            detail <- getField(jsonObject, "detail").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield NetworkStatus(state,url,failure,detail)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to NetworkStatus: object expected"))
      }
    }
  
    def baboonDomainVersion: String = NetworkStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = NetworkStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = NetworkStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkStatus]] = Lazy(NetworkStatus_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkStatus]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[NetworkStatus] = LazyInstance.value
  }
  
  
  object NetworkStatus_UEBACodec extends BaboonBinCodec.BaseGenerated[NetworkStatus, BaboonBinCodec[NetworkStatus]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: NetworkStatus): Unit = {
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
              // state: reins.api/:#NetworkState
              val before = writeMemoryStream.size()
              NetworkState_UEBACodec.instance.encode(ctx, fakeWriter, value.state)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // url: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.url)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // failure: #opt[reins.api/:#NetworkFailure]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.failure.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                NetworkFailure_UEBACodec.instance.encode(ctx, fakeWriter, value.failure.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // detail: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.detail.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.detail.get)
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
        NetworkState_UEBACodec.instance.encode(ctx, writer, value.state)
        BaboonBinTools.writeString(writer, value.url)
        if (value.failure.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          NetworkFailure_UEBACodec.instance.encode(ctx, writer, value.failure.get)
        }
        if (value.detail.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.detail.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, NetworkStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          NetworkStatus(
            state = NetworkState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            url = _root_.ponygirls.wire.Ueba.string(wire),
            failure = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(NetworkFailure_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            detail = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // url: #str
      // failure: #opt[reins.api/:#NetworkFailure]
      // detail: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = NetworkStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = NetworkStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = NetworkStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[NetworkStatus]] = Lazy(NetworkStatus_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[NetworkStatus]] = cachedLazyInstance
    override def instance: BaboonBinCodec[NetworkStatus] = LazyInstance.value
  }
}