import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}

import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  sealed trait Identity extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Identity.baboonDomainVersion
    override def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Identity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Identity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Identity.baboonMinReaderVersions
  }
  
  object Identity {
    final case class Declared(
      
    ) extends Identity with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Identity.Declared.baboonDomainVersion
      override def baboonDomainIdentifier: String = Identity.Declared.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Identity.Declared.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Identity.Declared.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Identity.Declared.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Identity.Declared.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Identity.Declared.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Identity.Declared.baboonAdtType
    }
    
    object Declared {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Declared"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Identity"
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.getClass
      def codecJson: BaboonJsonCodec[Identity.Declared] = Identity.Declared_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Identity.Declared] = Identity.Declared_UEBACodec.instance
    }
    
    object Declared_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Identity.Declared, BaboonJsonCodec[Identity.Declared]] {
      def encode(ctx: BaboonCodecContext, value: Identity.Declared): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity.Declared] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Identity.Declared())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Declared: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Identity.Declared.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Declared.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Declared.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Declared.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Declared.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity.Declared]] = Lazy(Identity.Declared_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity.Declared]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Identity.Declared] = LazyInstance.value
    }
    
    
    object Declared_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Identity.Declared, BaboonBinCodec[Identity.Declared]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Identity.Declared): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Identity.Declared] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Identity.Declared(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Identity.Declared.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Declared.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Declared.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Declared.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Declared.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Identity.Declared]] = Lazy(Identity.Declared_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Identity.Declared]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Identity.Declared] = LazyInstance.value
    }
         
    
    final case class Verified(
      at: String
    ) extends Identity with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Identity.Verified.baboonDomainVersion
      override def baboonDomainIdentifier: String = Identity.Verified.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Identity.Verified.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Identity.Verified.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Identity.Verified.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Identity.Verified.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Identity.Verified.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Identity.Verified.baboonAdtType
    }
    
    object Verified {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Verified"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Identity"
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.getClass
      def codecJson: BaboonJsonCodec[Identity.Verified] = Identity.Verified_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Identity.Verified] = Identity.Verified_UEBACodec.instance
    }
    
    object Verified_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Identity.Verified, BaboonJsonCodec[Identity.Verified]] {
      def encode(ctx: BaboonCodecContext, value: Identity.Verified): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "at" -> Json.fromString(value.at)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity.Verified] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
            } yield Identity.Verified(at)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Verified: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Identity.Verified.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Verified.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Verified.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Verified.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Verified.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity.Verified]] = Lazy(Identity.Verified_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity.Verified]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Identity.Verified] = LazyInstance.value
    }
    
    
    object Verified_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Identity.Verified, BaboonBinCodec[Identity.Verified]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Identity.Verified): Unit = {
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
                // at: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.at)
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
          BaboonBinTools.writeString(writer, value.at)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Identity.Verified] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Identity.Verified(
              at = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // at: #str
        1
      }
    
      def baboonDomainVersion: String = Identity.Verified.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Verified.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Verified.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Verified.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Verified.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Identity.Verified]] = Lazy(Identity.Verified_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Identity.Verified]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Identity.Verified] = LazyInstance.value
    }
         
    
    final case class Unverified(
      since: String
    ) extends Identity with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Identity.Unverified.baboonDomainVersion
      override def baboonDomainIdentifier: String = Identity.Unverified.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Identity.Unverified.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Identity.Unverified.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Identity.Unverified.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Identity.Unverified.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Identity.Unverified.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Identity.Unverified.baboonAdtType
    }
    
    object Unverified {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Unverified"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Identity"
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.getClass
      def codecJson: BaboonJsonCodec[Identity.Unverified] = Identity.Unverified_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Identity.Unverified] = Identity.Unverified_UEBACodec.instance
    }
    
    object Unverified_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Identity.Unverified, BaboonJsonCodec[Identity.Unverified]] {
      def encode(ctx: BaboonCodecContext, value: Identity.Unverified): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "since" -> Json.fromString(value.since)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity.Unverified] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              since <- getField(jsonObject, "since").flatMap(v => decodeString(v.hcursor))
            } yield Identity.Unverified(since)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Unverified: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Identity.Unverified.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Unverified.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Unverified.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Unverified.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Unverified.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity.Unverified]] = Lazy(Identity.Unverified_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity.Unverified]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Identity.Unverified] = LazyInstance.value
    }
    
    
    object Unverified_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Identity.Unverified, BaboonBinCodec[Identity.Unverified]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Identity.Unverified): Unit = {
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
                // since: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.since)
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
          BaboonBinTools.writeString(writer, value.since)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Identity.Unverified] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Identity.Unverified(
              since = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // since: #str
        1
      }
    
      def baboonDomainVersion: String = Identity.Unverified.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Unverified.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Unverified.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Unverified.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Unverified.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Identity.Unverified]] = Lazy(Identity.Unverified_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Identity.Unverified]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Identity.Unverified] = LazyInstance.value
    }
         
    
    final case class Changed(
      since: String,
      reported: Manifest
    ) extends Identity with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Identity.Changed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Identity.Changed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Identity.Changed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Identity.Changed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Identity.Changed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Identity.Changed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Identity.Changed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Identity.Changed.baboonAdtType
    }
    
    object Changed {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Identity]#Changed"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Identity"
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.getClass
      def codecJson: BaboonJsonCodec[Identity.Changed] = Identity.Changed_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Identity.Changed] = Identity.Changed_UEBACodec.instance
    }
    
    object Changed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Identity.Changed, BaboonJsonCodec[Identity.Changed]] {
      def encode(ctx: BaboonCodecContext, value: Identity.Changed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "since" -> Json.fromString(value.since),
          "reported" -> Manifest_JsonCodec.instance.encode(ctx, value.reported)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity.Changed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              since <- getField(jsonObject, "since").flatMap(v => decodeString(v.hcursor))
              reported <- getField(jsonObject, "reported").flatMap(v => Manifest_JsonCodec.circeDecoder(v.hcursor))
            } yield Identity.Changed(since,reported)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Changed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Identity.Changed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Changed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Changed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Changed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Changed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity.Changed]] = Lazy(Identity.Changed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity.Changed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Identity.Changed] = LazyInstance.value
    }
    
    
    object Changed_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Identity.Changed, BaboonBinCodec[Identity.Changed]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Identity.Changed): Unit = {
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
                // since: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.since)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // reported: ponygirls.models.api/:#Manifest
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Manifest_UEBACodec.instance.encode(ctx, fakeWriter, value.reported)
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
          BaboonBinTools.writeString(writer, value.since)
          Manifest_UEBACodec.instance.encode(ctx, writer, value.reported)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Identity.Changed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Identity.Changed(
              since = _root_.ponygirls.wire.Ueba.string(wire),
              reported = Manifest_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // since: #str
        // reported: ponygirls.models.api/:#Manifest
        2
      }
    
      def baboonDomainVersion: String = Identity.Changed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Identity.Changed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Identity.Changed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Identity.Changed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Identity.Changed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Identity.Changed]] = Lazy(Identity.Changed_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Identity.Changed]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Identity.Changed] = LazyInstance.value
    }
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Identity"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Identity] = Identity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Identity] = Identity_UEBACodec.instance
  }
  
  object Identity_JsonCodec extends BaboonJsonCodec.BaseGenerated[Identity, BaboonJsonCodec[Identity]] {
    def encode(ctx: BaboonCodecContext, value: Identity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case declared: Identity.Declared => Json.obj("Declared" -> Identity.Declared_JsonCodec.instance.encode(ctx, declared))
        
        case verified: Identity.Verified => Json.obj("Verified" -> Identity.Verified_JsonCodec.instance.encode(ctx, verified))
        
        case unverified: Identity.Unverified => Json.obj("Unverified" -> Identity.Unverified_JsonCodec.instance.encode(ctx, unverified))
        
        case changed: Identity.Changed => Json.obj("Changed" -> Identity.Changed_JsonCodec.instance.encode(ctx, changed))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Declared" =>
                  Identity.Declared_JsonCodec.instance.decode(ctx, json)
                
                case "Verified" =>
                  Identity.Verified_JsonCodec.instance.decode(ctx, json)
                
                case "Unverified" =>
                  Identity.Unverified_JsonCodec.instance.decode(ctx, json)
                
                case "Changed" =>
                  Identity.Changed_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Identity: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Identity: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Identity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Identity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity]] = Lazy(Identity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Identity] = LazyInstance.value
  }
  
  
  object Identity_UEBACodec extends BaboonBinCodec.BaseGenerated[Identity, BaboonBinCodec[Identity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Identity): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case declared: Identity.Declared => writer.writeByte(0)
          Identity.Declared_UEBACodec.instance.encode(ctx, writer, declared)
        case verified: Identity.Verified => writer.writeByte(1)
          Identity.Verified_UEBACodec.instance.encode(ctx, writer, verified)
        case unverified: Identity.Unverified => writer.writeByte(2)
          Identity.Unverified_UEBACodec.instance.encode(ctx, writer, unverified)
        case changed: Identity.Changed => writer.writeByte(3)
          Identity.Changed_UEBACodec.instance.encode(ctx, writer, changed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Identity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Identity.Declared_UEBACodec.instance.decode(ctx, wire)
        case 1 => Identity.Verified_UEBACodec.instance.decode(ctx, wire)
        case 2 => Identity.Unverified_UEBACodec.instance.decode(ctx, wire)
        case 3 => Identity.Changed_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Identity: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Identity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Identity]] = Lazy(Identity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Identity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Identity] = LazyInstance.value
  }
}