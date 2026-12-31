import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package chronicle.api {
  sealed trait Result extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Result.baboonDomainVersion
    override def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Result.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Result.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Result.baboonMinReaderVersions
  }
  
  object Result {
    final case class Hello(
      versions: VersionInfo,
      user: UserInfo
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Hello.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Hello.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Hello.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Hello.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Hello.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Hello.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Hello.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Hello.baboonAdtType
    }
    
    object Hello {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Hello"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Hello] = Result.Hello_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Hello] = Result.Hello_UEBACodec.instance
    }
    
    object Hello_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Hello, BaboonJsonCodec[Result.Hello]] {
      def encode(ctx: BaboonCodecContext, value: Result.Hello): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "versions" -> VersionInfo_JsonCodec.instance.encode(ctx, value.versions),
          "user" -> UserInfo_JsonCodec.instance.encode(ctx, value.user)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Hello] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              versions <- getField(jsonObject, "versions").flatMap(v => VersionInfo_JsonCodec.circeDecoder(v.hcursor))
              user <- getField(jsonObject, "user").flatMap(v => UserInfo_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Hello(versions,user)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Hello: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Hello.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Hello.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Hello.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Hello.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Hello.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Hello]] = Lazy(Result.Hello_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Hello]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Hello] = LazyInstance.value
    }
    
    
    object Hello_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Hello, BaboonBinCodec[Result.Hello]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Hello): Unit = {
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
                // versions: chronicle.api/:#VersionInfo
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                VersionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.versions)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // user: chronicle.api/:#UserInfo
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                UserInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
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
          VersionInfo_UEBACodec.instance.encode(ctx, writer, value.versions)
          UserInfo_UEBACodec.instance.encode(ctx, writer, value.user)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Hello] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Hello(
              versions = VersionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
              user = UserInfo_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // versions: chronicle.api/:#VersionInfo
        // user: chronicle.api/:#UserInfo
        2
      }
    
      def baboonDomainVersion: String = Result.Hello.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Hello.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Hello.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Hello.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Hello.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Hello]] = Lazy(Result.Hello_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Hello]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Hello] = LazyInstance.value
    }
         
    
    final case class HelloWithArchiveReader(
      versions: VersionInfo,
      user: UserInfo,
      archiveReader: String
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.HelloWithArchiveReader.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.HelloWithArchiveReader.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.HelloWithArchiveReader.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.HelloWithArchiveReader.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.HelloWithArchiveReader.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.HelloWithArchiveReader.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.HelloWithArchiveReader.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.HelloWithArchiveReader.baboonAdtType
    }
    
    object HelloWithArchiveReader {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#HelloWithArchiveReader"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.HelloWithArchiveReader] = Result.HelloWithArchiveReader_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.HelloWithArchiveReader] = Result.HelloWithArchiveReader_UEBACodec.instance
    }
    
    object HelloWithArchiveReader_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.HelloWithArchiveReader, BaboonJsonCodec[Result.HelloWithArchiveReader]] {
      def encode(ctx: BaboonCodecContext, value: Result.HelloWithArchiveReader): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "versions" -> VersionInfo_JsonCodec.instance.encode(ctx, value.versions),
          "user" -> UserInfo_JsonCodec.instance.encode(ctx, value.user),
          "archiveReader" -> Json.fromString(value.archiveReader)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.HelloWithArchiveReader] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              versions <- getField(jsonObject, "versions").flatMap(v => VersionInfo_JsonCodec.circeDecoder(v.hcursor))
              user <- getField(jsonObject, "user").flatMap(v => UserInfo_JsonCodec.circeDecoder(v.hcursor))
              archiveReader <- getField(jsonObject, "archiveReader").flatMap(v => decodeString(v.hcursor))
            } yield Result.HelloWithArchiveReader(versions,user,archiveReader)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to HelloWithArchiveReader: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.HelloWithArchiveReader.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.HelloWithArchiveReader.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.HelloWithArchiveReader.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.HelloWithArchiveReader.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.HelloWithArchiveReader.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.HelloWithArchiveReader]] = Lazy(Result.HelloWithArchiveReader_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.HelloWithArchiveReader]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.HelloWithArchiveReader] = LazyInstance.value
    }
    
    
    object HelloWithArchiveReader_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.HelloWithArchiveReader, BaboonBinCodec[Result.HelloWithArchiveReader]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.HelloWithArchiveReader): Unit = {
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
                // versions: chronicle.api/:#VersionInfo
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                VersionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.versions)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // user: chronicle.api/:#UserInfo
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                UserInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // archiveReader: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.archiveReader)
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
          VersionInfo_UEBACodec.instance.encode(ctx, writer, value.versions)
          UserInfo_UEBACodec.instance.encode(ctx, writer, value.user)
          BaboonBinTools.writeString(writer, value.archiveReader)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.HelloWithArchiveReader] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.HelloWithArchiveReader(
              versions = VersionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
              user = UserInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
              archiveReader = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // versions: chronicle.api/:#VersionInfo
        // user: chronicle.api/:#UserInfo
        // archiveReader: #str
        3
      }
    
      def baboonDomainVersion: String = Result.HelloWithArchiveReader.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.HelloWithArchiveReader.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.HelloWithArchiveReader.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.HelloWithArchiveReader.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.HelloWithArchiveReader.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.HelloWithArchiveReader]] = Lazy(Result.HelloWithArchiveReader_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.HelloWithArchiveReader]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.HelloWithArchiveReader] = LazyInstance.value
    }
         
    
    final case class Pong(
      nonce: String
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Pong.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Pong.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Pong.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Pong.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Pong.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Pong.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Pong.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Pong.baboonAdtType
    }
    
    object Pong {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Pong"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Pong] = Result.Pong_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Pong] = Result.Pong_UEBACodec.instance
    }
    
    object Pong_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Pong, BaboonJsonCodec[Result.Pong]] {
      def encode(ctx: BaboonCodecContext, value: Result.Pong): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "nonce" -> Json.fromString(value.nonce)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Pong] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              nonce <- getField(jsonObject, "nonce").flatMap(v => decodeString(v.hcursor))
            } yield Result.Pong(nonce)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Pong: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Pong.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Pong.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Pong.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Pong.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Pong.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Pong]] = Lazy(Result.Pong_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Pong]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Pong] = LazyInstance.value
    }
    
    
    object Pong_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Pong, BaboonBinCodec[Result.Pong]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Pong): Unit = {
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
                // nonce: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.nonce)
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
          BaboonBinTools.writeString(writer, value.nonce)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Pong] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Pong(
              nonce = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // nonce: #str
        1
      }
    
      def baboonDomainVersion: String = Result.Pong.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Pong.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Pong.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Pong.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Pong.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Pong]] = Lazy(Result.Pong_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Pong]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Pong] = LazyInstance.value
    }
         
    
    final case class Whoami(
      user: UserInfo
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Whoami.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Whoami.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Whoami.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Whoami.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Whoami.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Whoami.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Whoami.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Whoami.baboonAdtType
    }
    
    object Whoami {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Whoami"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Whoami] = Result.Whoami_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Whoami] = Result.Whoami_UEBACodec.instance
    }
    
    object Whoami_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Whoami, BaboonJsonCodec[Result.Whoami]] {
      def encode(ctx: BaboonCodecContext, value: Result.Whoami): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "user" -> UserInfo_JsonCodec.instance.encode(ctx, value.user)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Whoami] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              user <- getField(jsonObject, "user").flatMap(v => UserInfo_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Whoami(user)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Whoami: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Whoami.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Whoami.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Whoami.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Whoami.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Whoami.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Whoami]] = Lazy(Result.Whoami_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Whoami]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Whoami] = LazyInstance.value
    }
    
    
    object Whoami_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Whoami, BaboonBinCodec[Result.Whoami]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Whoami): Unit = {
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
                // user: chronicle.api/:#UserInfo
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                UserInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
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
          UserInfo_UEBACodec.instance.encode(ctx, writer, value.user)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Whoami] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Whoami(
              user = UserInfo_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // user: chronicle.api/:#UserInfo
        1
      }
    
      def baboonDomainVersion: String = Result.Whoami.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Whoami.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Whoami.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Whoami.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Whoami.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Whoami]] = Lazy(Result.Whoami_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Whoami]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Whoami] = LazyInstance.value
    }
         
    
    final case class Search(
      result: SearchResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Search.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Search.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Search.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Search.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Search.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Search.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Search.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Search.baboonAdtType
    }
    
    object Search {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Search"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Search] = Result.Search_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Search] = Result.Search_UEBACodec.instance
    }
    
    object Search_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Search, BaboonJsonCodec[Result.Search]] {
      def encode(ctx: BaboonCodecContext, value: Result.Search): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> SearchResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Search] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => SearchResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Search(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Search: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Search.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Search.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Search.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Search.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Search.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Search]] = Lazy(Result.Search_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Search]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Search] = LazyInstance.value
    }
    
    
    object Search_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Search, BaboonBinCodec[Result.Search]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Search): Unit = {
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
                // result: chronicle.api/:#SearchResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SearchResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          SearchResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Search] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Search(
              result = SearchResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#SearchResult
        1
      }
    
      def baboonDomainVersion: String = Result.Search.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Search.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Search.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Search.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Search.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Search]] = Lazy(Result.Search_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Search]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Search] = LazyInstance.value
    }
         
    
    final case class Session(
      result: SessionResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Session.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Session.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Session.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Session.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Session.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Session.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Session.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Session.baboonAdtType
    }
    
    object Session {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Session"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Session] = Result.Session_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Session] = Result.Session_UEBACodec.instance
    }
    
    object Session_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Session, BaboonJsonCodec[Result.Session]] {
      def encode(ctx: BaboonCodecContext, value: Result.Session): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> SessionResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Session] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => SessionResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Session(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Session: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Session.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Session.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Session.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Session.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Session.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Session]] = Lazy(Result.Session_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Session]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Session] = LazyInstance.value
    }
    
    
    object Session_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Session, BaboonBinCodec[Result.Session]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Session): Unit = {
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
                // result: chronicle.api/:#SessionResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SessionResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          SessionResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Session] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Session(
              result = SessionResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#SessionResult
        1
      }
    
      def baboonDomainVersion: String = Result.Session.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Session.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Session.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Session.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Session.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Session]] = Lazy(Result.Session_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Session]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Session] = LazyInstance.value
    }
         
    
    final case class Chunks(
      result: ChunksResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Chunks.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Chunks.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Chunks.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Chunks.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Chunks.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Chunks.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Chunks.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Chunks.baboonAdtType
    }
    
    object Chunks {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Chunks"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Chunks] = Result.Chunks_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Chunks] = Result.Chunks_UEBACodec.instance
    }
    
    object Chunks_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Chunks, BaboonJsonCodec[Result.Chunks]] {
      def encode(ctx: BaboonCodecContext, value: Result.Chunks): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ChunksResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Chunks] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ChunksResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Chunks(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Chunks: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Chunks.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Chunks.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Chunks.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Chunks.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Chunks.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Chunks]] = Lazy(Result.Chunks_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Chunks]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Chunks] = LazyInstance.value
    }
    
    
    object Chunks_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Chunks, BaboonBinCodec[Result.Chunks]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Chunks): Unit = {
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
                // result: chronicle.api/:#ChunksResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ChunksResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ChunksResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Chunks] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Chunks(
              result = ChunksResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ChunksResult
        1
      }
    
      def baboonDomainVersion: String = Result.Chunks.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Chunks.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Chunks.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Chunks.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Chunks.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Chunks]] = Lazy(Result.Chunks_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Chunks]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Chunks] = LazyInstance.value
    }
         
    
    final case class Messages(
      result: MessagesResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Messages.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Messages.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Messages.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Messages.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Messages.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Messages.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Messages.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Messages.baboonAdtType
    }
    
    object Messages {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Messages"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Messages] = Result.Messages_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Messages] = Result.Messages_UEBACodec.instance
    }
    
    object Messages_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Messages, BaboonJsonCodec[Result.Messages]] {
      def encode(ctx: BaboonCodecContext, value: Result.Messages): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> MessagesResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Messages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => MessagesResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Messages(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Messages: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Messages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Messages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Messages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Messages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Messages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Messages]] = Lazy(Result.Messages_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Messages]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Messages] = LazyInstance.value
    }
    
    
    object Messages_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Messages, BaboonBinCodec[Result.Messages]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Messages): Unit = {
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
                // result: chronicle.api/:#MessagesResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                MessagesResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          MessagesResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Messages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Messages(
              result = MessagesResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#MessagesResult
        1
      }
    
      def baboonDomainVersion: String = Result.Messages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Messages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Messages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Messages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Messages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Messages]] = Lazy(Result.Messages_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Messages]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Messages] = LazyInstance.value
    }
         
    
    final case class SessionMessageSearch(
      result: SessionMessageSearchResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.SessionMessageSearch.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.SessionMessageSearch.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.SessionMessageSearch.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.SessionMessageSearch.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.SessionMessageSearch.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.SessionMessageSearch.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.SessionMessageSearch.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.SessionMessageSearch.baboonAdtType
    }
    
    object SessionMessageSearch {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#SessionMessageSearch"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.SessionMessageSearch] = Result.SessionMessageSearch_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.SessionMessageSearch] = Result.SessionMessageSearch_UEBACodec.instance
    }
    
    object SessionMessageSearch_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.SessionMessageSearch, BaboonJsonCodec[Result.SessionMessageSearch]] {
      def encode(ctx: BaboonCodecContext, value: Result.SessionMessageSearch): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> SessionMessageSearchResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.SessionMessageSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => SessionMessageSearchResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.SessionMessageSearch(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to SessionMessageSearch: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.SessionMessageSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.SessionMessageSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.SessionMessageSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.SessionMessageSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.SessionMessageSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.SessionMessageSearch]] = Lazy(Result.SessionMessageSearch_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.SessionMessageSearch]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.SessionMessageSearch] = LazyInstance.value
    }
    
    
    object SessionMessageSearch_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.SessionMessageSearch, BaboonBinCodec[Result.SessionMessageSearch]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.SessionMessageSearch): Unit = {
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
                // result: chronicle.api/:#SessionMessageSearchResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SessionMessageSearchResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          SessionMessageSearchResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.SessionMessageSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.SessionMessageSearch(
              result = SessionMessageSearchResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#SessionMessageSearchResult
        1
      }
    
      def baboonDomainVersion: String = Result.SessionMessageSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.SessionMessageSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.SessionMessageSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.SessionMessageSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.SessionMessageSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.SessionMessageSearch]] = Lazy(Result.SessionMessageSearch_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.SessionMessageSearch]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.SessionMessageSearch] = LazyInstance.value
    }
         
    
    final case class MessageContext(
      result: MessageContextResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.MessageContext.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.MessageContext.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.MessageContext.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.MessageContext.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.MessageContext.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.MessageContext.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.MessageContext.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.MessageContext.baboonAdtType
    }
    
    object MessageContext {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#MessageContext"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.MessageContext] = Result.MessageContext_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.MessageContext] = Result.MessageContext_UEBACodec.instance
    }
    
    object MessageContext_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.MessageContext, BaboonJsonCodec[Result.MessageContext]] {
      def encode(ctx: BaboonCodecContext, value: Result.MessageContext): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> MessageContextResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.MessageContext] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => MessageContextResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.MessageContext(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to MessageContext: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.MessageContext.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.MessageContext.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.MessageContext.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.MessageContext.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.MessageContext.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.MessageContext]] = Lazy(Result.MessageContext_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.MessageContext]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.MessageContext] = LazyInstance.value
    }
    
    
    object MessageContext_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.MessageContext, BaboonBinCodec[Result.MessageContext]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.MessageContext): Unit = {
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
                // result: chronicle.api/:#MessageContextResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                MessageContextResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          MessageContextResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.MessageContext] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.MessageContext(
              result = MessageContextResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#MessageContextResult
        1
      }
    
      def baboonDomainVersion: String = Result.MessageContext.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.MessageContext.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.MessageContext.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.MessageContext.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.MessageContext.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.MessageContext]] = Lazy(Result.MessageContext_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.MessageContext]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.MessageContext] = LazyInstance.value
    }
         
    
    final case class Raw(
      result: RawResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Raw.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Raw.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Raw.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Raw.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Raw.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Raw.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Raw.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Raw.baboonAdtType
    }
    
    object Raw {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Raw"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Raw] = Result.Raw_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Raw] = Result.Raw_UEBACodec.instance
    }
    
    object Raw_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Raw, BaboonJsonCodec[Result.Raw]] {
      def encode(ctx: BaboonCodecContext, value: Result.Raw): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> RawResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Raw] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => RawResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Raw(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Raw: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Raw.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Raw.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Raw.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Raw.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Raw.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Raw]] = Lazy(Result.Raw_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Raw]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Raw] = LazyInstance.value
    }
    
    
    object Raw_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Raw, BaboonBinCodec[Result.Raw]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Raw): Unit = {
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
                // result: chronicle.api/:#RawResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                RawResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          RawResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Raw] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Raw(
              result = RawResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#RawResult
        1
      }
    
      def baboonDomainVersion: String = Result.Raw.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Raw.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Raw.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Raw.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Raw.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Raw]] = Lazy(Result.Raw_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Raw]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Raw] = LazyInstance.value
    }
         
    
    final case class Related(
      result: RelatedResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Related.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Related.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Related.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Related.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Related.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Related.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Related.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Related.baboonAdtType
    }
    
    object Related {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Related"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Related] = Result.Related_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Related] = Result.Related_UEBACodec.instance
    }
    
    object Related_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Related, BaboonJsonCodec[Result.Related]] {
      def encode(ctx: BaboonCodecContext, value: Result.Related): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> RelatedResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Related] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => RelatedResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Related(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Related: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Related.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Related.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Related.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Related.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Related.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Related]] = Lazy(Result.Related_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Related]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Related] = LazyInstance.value
    }
    
    
    object Related_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Related, BaboonBinCodec[Result.Related]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Related): Unit = {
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
                // result: chronicle.api/:#RelatedResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                RelatedResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          RelatedResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Related] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Related(
              result = RelatedResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#RelatedResult
        1
      }
    
      def baboonDomainVersion: String = Result.Related.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Related.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Related.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Related.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Related.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Related]] = Lazy(Result.Related_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Related]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Related] = LazyInstance.value
    }
         
    
    final case class Facets(
      result: FacetsResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Facets.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Facets.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Facets.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Facets.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Facets.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Facets.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Facets.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Facets.baboonAdtType
    }
    
    object Facets {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Facets"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Facets] = Result.Facets_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Facets] = Result.Facets_UEBACodec.instance
    }
    
    object Facets_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Facets, BaboonJsonCodec[Result.Facets]] {
      def encode(ctx: BaboonCodecContext, value: Result.Facets): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> FacetsResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Facets] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => FacetsResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Facets(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Facets: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Facets.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Facets.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Facets.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Facets.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Facets.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Facets]] = Lazy(Result.Facets_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Facets]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Facets] = LazyInstance.value
    }
    
    
    object Facets_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Facets, BaboonBinCodec[Result.Facets]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Facets): Unit = {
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
                // result: chronicle.api/:#FacetsResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                FacetsResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          FacetsResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Facets] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Facets(
              result = FacetsResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#FacetsResult
        1
      }
    
      def baboonDomainVersion: String = Result.Facets.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Facets.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Facets.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Facets.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Facets.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Facets]] = Lazy(Result.Facets_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Facets]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Facets] = LazyInstance.value
    }
         
    
    final case class CollectionStatus(
      result: CollectorStatusResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.CollectionStatus.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.CollectionStatus.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.CollectionStatus.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.CollectionStatus.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.CollectionStatus.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.CollectionStatus.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.CollectionStatus.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.CollectionStatus.baboonAdtType
    }
    
    object CollectionStatus {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#CollectionStatus"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.CollectionStatus] = Result.CollectionStatus_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.CollectionStatus] = Result.CollectionStatus_UEBACodec.instance
    }
    
    object CollectionStatus_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.CollectionStatus, BaboonJsonCodec[Result.CollectionStatus]] {
      def encode(ctx: BaboonCodecContext, value: Result.CollectionStatus): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> CollectorStatusResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.CollectionStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => CollectorStatusResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.CollectionStatus(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to CollectionStatus: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.CollectionStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.CollectionStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.CollectionStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.CollectionStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.CollectionStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.CollectionStatus]] = Lazy(Result.CollectionStatus_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.CollectionStatus]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.CollectionStatus] = LazyInstance.value
    }
    
    
    object CollectionStatus_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.CollectionStatus, BaboonBinCodec[Result.CollectionStatus]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.CollectionStatus): Unit = {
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
                // result: chronicle.api/:#CollectorStatusResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                CollectorStatusResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          CollectorStatusResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.CollectionStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.CollectionStatus(
              result = CollectorStatusResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#CollectorStatusResult
        1
      }
    
      def baboonDomainVersion: String = Result.CollectionStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.CollectionStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.CollectionStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.CollectionStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.CollectionStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.CollectionStatus]] = Lazy(Result.CollectionStatus_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.CollectionStatus]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.CollectionStatus] = LazyInstance.value
    }
         
    
    final case class Status(
      result: StatusResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Status.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Status.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Status.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Status.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Status.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Status.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Status.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Status.baboonAdtType
    }
    
    object Status {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Status"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Status] = Result.Status_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Status] = Result.Status_UEBACodec.instance
    }
    
    object Status_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Status, BaboonJsonCodec[Result.Status]] {
      def encode(ctx: BaboonCodecContext, value: Result.Status): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> StatusResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Status] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => StatusResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Status(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Status: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Status.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Status.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Status.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Status.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Status.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Status]] = Lazy(Result.Status_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Status]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Status] = LazyInstance.value
    }
    
    
    object Status_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Status, BaboonBinCodec[Result.Status]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Status): Unit = {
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
                // result: chronicle.api/:#StatusResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                StatusResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          StatusResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Status] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Status(
              result = StatusResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#StatusResult
        1
      }
    
      def baboonDomainVersion: String = Result.Status.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Status.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Status.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Status.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Status.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Status]] = Lazy(Result.Status_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Status]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Status] = LazyInstance.value
    }
         
    
    final case class Tokens(
      result: TokensResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Tokens.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Tokens.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Tokens.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Tokens.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Tokens.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Tokens.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Tokens.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Tokens.baboonAdtType
    }
    
    object Tokens {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Tokens"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Tokens] = Result.Tokens_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Tokens] = Result.Tokens_UEBACodec.instance
    }
    
    object Tokens_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Tokens, BaboonJsonCodec[Result.Tokens]] {
      def encode(ctx: BaboonCodecContext, value: Result.Tokens): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> TokensResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Tokens] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => TokensResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Tokens(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Tokens: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Tokens.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Tokens.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Tokens.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Tokens.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Tokens.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Tokens]] = Lazy(Result.Tokens_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Tokens]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Tokens] = LazyInstance.value
    }
    
    
    object Tokens_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Tokens, BaboonBinCodec[Result.Tokens]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Tokens): Unit = {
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
                // result: chronicle.api/:#TokensResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                TokensResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          TokensResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Tokens] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Tokens(
              result = TokensResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#TokensResult
        1
      }
    
      def baboonDomainVersion: String = Result.Tokens.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Tokens.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Tokens.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Tokens.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Tokens.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Tokens]] = Lazy(Result.Tokens_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Tokens]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Tokens] = LazyInstance.value
    }
         
    
    final case class Token(
      result: TokenResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Token.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Token.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Token.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Token.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Token.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Token.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Token.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Token.baboonAdtType
    }
    
    object Token {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Token"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Token] = Result.Token_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Token] = Result.Token_UEBACodec.instance
    }
    
    object Token_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Token, BaboonJsonCodec[Result.Token]] {
      def encode(ctx: BaboonCodecContext, value: Result.Token): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> TokenResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Token] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => TokenResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Token(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Token: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Token.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Token.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Token.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Token.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Token.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Token]] = Lazy(Result.Token_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Token]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Token] = LazyInstance.value
    }
    
    
    object Token_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Token, BaboonBinCodec[Result.Token]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Token): Unit = {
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
                // result: chronicle.api/:#TokenResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                TokenResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          TokenResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Token] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Token(
              result = TokenResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#TokenResult
        1
      }
    
      def baboonDomainVersion: String = Result.Token.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Token.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Token.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Token.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Token.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Token]] = Lazy(Result.Token_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Token]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Token] = LazyInstance.value
    }
         
    
    final case class Groups(
      result: GroupsResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Groups.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Groups.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Groups.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Groups.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Groups.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Groups.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Groups.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Groups.baboonAdtType
    }
    
    object Groups {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Groups"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Groups] = Result.Groups_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Groups] = Result.Groups_UEBACodec.instance
    }
    
    object Groups_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Groups, BaboonJsonCodec[Result.Groups]] {
      def encode(ctx: BaboonCodecContext, value: Result.Groups): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> GroupsResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Groups] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => GroupsResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Groups(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Groups: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Groups.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Groups.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Groups.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Groups.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Groups.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Groups]] = Lazy(Result.Groups_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Groups]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Groups] = LazyInstance.value
    }
    
    
    object Groups_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Groups, BaboonBinCodec[Result.Groups]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Groups): Unit = {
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
                // result: chronicle.api/:#GroupsResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                GroupsResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          GroupsResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Groups] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Groups(
              result = GroupsResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#GroupsResult
        1
      }
    
      def baboonDomainVersion: String = Result.Groups.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Groups.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Groups.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Groups.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Groups.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Groups]] = Lazy(Result.Groups_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Groups]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Groups] = LazyInstance.value
    }
         
    
    final case class Mutation(
      receipt: MutationReceipt
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Mutation.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Mutation.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Mutation.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Mutation.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Mutation.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Mutation.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Mutation.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Mutation.baboonAdtType
    }
    
    object Mutation {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Mutation"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Mutation] = Result.Mutation_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Mutation] = Result.Mutation_UEBACodec.instance
    }
    
    object Mutation_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Mutation, BaboonJsonCodec[Result.Mutation]] {
      def encode(ctx: BaboonCodecContext, value: Result.Mutation): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "receipt" -> MutationReceipt_JsonCodec.instance.encode(ctx, value.receipt)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Mutation] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              receipt <- getField(jsonObject, "receipt").flatMap(v => MutationReceipt_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Mutation(receipt)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Mutation: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Mutation.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Mutation.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Mutation.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Mutation.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Mutation.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Mutation]] = Lazy(Result.Mutation_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Mutation]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Mutation] = LazyInstance.value
    }
    
    
    object Mutation_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Mutation, BaboonBinCodec[Result.Mutation]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Mutation): Unit = {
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
                // receipt: chronicle.api/:#MutationReceipt
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                MutationReceipt_UEBACodec.instance.encode(ctx, fakeWriter, value.receipt)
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
          MutationReceipt_UEBACodec.instance.encode(ctx, writer, value.receipt)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Mutation] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Mutation(
              receipt = MutationReceipt_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // receipt: chronicle.api/:#MutationReceipt
        1
      }
    
      def baboonDomainVersion: String = Result.Mutation.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Mutation.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Mutation.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Mutation.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Mutation.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Mutation]] = Lazy(Result.Mutation_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Mutation]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Mutation] = LazyInstance.value
    }
         
    
    final case class Error(
      failure: Failure
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Error.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Error.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Error.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Error.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Error.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Error.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Error.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Error.baboonAdtType
    }
    
    object Error {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Error"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Error] = Result.Error_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Error] = Result.Error_UEBACodec.instance
    }
    
    object Error_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Error, BaboonJsonCodec[Result.Error]] {
      def encode(ctx: BaboonCodecContext, value: Result.Error): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "failure" -> Failure_JsonCodec.instance.encode(ctx, value.failure)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Error] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              failure <- getField(jsonObject, "failure").flatMap(v => Failure_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Error(failure)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Error: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Error.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Error.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Error.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Error.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Error.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Error]] = Lazy(Result.Error_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Error]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Error] = LazyInstance.value
    }
    
    
    object Error_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Error, BaboonBinCodec[Result.Error]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Error): Unit = {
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
                // failure: chronicle.api/:#Failure
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Failure_UEBACodec.instance.encode(ctx, fakeWriter, value.failure)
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
          Failure_UEBACodec.instance.encode(ctx, writer, value.failure)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Error] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Error(
              failure = Failure_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // failure: chronicle.api/:#Failure
        1
      }
    
      def baboonDomainVersion: String = Result.Error.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Error.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Error.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Error.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Error.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Error]] = Lazy(Result.Error_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Error]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Error] = LazyInstance.value
    }
         
    
    final case class Ping(
      nonce: String
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Ping.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Ping.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Ping.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Ping.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Ping.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Ping.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Ping.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Ping.baboonAdtType
    }
    
    object Ping {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Ping"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Ping] = Result.Ping_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Ping] = Result.Ping_UEBACodec.instance
    }
    
    object Ping_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Ping, BaboonJsonCodec[Result.Ping]] {
      def encode(ctx: BaboonCodecContext, value: Result.Ping): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "nonce" -> Json.fromString(value.nonce)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Ping] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              nonce <- getField(jsonObject, "nonce").flatMap(v => decodeString(v.hcursor))
            } yield Result.Ping(nonce)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Ping: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Ping.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Ping.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Ping.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Ping.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Ping.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Ping]] = Lazy(Result.Ping_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Ping]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Ping] = LazyInstance.value
    }
    
    
    object Ping_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Ping, BaboonBinCodec[Result.Ping]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Ping): Unit = {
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
                // nonce: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.nonce)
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
          BaboonBinTools.writeString(writer, value.nonce)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Ping] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Ping(
              nonce = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // nonce: #str
        1
      }
    
      def baboonDomainVersion: String = Result.Ping.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Ping.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Ping.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Ping.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Ping.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Ping]] = Lazy(Result.Ping_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Ping]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Ping] = LazyInstance.value
    }
         
    
    final case class Archive(
      result: ArchiveResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Archive.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Archive.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Archive.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Archive.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Archive.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Archive.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Archive.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Archive.baboonAdtType
    }
    
    object Archive {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Archive"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Archive] = Result.Archive_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Archive] = Result.Archive_UEBACodec.instance
    }
    
    object Archive_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Archive, BaboonJsonCodec[Result.Archive]] {
      def encode(ctx: BaboonCodecContext, value: Result.Archive): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ArchiveResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Archive] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ArchiveResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Archive(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Archive: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Archive.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Archive.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Archive.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Archive.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Archive.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Archive]] = Lazy(Result.Archive_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Archive]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Archive] = LazyInstance.value
    }
    
    
    object Archive_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Archive, BaboonBinCodec[Result.Archive]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Archive): Unit = {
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
                // result: chronicle.api/:#ArchiveResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ArchiveResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ArchiveResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Archive] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Archive(
              result = ArchiveResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ArchiveResult
        1
      }
    
      def baboonDomainVersion: String = Result.Archive.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Archive.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Archive.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Archive.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Archive.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Archive]] = Lazy(Result.Archive_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Archive]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Archive] = LazyInstance.value
    }
         
    
    final case class ArchiveSearch(
      result: ArchiveSearchResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.ArchiveSearch.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.ArchiveSearch.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.ArchiveSearch.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.ArchiveSearch.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.ArchiveSearch.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.ArchiveSearch.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.ArchiveSearch.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.ArchiveSearch.baboonAdtType
    }
    
    object ArchiveSearch {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#ArchiveSearch"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.ArchiveSearch] = Result.ArchiveSearch_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.ArchiveSearch] = Result.ArchiveSearch_UEBACodec.instance
    }
    
    object ArchiveSearch_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.ArchiveSearch, BaboonJsonCodec[Result.ArchiveSearch]] {
      def encode(ctx: BaboonCodecContext, value: Result.ArchiveSearch): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ArchiveSearchResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.ArchiveSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ArchiveSearchResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.ArchiveSearch(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveSearch: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.ArchiveSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ArchiveSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ArchiveSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ArchiveSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ArchiveSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.ArchiveSearch]] = Lazy(Result.ArchiveSearch_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.ArchiveSearch]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.ArchiveSearch] = LazyInstance.value
    }
    
    
    object ArchiveSearch_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.ArchiveSearch, BaboonBinCodec[Result.ArchiveSearch]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.ArchiveSearch): Unit = {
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
                // result: chronicle.api/:#ArchiveSearchResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ArchiveSearchResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ArchiveSearchResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.ArchiveSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.ArchiveSearch(
              result = ArchiveSearchResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ArchiveSearchResult
        1
      }
    
      def baboonDomainVersion: String = Result.ArchiveSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ArchiveSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ArchiveSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ArchiveSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ArchiveSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.ArchiveSearch]] = Lazy(Result.ArchiveSearch_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.ArchiveSearch]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.ArchiveSearch] = LazyInstance.value
    }
         
    
    final case class Activity(
      result: ActivityResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Activity.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Activity.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Activity.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Activity.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Activity.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Activity.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Activity.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Activity.baboonAdtType
    }
    
    object Activity {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Activity"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Activity] = Result.Activity_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Activity] = Result.Activity_UEBACodec.instance
    }
    
    object Activity_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Activity, BaboonJsonCodec[Result.Activity]] {
      def encode(ctx: BaboonCodecContext, value: Result.Activity): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ActivityResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Activity] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ActivityResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Activity(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Activity: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Activity.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Activity.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Activity.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Activity.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Activity.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Activity]] = Lazy(Result.Activity_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Activity]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Activity] = LazyInstance.value
    }
    
    
    object Activity_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Activity, BaboonBinCodec[Result.Activity]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Activity): Unit = {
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
                // result: chronicle.api/:#ActivityResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ActivityResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ActivityResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Activity] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Activity(
              result = ActivityResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ActivityResult
        1
      }
    
      def baboonDomainVersion: String = Result.Activity.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Activity.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Activity.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Activity.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Activity.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Activity]] = Lazy(Result.Activity_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Activity]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Activity] = LazyInstance.value
    }
         
    
    final case class ActivityJobs(
      result: ActivityJobsResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.ActivityJobs.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.ActivityJobs.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.ActivityJobs.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.ActivityJobs.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.ActivityJobs.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.ActivityJobs.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.ActivityJobs.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityJobs.baboonAdtType
    }
    
    object ActivityJobs {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#ActivityJobs"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.ActivityJobs] = Result.ActivityJobs_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.ActivityJobs] = Result.ActivityJobs_UEBACodec.instance
    }
    
    object ActivityJobs_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.ActivityJobs, BaboonJsonCodec[Result.ActivityJobs]] {
      def encode(ctx: BaboonCodecContext, value: Result.ActivityJobs): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ActivityJobsResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.ActivityJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ActivityJobsResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.ActivityJobs(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityJobs: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.ActivityJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ActivityJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ActivityJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ActivityJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.ActivityJobs]] = Lazy(Result.ActivityJobs_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.ActivityJobs]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.ActivityJobs] = LazyInstance.value
    }
    
    
    object ActivityJobs_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.ActivityJobs, BaboonBinCodec[Result.ActivityJobs]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.ActivityJobs): Unit = {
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
                // result: chronicle.api/:#ActivityJobsResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ActivityJobsResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ActivityJobsResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.ActivityJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.ActivityJobs(
              result = ActivityJobsResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ActivityJobsResult
        1
      }
    
      def baboonDomainVersion: String = Result.ActivityJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ActivityJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ActivityJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ActivityJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.ActivityJobs]] = Lazy(Result.ActivityJobs_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.ActivityJobs]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.ActivityJobs] = LazyInstance.value
    }
         
    
    final case class LocatedMessage(
      result: MessageLocation
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.LocatedMessage.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.LocatedMessage.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.LocatedMessage.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.LocatedMessage.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.LocatedMessage.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.LocatedMessage.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.LocatedMessage.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.LocatedMessage.baboonAdtType
    }
    
    object LocatedMessage {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#LocatedMessage"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.LocatedMessage] = Result.LocatedMessage_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.LocatedMessage] = Result.LocatedMessage_UEBACodec.instance
    }
    
    object LocatedMessage_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.LocatedMessage, BaboonJsonCodec[Result.LocatedMessage]] {
      def encode(ctx: BaboonCodecContext, value: Result.LocatedMessage): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> MessageLocation_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.LocatedMessage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => MessageLocation_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.LocatedMessage(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to LocatedMessage: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.LocatedMessage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.LocatedMessage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.LocatedMessage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.LocatedMessage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.LocatedMessage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.LocatedMessage]] = Lazy(Result.LocatedMessage_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.LocatedMessage]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.LocatedMessage] = LazyInstance.value
    }
    
    
    object LocatedMessage_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.LocatedMessage, BaboonBinCodec[Result.LocatedMessage]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.LocatedMessage): Unit = {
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
                // result: chronicle.api/:#MessageLocation
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                MessageLocation_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          MessageLocation_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.LocatedMessage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.LocatedMessage(
              result = MessageLocation_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#MessageLocation
        1
      }
    
      def baboonDomainVersion: String = Result.LocatedMessage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.LocatedMessage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.LocatedMessage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.LocatedMessage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.LocatedMessage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.LocatedMessage]] = Lazy(Result.LocatedMessage_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.LocatedMessage]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.LocatedMessage] = LazyInstance.value
    }
         
    
    final case class RetryFailedPreview(
      result: RetryFailedPlan
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.RetryFailedPreview.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.RetryFailedPreview.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.RetryFailedPreview.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.RetryFailedPreview.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.RetryFailedPreview.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.RetryFailedPreview.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.RetryFailedPreview.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.RetryFailedPreview.baboonAdtType
    }
    
    object RetryFailedPreview {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#RetryFailedPreview"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.RetryFailedPreview] = Result.RetryFailedPreview_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.RetryFailedPreview] = Result.RetryFailedPreview_UEBACodec.instance
    }
    
    object RetryFailedPreview_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.RetryFailedPreview, BaboonJsonCodec[Result.RetryFailedPreview]] {
      def encode(ctx: BaboonCodecContext, value: Result.RetryFailedPreview): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> RetryFailedPlan_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.RetryFailedPreview] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => RetryFailedPlan_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.RetryFailedPreview(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetryFailedPreview: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.RetryFailedPreview.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.RetryFailedPreview.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.RetryFailedPreview.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.RetryFailedPreview.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.RetryFailedPreview.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.RetryFailedPreview]] = Lazy(Result.RetryFailedPreview_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.RetryFailedPreview]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.RetryFailedPreview] = LazyInstance.value
    }
    
    
    object RetryFailedPreview_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.RetryFailedPreview, BaboonBinCodec[Result.RetryFailedPreview]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.RetryFailedPreview): Unit = {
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
                // result: chronicle.api/:#RetryFailedPlan
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                RetryFailedPlan_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          RetryFailedPlan_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.RetryFailedPreview] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.RetryFailedPreview(
              result = RetryFailedPlan_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#RetryFailedPlan
        1
      }
    
      def baboonDomainVersion: String = Result.RetryFailedPreview.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.RetryFailedPreview.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.RetryFailedPreview.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.RetryFailedPreview.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.RetryFailedPreview.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.RetryFailedPreview]] = Lazy(Result.RetryFailedPreview_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.RetryFailedPreview]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.RetryFailedPreview] = LazyInstance.value
    }
         
    
    final case class RetryFailed(
      result: RetryFailedResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.RetryFailed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.RetryFailed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.RetryFailed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.RetryFailed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.RetryFailed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.RetryFailed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.RetryFailed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.RetryFailed.baboonAdtType
    }
    
    object RetryFailed {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#RetryFailed"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.RetryFailed] = Result.RetryFailed_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.RetryFailed] = Result.RetryFailed_UEBACodec.instance
    }
    
    object RetryFailed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.RetryFailed, BaboonJsonCodec[Result.RetryFailed]] {
      def encode(ctx: BaboonCodecContext, value: Result.RetryFailed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> RetryFailedResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.RetryFailed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => RetryFailedResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.RetryFailed(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetryFailed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.RetryFailed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.RetryFailed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.RetryFailed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.RetryFailed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.RetryFailed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.RetryFailed]] = Lazy(Result.RetryFailed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.RetryFailed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.RetryFailed] = LazyInstance.value
    }
    
    
    object RetryFailed_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.RetryFailed, BaboonBinCodec[Result.RetryFailed]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.RetryFailed): Unit = {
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
                // result: chronicle.api/:#RetryFailedResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                RetryFailedResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          RetryFailedResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.RetryFailed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.RetryFailed(
              result = RetryFailedResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#RetryFailedResult
        1
      }
    
      def baboonDomainVersion: String = Result.RetryFailed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.RetryFailed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.RetryFailed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.RetryFailed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.RetryFailed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.RetryFailed]] = Lazy(Result.RetryFailed_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.RetryFailed]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.RetryFailed] = LazyInstance.value
    }
         
    
    final case class ExpressionHints(
      result: ExpressionHintsResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.ExpressionHints.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.ExpressionHints.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.ExpressionHints.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.ExpressionHints.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.ExpressionHints.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.ExpressionHints.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.ExpressionHints.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.ExpressionHints.baboonAdtType
    }
    
    object ExpressionHints {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#ExpressionHints"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.ExpressionHints] = Result.ExpressionHints_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.ExpressionHints] = Result.ExpressionHints_UEBACodec.instance
    }
    
    object ExpressionHints_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.ExpressionHints, BaboonJsonCodec[Result.ExpressionHints]] {
      def encode(ctx: BaboonCodecContext, value: Result.ExpressionHints): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ExpressionHintsResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.ExpressionHints] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ExpressionHintsResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.ExpressionHints(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ExpressionHints: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.ExpressionHints.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ExpressionHints.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ExpressionHints.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ExpressionHints.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ExpressionHints.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.ExpressionHints]] = Lazy(Result.ExpressionHints_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.ExpressionHints]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.ExpressionHints] = LazyInstance.value
    }
    
    
    object ExpressionHints_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.ExpressionHints, BaboonBinCodec[Result.ExpressionHints]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.ExpressionHints): Unit = {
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
                // result: chronicle.api/:#ExpressionHintsResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ExpressionHintsResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ExpressionHintsResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.ExpressionHints] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.ExpressionHints(
              result = ExpressionHintsResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ExpressionHintsResult
        1
      }
    
      def baboonDomainVersion: String = Result.ExpressionHints.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ExpressionHints.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ExpressionHints.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ExpressionHints.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ExpressionHints.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.ExpressionHints]] = Lazy(Result.ExpressionHints_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.ExpressionHints]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.ExpressionHints] = LazyInstance.value
    }
         
    
    final case class ModelUsage(
      result: ModelUsageResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.ModelUsage.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.ModelUsage.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.ModelUsage.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.ModelUsage.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.ModelUsage.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.ModelUsage.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.ModelUsage.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.ModelUsage.baboonAdtType
    }
    
    object ModelUsage {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#ModelUsage"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.ModelUsage] = Result.ModelUsage_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.ModelUsage] = Result.ModelUsage_UEBACodec.instance
    }
    
    object ModelUsage_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.ModelUsage, BaboonJsonCodec[Result.ModelUsage]] {
      def encode(ctx: BaboonCodecContext, value: Result.ModelUsage): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ModelUsageResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.ModelUsage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ModelUsageResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.ModelUsage(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ModelUsage: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.ModelUsage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ModelUsage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ModelUsage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ModelUsage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ModelUsage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.ModelUsage]] = Lazy(Result.ModelUsage_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.ModelUsage]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.ModelUsage] = LazyInstance.value
    }
    
    
    object ModelUsage_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.ModelUsage, BaboonBinCodec[Result.ModelUsage]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.ModelUsage): Unit = {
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
                // result: chronicle.api/:#ModelUsageResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ModelUsageResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ModelUsageResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.ModelUsage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.ModelUsage(
              result = ModelUsageResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ModelUsageResult
        1
      }
    
      def baboonDomainVersion: String = Result.ModelUsage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ModelUsage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ModelUsage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ModelUsage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ModelUsage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.ModelUsage]] = Lazy(Result.ModelUsage_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.ModelUsage]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.ModelUsage] = LazyInstance.value
    }
         
    
    final case class Passages(
      result: PassagesResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Passages.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Passages.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Passages.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Passages.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Passages.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Passages.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Passages.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Passages.baboonAdtType
    }
    
    object Passages {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#Passages"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Passages] = Result.Passages_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Passages] = Result.Passages_UEBACodec.instance
    }
    
    object Passages_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Passages, BaboonJsonCodec[Result.Passages]] {
      def encode(ctx: BaboonCodecContext, value: Result.Passages): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> PassagesResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Passages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => PassagesResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Passages(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Passages: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Passages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Passages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Passages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Passages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Passages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Passages]] = Lazy(Result.Passages_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Passages]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Passages] = LazyInstance.value
    }
    
    
    object Passages_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Passages, BaboonBinCodec[Result.Passages]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Passages): Unit = {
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
                // result: chronicle.api/:#PassagesResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                PassagesResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          PassagesResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Passages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Passages(
              result = PassagesResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#PassagesResult
        1
      }
    
      def baboonDomainVersion: String = Result.Passages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Passages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Passages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Passages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Passages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Passages]] = Lazy(Result.Passages_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Passages]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Passages] = LazyInstance.value
    }
         
    
    final case class PassageSpans(
      result: PassageSpansResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.PassageSpans.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.PassageSpans.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.PassageSpans.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.PassageSpans.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.PassageSpans.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.PassageSpans.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.PassageSpans.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.PassageSpans.baboonAdtType
    }
    
    object PassageSpans {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#PassageSpans"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.PassageSpans] = Result.PassageSpans_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.PassageSpans] = Result.PassageSpans_UEBACodec.instance
    }
    
    object PassageSpans_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.PassageSpans, BaboonJsonCodec[Result.PassageSpans]] {
      def encode(ctx: BaboonCodecContext, value: Result.PassageSpans): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> PassageSpansResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.PassageSpans] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => PassageSpansResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.PassageSpans(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to PassageSpans: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.PassageSpans.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.PassageSpans.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.PassageSpans.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.PassageSpans.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.PassageSpans.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.PassageSpans]] = Lazy(Result.PassageSpans_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.PassageSpans]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.PassageSpans] = LazyInstance.value
    }
    
    
    object PassageSpans_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.PassageSpans, BaboonBinCodec[Result.PassageSpans]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.PassageSpans): Unit = {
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
                // result: chronicle.api/:#PassageSpansResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                PassageSpansResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          PassageSpansResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.PassageSpans] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.PassageSpans(
              result = PassageSpansResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#PassageSpansResult
        1
      }
    
      def baboonDomainVersion: String = Result.PassageSpans.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.PassageSpans.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.PassageSpans.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.PassageSpans.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.PassageSpans.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.PassageSpans]] = Lazy(Result.PassageSpans_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.PassageSpans]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.PassageSpans] = LazyInstance.value
    }
         
    
    final case class OwnerReindexPreview(
      result: OwnerReindexPlan
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.OwnerReindexPreview.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.OwnerReindexPreview.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.OwnerReindexPreview.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.OwnerReindexPreview.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.OwnerReindexPreview.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.OwnerReindexPreview.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.OwnerReindexPreview.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.OwnerReindexPreview.baboonAdtType
    }
    
    object OwnerReindexPreview {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#OwnerReindexPreview"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.OwnerReindexPreview] = Result.OwnerReindexPreview_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.OwnerReindexPreview] = Result.OwnerReindexPreview_UEBACodec.instance
    }
    
    object OwnerReindexPreview_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.OwnerReindexPreview, BaboonJsonCodec[Result.OwnerReindexPreview]] {
      def encode(ctx: BaboonCodecContext, value: Result.OwnerReindexPreview): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> OwnerReindexPlan_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.OwnerReindexPreview] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => OwnerReindexPlan_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.OwnerReindexPreview(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to OwnerReindexPreview: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.OwnerReindexPreview.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.OwnerReindexPreview.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.OwnerReindexPreview.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.OwnerReindexPreview.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.OwnerReindexPreview.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.OwnerReindexPreview]] = Lazy(Result.OwnerReindexPreview_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.OwnerReindexPreview]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.OwnerReindexPreview] = LazyInstance.value
    }
    
    
    object OwnerReindexPreview_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.OwnerReindexPreview, BaboonBinCodec[Result.OwnerReindexPreview]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.OwnerReindexPreview): Unit = {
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
                // result: chronicle.api/:#OwnerReindexPlan
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                OwnerReindexPlan_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          OwnerReindexPlan_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.OwnerReindexPreview] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.OwnerReindexPreview(
              result = OwnerReindexPlan_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#OwnerReindexPlan
        1
      }
    
      def baboonDomainVersion: String = Result.OwnerReindexPreview.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.OwnerReindexPreview.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.OwnerReindexPreview.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.OwnerReindexPreview.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.OwnerReindexPreview.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.OwnerReindexPreview]] = Lazy(Result.OwnerReindexPreview_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.OwnerReindexPreview]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.OwnerReindexPreview] = LazyInstance.value
    }
         
    
    final case class OwnerReindexed(
      result: OwnerReindexResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.OwnerReindexed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.OwnerReindexed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.OwnerReindexed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.OwnerReindexed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.OwnerReindexed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.OwnerReindexed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.OwnerReindexed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.OwnerReindexed.baboonAdtType
    }
    
    object OwnerReindexed {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#OwnerReindexed"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.OwnerReindexed] = Result.OwnerReindexed_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.OwnerReindexed] = Result.OwnerReindexed_UEBACodec.instance
    }
    
    object OwnerReindexed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.OwnerReindexed, BaboonJsonCodec[Result.OwnerReindexed]] {
      def encode(ctx: BaboonCodecContext, value: Result.OwnerReindexed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> OwnerReindexResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.OwnerReindexed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => OwnerReindexResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.OwnerReindexed(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to OwnerReindexed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.OwnerReindexed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.OwnerReindexed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.OwnerReindexed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.OwnerReindexed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.OwnerReindexed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.OwnerReindexed]] = Lazy(Result.OwnerReindexed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.OwnerReindexed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.OwnerReindexed] = LazyInstance.value
    }
    
    
    object OwnerReindexed_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.OwnerReindexed, BaboonBinCodec[Result.OwnerReindexed]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.OwnerReindexed): Unit = {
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
                // result: chronicle.api/:#OwnerReindexResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                OwnerReindexResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          OwnerReindexResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.OwnerReindexed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.OwnerReindexed(
              result = OwnerReindexResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#OwnerReindexResult
        1
      }
    
      def baboonDomainVersion: String = Result.OwnerReindexed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.OwnerReindexed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.OwnerReindexed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.OwnerReindexed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.OwnerReindexed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.OwnerReindexed]] = Lazy(Result.OwnerReindexed_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.OwnerReindexed]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.OwnerReindexed] = LazyInstance.value
    }
         
    
    final case class ReindexStatus(
      result: ReindexStatusResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.ReindexStatus.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.ReindexStatus.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.ReindexStatus.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.ReindexStatus.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.ReindexStatus.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.ReindexStatus.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.ReindexStatus.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.ReindexStatus.baboonAdtType
    }
    
    object ReindexStatus {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#ReindexStatus"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.ReindexStatus] = Result.ReindexStatus_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.ReindexStatus] = Result.ReindexStatus_UEBACodec.instance
    }
    
    object ReindexStatus_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.ReindexStatus, BaboonJsonCodec[Result.ReindexStatus]] {
      def encode(ctx: BaboonCodecContext, value: Result.ReindexStatus): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ReindexStatusResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.ReindexStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ReindexStatusResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.ReindexStatus(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReindexStatus: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.ReindexStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ReindexStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ReindexStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ReindexStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ReindexStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.ReindexStatus]] = Lazy(Result.ReindexStatus_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.ReindexStatus]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.ReindexStatus] = LazyInstance.value
    }
    
    
    object ReindexStatus_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.ReindexStatus, BaboonBinCodec[Result.ReindexStatus]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.ReindexStatus): Unit = {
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
                // result: chronicle.api/:#ReindexStatusResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ReindexStatusResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ReindexStatusResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.ReindexStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.ReindexStatus(
              result = ReindexStatusResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ReindexStatusResult
        1
      }
    
      def baboonDomainVersion: String = Result.ReindexStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ReindexStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ReindexStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ReindexStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ReindexStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.ReindexStatus]] = Lazy(Result.ReindexStatus_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.ReindexStatus]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.ReindexStatus] = LazyInstance.value
    }
         
    
    final case class McpTestTools(
      result: McpTestCatalog
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.McpTestTools.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.McpTestTools.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.McpTestTools.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.McpTestTools.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.McpTestTools.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.McpTestTools.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.McpTestTools.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.McpTestTools.baboonAdtType
    }
    
    object McpTestTools {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#McpTestTools"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.McpTestTools] = Result.McpTestTools_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.McpTestTools] = Result.McpTestTools_UEBACodec.instance
    }
    
    object McpTestTools_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.McpTestTools, BaboonJsonCodec[Result.McpTestTools]] {
      def encode(ctx: BaboonCodecContext, value: Result.McpTestTools): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> McpTestCatalog_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.McpTestTools] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => McpTestCatalog_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.McpTestTools(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpTestTools: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.McpTestTools.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.McpTestTools.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.McpTestTools.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.McpTestTools.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.McpTestTools.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.McpTestTools]] = Lazy(Result.McpTestTools_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.McpTestTools]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.McpTestTools] = LazyInstance.value
    }
    
    
    object McpTestTools_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.McpTestTools, BaboonBinCodec[Result.McpTestTools]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.McpTestTools): Unit = {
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
                // result: chronicle.api/:#McpTestCatalog
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                McpTestCatalog_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          McpTestCatalog_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.McpTestTools] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.McpTestTools(
              result = McpTestCatalog_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#McpTestCatalog
        1
      }
    
      def baboonDomainVersion: String = Result.McpTestTools.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.McpTestTools.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.McpTestTools.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.McpTestTools.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.McpTestTools.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.McpTestTools]] = Lazy(Result.McpTestTools_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.McpTestTools]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.McpTestTools] = LazyInstance.value
    }
         
    
    final case class McpTestRun(
      result: McpTestSnapshot
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.McpTestRun.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.McpTestRun.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.McpTestRun.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.McpTestRun.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.McpTestRun.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.McpTestRun.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.McpTestRun.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.McpTestRun.baboonAdtType
    }
    
    object McpTestRun {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#McpTestRun"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.McpTestRun] = Result.McpTestRun_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.McpTestRun] = Result.McpTestRun_UEBACodec.instance
    }
    
    object McpTestRun_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.McpTestRun, BaboonJsonCodec[Result.McpTestRun]] {
      def encode(ctx: BaboonCodecContext, value: Result.McpTestRun): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> McpTestSnapshot_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.McpTestRun] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => McpTestSnapshot_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.McpTestRun(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpTestRun: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.McpTestRun.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.McpTestRun.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.McpTestRun.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.McpTestRun.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.McpTestRun.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.McpTestRun]] = Lazy(Result.McpTestRun_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.McpTestRun]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.McpTestRun] = LazyInstance.value
    }
    
    
    object McpTestRun_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.McpTestRun, BaboonBinCodec[Result.McpTestRun]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.McpTestRun): Unit = {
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
                // result: chronicle.api/:#McpTestSnapshot
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                McpTestSnapshot_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          McpTestSnapshot_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.McpTestRun] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.McpTestRun(
              result = McpTestSnapshot_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#McpTestSnapshot
        1
      }
    
      def baboonDomainVersion: String = Result.McpTestRun.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.McpTestRun.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.McpTestRun.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.McpTestRun.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.McpTestRun.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.McpTestRun]] = Lazy(Result.McpTestRun_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.McpTestRun]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.McpTestRun] = LazyInstance.value
    }
         
    
    final case class ActivityClaimOrderSummary(
      result: ActivityClaimOrderSummaryResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.ActivityClaimOrderSummary.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.ActivityClaimOrderSummary.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.ActivityClaimOrderSummary.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.ActivityClaimOrderSummary.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.ActivityClaimOrderSummary.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.ActivityClaimOrderSummary.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.ActivityClaimOrderSummary.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityClaimOrderSummary.baboonAdtType
    }
    
    object ActivityClaimOrderSummary {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderSummary"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.ActivityClaimOrderSummary] = Result.ActivityClaimOrderSummary_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.ActivityClaimOrderSummary] = Result.ActivityClaimOrderSummary_UEBACodec.instance
    }
    
    object ActivityClaimOrderSummary_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.ActivityClaimOrderSummary, BaboonJsonCodec[Result.ActivityClaimOrderSummary]] {
      def encode(ctx: BaboonCodecContext, value: Result.ActivityClaimOrderSummary): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ActivityClaimOrderSummaryResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.ActivityClaimOrderSummary] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ActivityClaimOrderSummaryResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.ActivityClaimOrderSummary(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityClaimOrderSummary: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.ActivityClaimOrderSummary.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ActivityClaimOrderSummary.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ActivityClaimOrderSummary.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ActivityClaimOrderSummary.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityClaimOrderSummary.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.ActivityClaimOrderSummary]] = Lazy(Result.ActivityClaimOrderSummary_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.ActivityClaimOrderSummary]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.ActivityClaimOrderSummary] = LazyInstance.value
    }
    
    
    object ActivityClaimOrderSummary_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.ActivityClaimOrderSummary, BaboonBinCodec[Result.ActivityClaimOrderSummary]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.ActivityClaimOrderSummary): Unit = {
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
                // result: chronicle.api/:#ActivityClaimOrderSummaryResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ActivityClaimOrderSummaryResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ActivityClaimOrderSummaryResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.ActivityClaimOrderSummary] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.ActivityClaimOrderSummary(
              result = ActivityClaimOrderSummaryResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ActivityClaimOrderSummaryResult
        1
      }
    
      def baboonDomainVersion: String = Result.ActivityClaimOrderSummary.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ActivityClaimOrderSummary.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ActivityClaimOrderSummary.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ActivityClaimOrderSummary.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityClaimOrderSummary.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.ActivityClaimOrderSummary]] = Lazy(Result.ActivityClaimOrderSummary_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.ActivityClaimOrderSummary]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.ActivityClaimOrderSummary] = LazyInstance.value
    }
         
    
    final case class ActivityClaimOrderJobs(
      result: ActivityClaimOrderJobsResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.ActivityClaimOrderJobs.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.ActivityClaimOrderJobs.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.ActivityClaimOrderJobs.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.ActivityClaimOrderJobs.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.ActivityClaimOrderJobs.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.ActivityClaimOrderJobs.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.ActivityClaimOrderJobs.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityClaimOrderJobs.baboonAdtType
    }
    
    object ActivityClaimOrderJobs {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderJobs"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.ActivityClaimOrderJobs] = Result.ActivityClaimOrderJobs_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.ActivityClaimOrderJobs] = Result.ActivityClaimOrderJobs_UEBACodec.instance
    }
    
    object ActivityClaimOrderJobs_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.ActivityClaimOrderJobs, BaboonJsonCodec[Result.ActivityClaimOrderJobs]] {
      def encode(ctx: BaboonCodecContext, value: Result.ActivityClaimOrderJobs): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> ActivityClaimOrderJobsResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.ActivityClaimOrderJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => ActivityClaimOrderJobsResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.ActivityClaimOrderJobs(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityClaimOrderJobs: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.ActivityClaimOrderJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ActivityClaimOrderJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ActivityClaimOrderJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ActivityClaimOrderJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityClaimOrderJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.ActivityClaimOrderJobs]] = Lazy(Result.ActivityClaimOrderJobs_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.ActivityClaimOrderJobs]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.ActivityClaimOrderJobs] = LazyInstance.value
    }
    
    
    object ActivityClaimOrderJobs_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.ActivityClaimOrderJobs, BaboonBinCodec[Result.ActivityClaimOrderJobs]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.ActivityClaimOrderJobs): Unit = {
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
                // result: chronicle.api/:#ActivityClaimOrderJobsResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ActivityClaimOrderJobsResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          ActivityClaimOrderJobsResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.ActivityClaimOrderJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.ActivityClaimOrderJobs(
              result = ActivityClaimOrderJobsResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#ActivityClaimOrderJobsResult
        1
      }
    
      def baboonDomainVersion: String = Result.ActivityClaimOrderJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.ActivityClaimOrderJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.ActivityClaimOrderJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.ActivityClaimOrderJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.ActivityClaimOrderJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.ActivityClaimOrderJobs]] = Lazy(Result.ActivityClaimOrderJobs_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.ActivityClaimOrderJobs]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.ActivityClaimOrderJobs] = LazyInstance.value
    }
         
    
    final case class MassRetryPreview(
      result: MassRetryPlan
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.MassRetryPreview.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.MassRetryPreview.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.MassRetryPreview.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.MassRetryPreview.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.MassRetryPreview.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.MassRetryPreview.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.MassRetryPreview.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.MassRetryPreview.baboonAdtType
    }
    
    object MassRetryPreview {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#MassRetryPreview"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.MassRetryPreview] = Result.MassRetryPreview_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.MassRetryPreview] = Result.MassRetryPreview_UEBACodec.instance
    }
    
    object MassRetryPreview_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.MassRetryPreview, BaboonJsonCodec[Result.MassRetryPreview]] {
      def encode(ctx: BaboonCodecContext, value: Result.MassRetryPreview): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> MassRetryPlan_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.MassRetryPreview] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => MassRetryPlan_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.MassRetryPreview(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetryPreview: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.MassRetryPreview.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.MassRetryPreview.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.MassRetryPreview.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.MassRetryPreview.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.MassRetryPreview.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.MassRetryPreview]] = Lazy(Result.MassRetryPreview_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.MassRetryPreview]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.MassRetryPreview] = LazyInstance.value
    }
    
    
    object MassRetryPreview_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.MassRetryPreview, BaboonBinCodec[Result.MassRetryPreview]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.MassRetryPreview): Unit = {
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
                // result: chronicle.api/:#MassRetryPlan
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                MassRetryPlan_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          MassRetryPlan_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.MassRetryPreview] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.MassRetryPreview(
              result = MassRetryPlan_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#MassRetryPlan
        1
      }
    
      def baboonDomainVersion: String = Result.MassRetryPreview.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.MassRetryPreview.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.MassRetryPreview.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.MassRetryPreview.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.MassRetryPreview.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.MassRetryPreview]] = Lazy(Result.MassRetryPreview_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.MassRetryPreview]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.MassRetryPreview] = LazyInstance.value
    }
         
    
    final case class MassRetried(
      result: MassRetryResult
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.MassRetried.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.MassRetried.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.MassRetried.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.MassRetried.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.MassRetried.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.MassRetried.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.MassRetried.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.MassRetried.baboonAdtType
    }
    
    object MassRetried {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Result]#MassRetried"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.MassRetried] = Result.MassRetried_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.MassRetried] = Result.MassRetried_UEBACodec.instance
    }
    
    object MassRetried_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.MassRetried, BaboonJsonCodec[Result.MassRetried]] {
      def encode(ctx: BaboonCodecContext, value: Result.MassRetried): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "result" -> MassRetryResult_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.MassRetried] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              result <- getField(jsonObject, "result").flatMap(v => MassRetryResult_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.MassRetried(result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetried: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.MassRetried.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.MassRetried.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.MassRetried.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.MassRetried.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.MassRetried.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.MassRetried]] = Lazy(Result.MassRetried_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.MassRetried]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.MassRetried] = LazyInstance.value
    }
    
    
    object MassRetried_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.MassRetried, BaboonBinCodec[Result.MassRetried]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.MassRetried): Unit = {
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
                // result: chronicle.api/:#MassRetryResult
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                MassRetryResult_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          MassRetryResult_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.MassRetried] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.MassRetried(
              result = MassRetryResult_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: chronicle.api/:#MassRetryResult
        1
      }
    
      def baboonDomainVersion: String = Result.MassRetried.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.MassRetried.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.MassRetried.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.MassRetried.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.MassRetried.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.MassRetried]] = Lazy(Result.MassRetried_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.MassRetried]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.MassRetried] = LazyInstance.value
    }
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#Result"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Result] = Result_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Result] = Result_UEBACodec.instance
  }
  
  object Result_JsonCodec extends BaboonJsonCodec.BaseGenerated[Result, BaboonJsonCodec[Result]] {
    def encode(ctx: BaboonCodecContext, value: Result): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case hello: Result.Hello => Json.obj("Hello" -> Result.Hello_JsonCodec.instance.encode(ctx, hello))
        
        case hellowitharchivereader: Result.HelloWithArchiveReader => Json.obj("HelloWithArchiveReader" -> Result.HelloWithArchiveReader_JsonCodec.instance.encode(ctx, hellowitharchivereader))
        
        case pong: Result.Pong => Json.obj("Pong" -> Result.Pong_JsonCodec.instance.encode(ctx, pong))
        
        case whoami: Result.Whoami => Json.obj("Whoami" -> Result.Whoami_JsonCodec.instance.encode(ctx, whoami))
        
        case search: Result.Search => Json.obj("Search" -> Result.Search_JsonCodec.instance.encode(ctx, search))
        
        case session: Result.Session => Json.obj("Session" -> Result.Session_JsonCodec.instance.encode(ctx, session))
        
        case chunks: Result.Chunks => Json.obj("Chunks" -> Result.Chunks_JsonCodec.instance.encode(ctx, chunks))
        
        case messages: Result.Messages => Json.obj("Messages" -> Result.Messages_JsonCodec.instance.encode(ctx, messages))
        
        case sessionmessagesearch: Result.SessionMessageSearch => Json.obj("SessionMessageSearch" -> Result.SessionMessageSearch_JsonCodec.instance.encode(ctx, sessionmessagesearch))
        
        case messagecontext: Result.MessageContext => Json.obj("MessageContext" -> Result.MessageContext_JsonCodec.instance.encode(ctx, messagecontext))
        
        case raw: Result.Raw => Json.obj("Raw" -> Result.Raw_JsonCodec.instance.encode(ctx, raw))
        
        case related: Result.Related => Json.obj("Related" -> Result.Related_JsonCodec.instance.encode(ctx, related))
        
        case facets: Result.Facets => Json.obj("Facets" -> Result.Facets_JsonCodec.instance.encode(ctx, facets))
        
        case collectionstatus: Result.CollectionStatus => Json.obj("CollectionStatus" -> Result.CollectionStatus_JsonCodec.instance.encode(ctx, collectionstatus))
        
        case status: Result.Status => Json.obj("Status" -> Result.Status_JsonCodec.instance.encode(ctx, status))
        
        case tokens: Result.Tokens => Json.obj("Tokens" -> Result.Tokens_JsonCodec.instance.encode(ctx, tokens))
        
        case token: Result.Token => Json.obj("Token" -> Result.Token_JsonCodec.instance.encode(ctx, token))
        
        case groups: Result.Groups => Json.obj("Groups" -> Result.Groups_JsonCodec.instance.encode(ctx, groups))
        
        case mutation: Result.Mutation => Json.obj("Mutation" -> Result.Mutation_JsonCodec.instance.encode(ctx, mutation))
        
        case error: Result.Error => Json.obj("Error" -> Result.Error_JsonCodec.instance.encode(ctx, error))
        
        case ping: Result.Ping => Json.obj("Ping" -> Result.Ping_JsonCodec.instance.encode(ctx, ping))
        
        case archive: Result.Archive => Json.obj("Archive" -> Result.Archive_JsonCodec.instance.encode(ctx, archive))
        
        case archivesearch: Result.ArchiveSearch => Json.obj("ArchiveSearch" -> Result.ArchiveSearch_JsonCodec.instance.encode(ctx, archivesearch))
        
        case activity: Result.Activity => Json.obj("Activity" -> Result.Activity_JsonCodec.instance.encode(ctx, activity))
        
        case activityjobs: Result.ActivityJobs => Json.obj("ActivityJobs" -> Result.ActivityJobs_JsonCodec.instance.encode(ctx, activityjobs))
        
        case locatedmessage: Result.LocatedMessage => Json.obj("LocatedMessage" -> Result.LocatedMessage_JsonCodec.instance.encode(ctx, locatedmessage))
        
        case retryfailedpreview: Result.RetryFailedPreview => Json.obj("RetryFailedPreview" -> Result.RetryFailedPreview_JsonCodec.instance.encode(ctx, retryfailedpreview))
        
        case retryfailed: Result.RetryFailed => Json.obj("RetryFailed" -> Result.RetryFailed_JsonCodec.instance.encode(ctx, retryfailed))
        
        case expressionhints: Result.ExpressionHints => Json.obj("ExpressionHints" -> Result.ExpressionHints_JsonCodec.instance.encode(ctx, expressionhints))
        
        case modelusage: Result.ModelUsage => Json.obj("ModelUsage" -> Result.ModelUsage_JsonCodec.instance.encode(ctx, modelusage))
        
        case passages: Result.Passages => Json.obj("Passages" -> Result.Passages_JsonCodec.instance.encode(ctx, passages))
        
        case passagespans: Result.PassageSpans => Json.obj("PassageSpans" -> Result.PassageSpans_JsonCodec.instance.encode(ctx, passagespans))
        
        case ownerreindexpreview: Result.OwnerReindexPreview => Json.obj("OwnerReindexPreview" -> Result.OwnerReindexPreview_JsonCodec.instance.encode(ctx, ownerreindexpreview))
        
        case ownerreindexed: Result.OwnerReindexed => Json.obj("OwnerReindexed" -> Result.OwnerReindexed_JsonCodec.instance.encode(ctx, ownerreindexed))
        
        case reindexstatus: Result.ReindexStatus => Json.obj("ReindexStatus" -> Result.ReindexStatus_JsonCodec.instance.encode(ctx, reindexstatus))
        
        case mcptesttools: Result.McpTestTools => Json.obj("McpTestTools" -> Result.McpTestTools_JsonCodec.instance.encode(ctx, mcptesttools))
        
        case mcptestrun: Result.McpTestRun => Json.obj("McpTestRun" -> Result.McpTestRun_JsonCodec.instance.encode(ctx, mcptestrun))
        
        case activityclaimordersummary: Result.ActivityClaimOrderSummary => Json.obj("ActivityClaimOrderSummary" -> Result.ActivityClaimOrderSummary_JsonCodec.instance.encode(ctx, activityclaimordersummary))
        
        case activityclaimorderjobs: Result.ActivityClaimOrderJobs => Json.obj("ActivityClaimOrderJobs" -> Result.ActivityClaimOrderJobs_JsonCodec.instance.encode(ctx, activityclaimorderjobs))
        
        case massretrypreview: Result.MassRetryPreview => Json.obj("MassRetryPreview" -> Result.MassRetryPreview_JsonCodec.instance.encode(ctx, massretrypreview))
        
        case massretried: Result.MassRetried => Json.obj("MassRetried" -> Result.MassRetried_JsonCodec.instance.encode(ctx, massretried))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Hello" =>
                  Result.Hello_JsonCodec.instance.decode(ctx, json)
                
                case "HelloWithArchiveReader" =>
                  Result.HelloWithArchiveReader_JsonCodec.instance.decode(ctx, json)
                
                case "Pong" =>
                  Result.Pong_JsonCodec.instance.decode(ctx, json)
                
                case "Whoami" =>
                  Result.Whoami_JsonCodec.instance.decode(ctx, json)
                
                case "Search" =>
                  Result.Search_JsonCodec.instance.decode(ctx, json)
                
                case "Session" =>
                  Result.Session_JsonCodec.instance.decode(ctx, json)
                
                case "Chunks" =>
                  Result.Chunks_JsonCodec.instance.decode(ctx, json)
                
                case "Messages" =>
                  Result.Messages_JsonCodec.instance.decode(ctx, json)
                
                case "SessionMessageSearch" =>
                  Result.SessionMessageSearch_JsonCodec.instance.decode(ctx, json)
                
                case "MessageContext" =>
                  Result.MessageContext_JsonCodec.instance.decode(ctx, json)
                
                case "Raw" =>
                  Result.Raw_JsonCodec.instance.decode(ctx, json)
                
                case "Related" =>
                  Result.Related_JsonCodec.instance.decode(ctx, json)
                
                case "Facets" =>
                  Result.Facets_JsonCodec.instance.decode(ctx, json)
                
                case "CollectionStatus" =>
                  Result.CollectionStatus_JsonCodec.instance.decode(ctx, json)
                
                case "Status" =>
                  Result.Status_JsonCodec.instance.decode(ctx, json)
                
                case "Tokens" =>
                  Result.Tokens_JsonCodec.instance.decode(ctx, json)
                
                case "Token" =>
                  Result.Token_JsonCodec.instance.decode(ctx, json)
                
                case "Groups" =>
                  Result.Groups_JsonCodec.instance.decode(ctx, json)
                
                case "Mutation" =>
                  Result.Mutation_JsonCodec.instance.decode(ctx, json)
                
                case "Error" =>
                  Result.Error_JsonCodec.instance.decode(ctx, json)
                
                case "Ping" =>
                  Result.Ping_JsonCodec.instance.decode(ctx, json)
                
                case "Archive" =>
                  Result.Archive_JsonCodec.instance.decode(ctx, json)
                
                case "ArchiveSearch" =>
                  Result.ArchiveSearch_JsonCodec.instance.decode(ctx, json)
                
                case "Activity" =>
                  Result.Activity_JsonCodec.instance.decode(ctx, json)
                
                case "ActivityJobs" =>
                  Result.ActivityJobs_JsonCodec.instance.decode(ctx, json)
                
                case "LocatedMessage" =>
                  Result.LocatedMessage_JsonCodec.instance.decode(ctx, json)
                
                case "RetryFailedPreview" =>
                  Result.RetryFailedPreview_JsonCodec.instance.decode(ctx, json)
                
                case "RetryFailed" =>
                  Result.RetryFailed_JsonCodec.instance.decode(ctx, json)
                
                case "ExpressionHints" =>
                  Result.ExpressionHints_JsonCodec.instance.decode(ctx, json)
                
                case "ModelUsage" =>
                  Result.ModelUsage_JsonCodec.instance.decode(ctx, json)
                
                case "Passages" =>
                  Result.Passages_JsonCodec.instance.decode(ctx, json)
                
                case "PassageSpans" =>
                  Result.PassageSpans_JsonCodec.instance.decode(ctx, json)
                
                case "OwnerReindexPreview" =>
                  Result.OwnerReindexPreview_JsonCodec.instance.decode(ctx, json)
                
                case "OwnerReindexed" =>
                  Result.OwnerReindexed_JsonCodec.instance.decode(ctx, json)
                
                case "ReindexStatus" =>
                  Result.ReindexStatus_JsonCodec.instance.decode(ctx, json)
                
                case "McpTestTools" =>
                  Result.McpTestTools_JsonCodec.instance.decode(ctx, json)
                
                case "McpTestRun" =>
                  Result.McpTestRun_JsonCodec.instance.decode(ctx, json)
                
                case "ActivityClaimOrderSummary" =>
                  Result.ActivityClaimOrderSummary_JsonCodec.instance.decode(ctx, json)
                
                case "ActivityClaimOrderJobs" =>
                  Result.ActivityClaimOrderJobs_JsonCodec.instance.decode(ctx, json)
                
                case "MassRetryPreview" =>
                  Result.MassRetryPreview_JsonCodec.instance.decode(ctx, json)
                
                case "MassRetried" =>
                  Result.MassRetried_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Result.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result]] = Lazy(Result_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Result]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Result] = LazyInstance.value
  }
  
  
  object Result_UEBACodec extends BaboonBinCodec.BaseGenerated[Result, BaboonBinCodec[Result]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case hello: Result.Hello => writer.writeByte(0)
          Result.Hello_UEBACodec.instance.encode(ctx, writer, hello)
        case hellowitharchivereader: Result.HelloWithArchiveReader => writer.writeByte(1)
          Result.HelloWithArchiveReader_UEBACodec.instance.encode(ctx, writer, hellowitharchivereader)
        case pong: Result.Pong => writer.writeByte(2)
          Result.Pong_UEBACodec.instance.encode(ctx, writer, pong)
        case whoami: Result.Whoami => writer.writeByte(3)
          Result.Whoami_UEBACodec.instance.encode(ctx, writer, whoami)
        case search: Result.Search => writer.writeByte(4)
          Result.Search_UEBACodec.instance.encode(ctx, writer, search)
        case session: Result.Session => writer.writeByte(5)
          Result.Session_UEBACodec.instance.encode(ctx, writer, session)
        case chunks: Result.Chunks => writer.writeByte(6)
          Result.Chunks_UEBACodec.instance.encode(ctx, writer, chunks)
        case messages: Result.Messages => writer.writeByte(7)
          Result.Messages_UEBACodec.instance.encode(ctx, writer, messages)
        case sessionmessagesearch: Result.SessionMessageSearch => writer.writeByte(8)
          Result.SessionMessageSearch_UEBACodec.instance.encode(ctx, writer, sessionmessagesearch)
        case messagecontext: Result.MessageContext => writer.writeByte(9)
          Result.MessageContext_UEBACodec.instance.encode(ctx, writer, messagecontext)
        case raw: Result.Raw => writer.writeByte(10)
          Result.Raw_UEBACodec.instance.encode(ctx, writer, raw)
        case related: Result.Related => writer.writeByte(11)
          Result.Related_UEBACodec.instance.encode(ctx, writer, related)
        case facets: Result.Facets => writer.writeByte(12)
          Result.Facets_UEBACodec.instance.encode(ctx, writer, facets)
        case collectionstatus: Result.CollectionStatus => writer.writeByte(13)
          Result.CollectionStatus_UEBACodec.instance.encode(ctx, writer, collectionstatus)
        case status: Result.Status => writer.writeByte(14)
          Result.Status_UEBACodec.instance.encode(ctx, writer, status)
        case tokens: Result.Tokens => writer.writeByte(15)
          Result.Tokens_UEBACodec.instance.encode(ctx, writer, tokens)
        case token: Result.Token => writer.writeByte(16)
          Result.Token_UEBACodec.instance.encode(ctx, writer, token)
        case groups: Result.Groups => writer.writeByte(17)
          Result.Groups_UEBACodec.instance.encode(ctx, writer, groups)
        case mutation: Result.Mutation => writer.writeByte(18)
          Result.Mutation_UEBACodec.instance.encode(ctx, writer, mutation)
        case error: Result.Error => writer.writeByte(19)
          Result.Error_UEBACodec.instance.encode(ctx, writer, error)
        case ping: Result.Ping => writer.writeByte(20)
          Result.Ping_UEBACodec.instance.encode(ctx, writer, ping)
        case archive: Result.Archive => writer.writeByte(21)
          Result.Archive_UEBACodec.instance.encode(ctx, writer, archive)
        case archivesearch: Result.ArchiveSearch => writer.writeByte(22)
          Result.ArchiveSearch_UEBACodec.instance.encode(ctx, writer, archivesearch)
        case activity: Result.Activity => writer.writeByte(23)
          Result.Activity_UEBACodec.instance.encode(ctx, writer, activity)
        case activityjobs: Result.ActivityJobs => writer.writeByte(24)
          Result.ActivityJobs_UEBACodec.instance.encode(ctx, writer, activityjobs)
        case locatedmessage: Result.LocatedMessage => writer.writeByte(25)
          Result.LocatedMessage_UEBACodec.instance.encode(ctx, writer, locatedmessage)
        case retryfailedpreview: Result.RetryFailedPreview => writer.writeByte(26)
          Result.RetryFailedPreview_UEBACodec.instance.encode(ctx, writer, retryfailedpreview)
        case retryfailed: Result.RetryFailed => writer.writeByte(27)
          Result.RetryFailed_UEBACodec.instance.encode(ctx, writer, retryfailed)
        case expressionhints: Result.ExpressionHints => writer.writeByte(28)
          Result.ExpressionHints_UEBACodec.instance.encode(ctx, writer, expressionhints)
        case modelusage: Result.ModelUsage => writer.writeByte(29)
          Result.ModelUsage_UEBACodec.instance.encode(ctx, writer, modelusage)
        case passages: Result.Passages => writer.writeByte(30)
          Result.Passages_UEBACodec.instance.encode(ctx, writer, passages)
        case passagespans: Result.PassageSpans => writer.writeByte(31)
          Result.PassageSpans_UEBACodec.instance.encode(ctx, writer, passagespans)
        case ownerreindexpreview: Result.OwnerReindexPreview => writer.writeByte(32)
          Result.OwnerReindexPreview_UEBACodec.instance.encode(ctx, writer, ownerreindexpreview)
        case ownerreindexed: Result.OwnerReindexed => writer.writeByte(33)
          Result.OwnerReindexed_UEBACodec.instance.encode(ctx, writer, ownerreindexed)
        case reindexstatus: Result.ReindexStatus => writer.writeByte(34)
          Result.ReindexStatus_UEBACodec.instance.encode(ctx, writer, reindexstatus)
        case mcptesttools: Result.McpTestTools => writer.writeByte(35)
          Result.McpTestTools_UEBACodec.instance.encode(ctx, writer, mcptesttools)
        case mcptestrun: Result.McpTestRun => writer.writeByte(36)
          Result.McpTestRun_UEBACodec.instance.encode(ctx, writer, mcptestrun)
        case activityclaimordersummary: Result.ActivityClaimOrderSummary => writer.writeByte(37)
          Result.ActivityClaimOrderSummary_UEBACodec.instance.encode(ctx, writer, activityclaimordersummary)
        case activityclaimorderjobs: Result.ActivityClaimOrderJobs => writer.writeByte(38)
          Result.ActivityClaimOrderJobs_UEBACodec.instance.encode(ctx, writer, activityclaimorderjobs)
        case massretrypreview: Result.MassRetryPreview => writer.writeByte(39)
          Result.MassRetryPreview_UEBACodec.instance.encode(ctx, writer, massretrypreview)
        case massretried: Result.MassRetried => writer.writeByte(40)
          Result.MassRetried_UEBACodec.instance.encode(ctx, writer, massretried)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Result.Hello_UEBACodec.instance.decode(ctx, wire)
        case 1 => Result.HelloWithArchiveReader_UEBACodec.instance.decode(ctx, wire)
        case 2 => Result.Pong_UEBACodec.instance.decode(ctx, wire)
        case 3 => Result.Whoami_UEBACodec.instance.decode(ctx, wire)
        case 4 => Result.Search_UEBACodec.instance.decode(ctx, wire)
        case 5 => Result.Session_UEBACodec.instance.decode(ctx, wire)
        case 6 => Result.Chunks_UEBACodec.instance.decode(ctx, wire)
        case 7 => Result.Messages_UEBACodec.instance.decode(ctx, wire)
        case 8 => Result.SessionMessageSearch_UEBACodec.instance.decode(ctx, wire)
        case 9 => Result.MessageContext_UEBACodec.instance.decode(ctx, wire)
        case 10 => Result.Raw_UEBACodec.instance.decode(ctx, wire)
        case 11 => Result.Related_UEBACodec.instance.decode(ctx, wire)
        case 12 => Result.Facets_UEBACodec.instance.decode(ctx, wire)
        case 13 => Result.CollectionStatus_UEBACodec.instance.decode(ctx, wire)
        case 14 => Result.Status_UEBACodec.instance.decode(ctx, wire)
        case 15 => Result.Tokens_UEBACodec.instance.decode(ctx, wire)
        case 16 => Result.Token_UEBACodec.instance.decode(ctx, wire)
        case 17 => Result.Groups_UEBACodec.instance.decode(ctx, wire)
        case 18 => Result.Mutation_UEBACodec.instance.decode(ctx, wire)
        case 19 => Result.Error_UEBACodec.instance.decode(ctx, wire)
        case 20 => Result.Ping_UEBACodec.instance.decode(ctx, wire)
        case 21 => Result.Archive_UEBACodec.instance.decode(ctx, wire)
        case 22 => Result.ArchiveSearch_UEBACodec.instance.decode(ctx, wire)
        case 23 => Result.Activity_UEBACodec.instance.decode(ctx, wire)
        case 24 => Result.ActivityJobs_UEBACodec.instance.decode(ctx, wire)
        case 25 => Result.LocatedMessage_UEBACodec.instance.decode(ctx, wire)
        case 26 => Result.RetryFailedPreview_UEBACodec.instance.decode(ctx, wire)
        case 27 => Result.RetryFailed_UEBACodec.instance.decode(ctx, wire)
        case 28 => Result.ExpressionHints_UEBACodec.instance.decode(ctx, wire)
        case 29 => Result.ModelUsage_UEBACodec.instance.decode(ctx, wire)
        case 30 => Result.Passages_UEBACodec.instance.decode(ctx, wire)
        case 31 => Result.PassageSpans_UEBACodec.instance.decode(ctx, wire)
        case 32 => Result.OwnerReindexPreview_UEBACodec.instance.decode(ctx, wire)
        case 33 => Result.OwnerReindexed_UEBACodec.instance.decode(ctx, wire)
        case 34 => Result.ReindexStatus_UEBACodec.instance.decode(ctx, wire)
        case 35 => Result.McpTestTools_UEBACodec.instance.decode(ctx, wire)
        case 36 => Result.McpTestRun_UEBACodec.instance.decode(ctx, wire)
        case 37 => Result.ActivityClaimOrderSummary_UEBACodec.instance.decode(ctx, wire)
        case 38 => Result.ActivityClaimOrderJobs_UEBACodec.instance.decode(ctx, wire)
        case 39 => Result.MassRetryPreview_UEBACodec.instance.decode(ctx, wire)
        case 40 => Result.MassRetried_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Result: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Result.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result]] = Lazy(Result_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Result]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Result] = LazyInstance.value
  }
}