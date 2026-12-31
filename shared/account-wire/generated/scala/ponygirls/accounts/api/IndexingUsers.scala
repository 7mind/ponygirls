import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class IndexingUsers(
    users: List[IndexingUser]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingUsers.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingUsers.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingUsers.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingUsers.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingUsers.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingUsers.baboonMinReaderVersions
  }
  
  object IndexingUsers {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#IndexingUsers"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingUsers] = IndexingUsers_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingUsers] = IndexingUsers_UEBACodec.instance
  }
  
  object IndexingUsers_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingUsers, BaboonJsonCodec[IndexingUsers]] {
    def encode(ctx: BaboonCodecContext, value: IndexingUsers): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "users" -> Json.fromValues(value.users.map(e => IndexingUser_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingUsers] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            users <- getField(jsonObject, "users").flatMap(v => decodeList(IndexingUser_JsonCodec.circeDecoder)(v.hcursor))
          } yield IndexingUsers(users)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingUsers: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingUsers.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingUsers.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingUsers.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingUsers]] = Lazy(IndexingUsers_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingUsers]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingUsers] = LazyInstance.value
  }
  
  
  object IndexingUsers_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingUsers, BaboonBinCodec[IndexingUsers]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingUsers): Unit = {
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
              // users: #lst[ponygirls.accounts.api/:#IndexingUser]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.users.size)
              value.users.foreach {
                i =>
                  IndexingUser_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.users.size)
        value.users.foreach {
          i =>
            IndexingUser_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingUsers] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingUsers(
            users = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => IndexingUser_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // users: #lst[ponygirls.accounts.api/:#IndexingUser]
      1
    }
  
    def baboonDomainVersion: String = IndexingUsers.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingUsers.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingUsers.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingUsers]] = Lazy(IndexingUsers_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingUsers]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingUsers] = LazyInstance.value
  }
}