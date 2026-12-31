import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package manure.api {
  sealed trait ContentCommand extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ContentCommand.baboonDomainVersion
    override def baboonDomainIdentifier: String = ContentCommand.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ContentCommand.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ContentCommand.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ContentCommand.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ContentCommand.baboonMinReaderVersions
  }
  
  object ContentCommand {
    final case class Unlock(
      password: String
    ) extends ContentCommand with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentCommand.Unlock.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentCommand.Unlock.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentCommand.Unlock.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentCommand.Unlock.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentCommand.Unlock.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentCommand.Unlock.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentCommand.Unlock.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.Unlock.baboonAdtType
    }
    
    object Unlock {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "manure.api"
      def baboonTypeIdentifier: String = "manure.api/[manure.api/:#ContentCommand]#Unlock"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "manure.api/:#ContentCommand"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.getClass
      def codecJson: BaboonJsonCodec[ContentCommand.Unlock] = ContentCommand.Unlock_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentCommand.Unlock] = ContentCommand.Unlock_UEBACodec.instance
    }
    
    object Unlock_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentCommand.Unlock, BaboonJsonCodec[ContentCommand.Unlock]] {
      def encode(ctx: BaboonCodecContext, value: ContentCommand.Unlock): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "password" -> Json.fromString(value.password)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentCommand.Unlock] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              password <- getField(jsonObject, "password").flatMap(v => decodeString(v.hcursor))
            } yield ContentCommand.Unlock(password)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Unlock: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentCommand.Unlock.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.Unlock.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.Unlock.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.Unlock.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.Unlock.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentCommand.Unlock]] = Lazy(ContentCommand.Unlock_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentCommand.Unlock]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentCommand.Unlock] = LazyInstance.value
    }
    
    
    object Unlock_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentCommand.Unlock, BaboonBinCodec[ContentCommand.Unlock]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentCommand.Unlock): Unit = {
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
                // password: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.password)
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
          BaboonBinTools.writeString(writer, value.password)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentCommand.Unlock] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentCommand.Unlock(
              password = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // password: #str
        1
      }
    
      def baboonDomainVersion: String = ContentCommand.Unlock.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.Unlock.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.Unlock.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.Unlock.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.Unlock.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentCommand.Unlock]] = Lazy(ContentCommand.Unlock_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentCommand.Unlock]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentCommand.Unlock] = LazyInstance.value
    }
         
    
    final case class RedeemGrant(
      grant: String
    ) extends ContentCommand with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentCommand.RedeemGrant.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentCommand.RedeemGrant.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentCommand.RedeemGrant.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentCommand.RedeemGrant.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentCommand.RedeemGrant.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentCommand.RedeemGrant.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentCommand.RedeemGrant.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.RedeemGrant.baboonAdtType
    }
    
    object RedeemGrant {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "manure.api"
      def baboonTypeIdentifier: String = "manure.api/[manure.api/:#ContentCommand]#RedeemGrant"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "manure.api/:#ContentCommand"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.getClass
      def codecJson: BaboonJsonCodec[ContentCommand.RedeemGrant] = ContentCommand.RedeemGrant_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentCommand.RedeemGrant] = ContentCommand.RedeemGrant_UEBACodec.instance
    }
    
    object RedeemGrant_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentCommand.RedeemGrant, BaboonJsonCodec[ContentCommand.RedeemGrant]] {
      def encode(ctx: BaboonCodecContext, value: ContentCommand.RedeemGrant): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "grant" -> Json.fromString(value.grant)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentCommand.RedeemGrant] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              grant <- getField(jsonObject, "grant").flatMap(v => decodeString(v.hcursor))
            } yield ContentCommand.RedeemGrant(grant)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to RedeemGrant: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentCommand.RedeemGrant.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.RedeemGrant.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.RedeemGrant.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.RedeemGrant.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.RedeemGrant.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentCommand.RedeemGrant]] = Lazy(ContentCommand.RedeemGrant_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentCommand.RedeemGrant]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentCommand.RedeemGrant] = LazyInstance.value
    }
    
    
    object RedeemGrant_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentCommand.RedeemGrant, BaboonBinCodec[ContentCommand.RedeemGrant]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentCommand.RedeemGrant): Unit = {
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
                // grant: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.grant)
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
          BaboonBinTools.writeString(writer, value.grant)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentCommand.RedeemGrant] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentCommand.RedeemGrant(
              grant = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // grant: #str
        1
      }
    
      def baboonDomainVersion: String = ContentCommand.RedeemGrant.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.RedeemGrant.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.RedeemGrant.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.RedeemGrant.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.RedeemGrant.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentCommand.RedeemGrant]] = Lazy(ContentCommand.RedeemGrant_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentCommand.RedeemGrant]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentCommand.RedeemGrant] = LazyInstance.value
    }
         
    
    final case class Logout(
      
    ) extends ContentCommand with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentCommand.Logout.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentCommand.Logout.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentCommand.Logout.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentCommand.Logout.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentCommand.Logout.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentCommand.Logout.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentCommand.Logout.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.Logout.baboonAdtType
    }
    
    object Logout {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "manure.api"
      def baboonTypeIdentifier: String = "manure.api/[manure.api/:#ContentCommand]#Logout"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "manure.api/:#ContentCommand"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.getClass
      def codecJson: BaboonJsonCodec[ContentCommand.Logout] = ContentCommand.Logout_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentCommand.Logout] = ContentCommand.Logout_UEBACodec.instance
    }
    
    object Logout_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentCommand.Logout, BaboonJsonCodec[ContentCommand.Logout]] {
      def encode(ctx: BaboonCodecContext, value: ContentCommand.Logout): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentCommand.Logout] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(ContentCommand.Logout())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Logout: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentCommand.Logout.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.Logout.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.Logout.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.Logout.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.Logout.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentCommand.Logout]] = Lazy(ContentCommand.Logout_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentCommand.Logout]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentCommand.Logout] = LazyInstance.value
    }
    
    
    object Logout_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentCommand.Logout, BaboonBinCodec[ContentCommand.Logout]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentCommand.Logout): Unit = {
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
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentCommand.Logout] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentCommand.Logout(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = ContentCommand.Logout.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.Logout.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.Logout.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.Logout.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.Logout.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentCommand.Logout]] = Lazy(ContentCommand.Logout_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentCommand.Logout]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentCommand.Logout] = LazyInstance.value
    }
         
    
    final case class GetManifest(
      
    ) extends ContentCommand with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentCommand.GetManifest.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentCommand.GetManifest.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentCommand.GetManifest.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentCommand.GetManifest.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentCommand.GetManifest.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentCommand.GetManifest.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentCommand.GetManifest.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.GetManifest.baboonAdtType
    }
    
    object GetManifest {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "manure.api"
      def baboonTypeIdentifier: String = "manure.api/[manure.api/:#ContentCommand]#GetManifest"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "manure.api/:#ContentCommand"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.getClass
      def codecJson: BaboonJsonCodec[ContentCommand.GetManifest] = ContentCommand.GetManifest_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentCommand.GetManifest] = ContentCommand.GetManifest_UEBACodec.instance
    }
    
    object GetManifest_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentCommand.GetManifest, BaboonJsonCodec[ContentCommand.GetManifest]] {
      def encode(ctx: BaboonCodecContext, value: ContentCommand.GetManifest): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentCommand.GetManifest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(ContentCommand.GetManifest())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetManifest: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentCommand.GetManifest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.GetManifest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.GetManifest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.GetManifest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.GetManifest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentCommand.GetManifest]] = Lazy(ContentCommand.GetManifest_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentCommand.GetManifest]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentCommand.GetManifest] = LazyInstance.value
    }
    
    
    object GetManifest_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentCommand.GetManifest, BaboonBinCodec[ContentCommand.GetManifest]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentCommand.GetManifest): Unit = {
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
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentCommand.GetManifest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentCommand.GetManifest(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = ContentCommand.GetManifest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.GetManifest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.GetManifest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.GetManifest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.GetManifest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentCommand.GetManifest]] = Lazy(ContentCommand.GetManifest_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentCommand.GetManifest]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentCommand.GetManifest] = LazyInstance.value
    }
         
    
    final case class GetValues(
      
    ) extends ContentCommand with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentCommand.GetValues.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentCommand.GetValues.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentCommand.GetValues.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentCommand.GetValues.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentCommand.GetValues.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentCommand.GetValues.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentCommand.GetValues.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.GetValues.baboonAdtType
    }
    
    object GetValues {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "manure.api"
      def baboonTypeIdentifier: String = "manure.api/[manure.api/:#ContentCommand]#GetValues"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "manure.api/:#ContentCommand"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.getClass
      def codecJson: BaboonJsonCodec[ContentCommand.GetValues] = ContentCommand.GetValues_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentCommand.GetValues] = ContentCommand.GetValues_UEBACodec.instance
    }
    
    object GetValues_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentCommand.GetValues, BaboonJsonCodec[ContentCommand.GetValues]] {
      def encode(ctx: BaboonCodecContext, value: ContentCommand.GetValues): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentCommand.GetValues] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(ContentCommand.GetValues())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetValues: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentCommand.GetValues.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.GetValues.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.GetValues.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.GetValues.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.GetValues.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentCommand.GetValues]] = Lazy(ContentCommand.GetValues_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentCommand.GetValues]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentCommand.GetValues] = LazyInstance.value
    }
    
    
    object GetValues_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentCommand.GetValues, BaboonBinCodec[ContentCommand.GetValues]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentCommand.GetValues): Unit = {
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
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentCommand.GetValues] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentCommand.GetValues(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = ContentCommand.GetValues.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.GetValues.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.GetValues.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.GetValues.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.GetValues.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentCommand.GetValues]] = Lazy(ContentCommand.GetValues_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentCommand.GetValues]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentCommand.GetValues] = LazyInstance.value
    }
         
    
    final case class PutValues(
      change: ValueChange
    ) extends ContentCommand with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentCommand.PutValues.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentCommand.PutValues.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentCommand.PutValues.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentCommand.PutValues.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentCommand.PutValues.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentCommand.PutValues.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentCommand.PutValues.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.PutValues.baboonAdtType
    }
    
    object PutValues {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "manure.api"
      def baboonTypeIdentifier: String = "manure.api/[manure.api/:#ContentCommand]#PutValues"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "manure.api/:#ContentCommand"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.getClass
      def codecJson: BaboonJsonCodec[ContentCommand.PutValues] = ContentCommand.PutValues_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentCommand.PutValues] = ContentCommand.PutValues_UEBACodec.instance
    }
    
    object PutValues_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentCommand.PutValues, BaboonJsonCodec[ContentCommand.PutValues]] {
      def encode(ctx: BaboonCodecContext, value: ContentCommand.PutValues): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "change" -> ValueChange_JsonCodec.instance.encode(ctx, value.change)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentCommand.PutValues] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              change <- getField(jsonObject, "change").flatMap(v => ValueChange_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentCommand.PutValues(change)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to PutValues: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentCommand.PutValues.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.PutValues.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.PutValues.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.PutValues.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.PutValues.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentCommand.PutValues]] = Lazy(ContentCommand.PutValues_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentCommand.PutValues]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentCommand.PutValues] = LazyInstance.value
    }
    
    
    object PutValues_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentCommand.PutValues, BaboonBinCodec[ContentCommand.PutValues]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentCommand.PutValues): Unit = {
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
                // change: manure.api/:#ValueChange
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ValueChange_UEBACodec.instance.encode(ctx, fakeWriter, value.change)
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
          ValueChange_UEBACodec.instance.encode(ctx, writer, value.change)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentCommand.PutValues] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentCommand.PutValues(
              change = ValueChange_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // change: manure.api/:#ValueChange
        1
      }
    
      def baboonDomainVersion: String = ContentCommand.PutValues.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentCommand.PutValues.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentCommand.PutValues.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentCommand.PutValues.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentCommand.PutValues.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentCommand.PutValues]] = Lazy(ContentCommand.PutValues_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentCommand.PutValues]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentCommand.PutValues] = LazyInstance.value
    }
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ContentCommand"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ContentCommand] = ContentCommand_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ContentCommand] = ContentCommand_UEBACodec.instance
  }
  
  object ContentCommand_JsonCodec extends BaboonJsonCodec.BaseGenerated[ContentCommand, BaboonJsonCodec[ContentCommand]] {
    def encode(ctx: BaboonCodecContext, value: ContentCommand): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case unlock: ContentCommand.Unlock => Json.obj("Unlock" -> ContentCommand.Unlock_JsonCodec.instance.encode(ctx, unlock))
        
        case redeemgrant: ContentCommand.RedeemGrant => Json.obj("RedeemGrant" -> ContentCommand.RedeemGrant_JsonCodec.instance.encode(ctx, redeemgrant))
        
        case logout: ContentCommand.Logout => Json.obj("Logout" -> ContentCommand.Logout_JsonCodec.instance.encode(ctx, logout))
        
        case getmanifest: ContentCommand.GetManifest => Json.obj("GetManifest" -> ContentCommand.GetManifest_JsonCodec.instance.encode(ctx, getmanifest))
        
        case getvalues: ContentCommand.GetValues => Json.obj("GetValues" -> ContentCommand.GetValues_JsonCodec.instance.encode(ctx, getvalues))
        
        case putvalues: ContentCommand.PutValues => Json.obj("PutValues" -> ContentCommand.PutValues_JsonCodec.instance.encode(ctx, putvalues))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentCommand] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Unlock" =>
                  ContentCommand.Unlock_JsonCodec.instance.decode(ctx, json)
                
                case "RedeemGrant" =>
                  ContentCommand.RedeemGrant_JsonCodec.instance.decode(ctx, json)
                
                case "Logout" =>
                  ContentCommand.Logout_JsonCodec.instance.decode(ctx, json)
                
                case "GetManifest" =>
                  ContentCommand.GetManifest_JsonCodec.instance.decode(ctx, json)
                
                case "GetValues" =>
                  ContentCommand.GetValues_JsonCodec.instance.decode(ctx, json)
                
                case "PutValues" =>
                  ContentCommand.PutValues_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentCommand: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentCommand: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentCommand: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ContentCommand.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentCommand.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentCommand.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentCommand]] = Lazy(ContentCommand_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentCommand]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ContentCommand] = LazyInstance.value
  }
  
  
  object ContentCommand_UEBACodec extends BaboonBinCodec.BaseGenerated[ContentCommand, BaboonBinCodec[ContentCommand]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentCommand): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case unlock: ContentCommand.Unlock => writer.writeByte(0)
          ContentCommand.Unlock_UEBACodec.instance.encode(ctx, writer, unlock)
        case redeemgrant: ContentCommand.RedeemGrant => writer.writeByte(1)
          ContentCommand.RedeemGrant_UEBACodec.instance.encode(ctx, writer, redeemgrant)
        case logout: ContentCommand.Logout => writer.writeByte(2)
          ContentCommand.Logout_UEBACodec.instance.encode(ctx, writer, logout)
        case getmanifest: ContentCommand.GetManifest => writer.writeByte(3)
          ContentCommand.GetManifest_UEBACodec.instance.encode(ctx, writer, getmanifest)
        case getvalues: ContentCommand.GetValues => writer.writeByte(4)
          ContentCommand.GetValues_UEBACodec.instance.encode(ctx, writer, getvalues)
        case putvalues: ContentCommand.PutValues => writer.writeByte(5)
          ContentCommand.PutValues_UEBACodec.instance.encode(ctx, writer, putvalues)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentCommand] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => ContentCommand.Unlock_UEBACodec.instance.decode(ctx, wire)
        case 1 => ContentCommand.RedeemGrant_UEBACodec.instance.decode(ctx, wire)
        case 2 => ContentCommand.Logout_UEBACodec.instance.decode(ctx, wire)
        case 3 => ContentCommand.GetManifest_UEBACodec.instance.decode(ctx, wire)
        case 4 => ContentCommand.GetValues_UEBACodec.instance.decode(ctx, wire)
        case 5 => ContentCommand.PutValues_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ContentCommand: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = ContentCommand.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentCommand.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentCommand.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentCommand]] = Lazy(ContentCommand_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ContentCommand]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ContentCommand] = LazyInstance.value
  }
}