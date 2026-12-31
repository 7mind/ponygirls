import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

import java.util.UUID

package ponygirls.models.api {
  sealed trait Failure extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Failure.baboonDomainVersion
    override def baboonDomainIdentifier: String = Failure.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Failure.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Failure.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Failure.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Failure.baboonMinReaderVersions
  }
  
  object Failure {
    final case class Chronicle(
      code: String,
      message: String
    ) extends Failure with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Failure.Chronicle.baboonDomainVersion
      override def baboonDomainIdentifier: String = Failure.Chronicle.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Failure.Chronicle.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Failure.Chronicle.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Failure.Chronicle.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Failure.Chronicle.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Failure.Chronicle.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Failure.Chronicle.baboonAdtType
    }
    
    object Chronicle {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Chronicle"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Failure"
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.getClass
      def codecJson: BaboonJsonCodec[Failure.Chronicle] = Failure.Chronicle_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Failure.Chronicle] = Failure.Chronicle_UEBACodec.instance
    }
    
    object Chronicle_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Failure.Chronicle, BaboonJsonCodec[Failure.Chronicle]] {
      def encode(ctx: BaboonCodecContext, value: Failure.Chronicle): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "code" -> Json.fromString(value.code),
          "message" -> Json.fromString(value.message)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Failure.Chronicle] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
              message <- getField(jsonObject, "message").flatMap(v => decodeString(v.hcursor))
            } yield Failure.Chronicle(code,message)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Chronicle: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Failure.Chronicle.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Chronicle.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Chronicle.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Chronicle.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Chronicle.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Failure.Chronicle]] = Lazy(Failure.Chronicle_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Failure.Chronicle]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Failure.Chronicle] = LazyInstance.value
    }
    
    
    object Chronicle_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Failure.Chronicle, BaboonBinCodec[Failure.Chronicle]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Failure.Chronicle): Unit = {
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
                // code: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.code)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // message: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.message)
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
          BaboonBinTools.writeString(writer, value.code)
          BaboonBinTools.writeString(writer, value.message)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Failure.Chronicle] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Failure.Chronicle(
              code = _root_.ponygirls.wire.Ueba.string(wire),
              message = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // code: #str
        // message: #str
        2
      }
    
      def baboonDomainVersion: String = Failure.Chronicle.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Chronicle.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Chronicle.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Chronicle.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Chronicle.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Failure.Chronicle]] = Lazy(Failure.Chronicle_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Failure.Chronicle]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Failure.Chronicle] = LazyInstance.value
    }
         
    
    final case class Blabber(
      code: String,
      message: String,
      reason: Option[String]
    ) extends Failure with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Failure.Blabber.baboonDomainVersion
      override def baboonDomainIdentifier: String = Failure.Blabber.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Failure.Blabber.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Failure.Blabber.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Failure.Blabber.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Failure.Blabber.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Failure.Blabber.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Failure.Blabber.baboonAdtType
    }
    
    object Blabber {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Blabber"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Failure"
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.getClass
      def codecJson: BaboonJsonCodec[Failure.Blabber] = Failure.Blabber_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Failure.Blabber] = Failure.Blabber_UEBACodec.instance
    }
    
    object Blabber_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Failure.Blabber, BaboonJsonCodec[Failure.Blabber]] {
      def encode(ctx: BaboonCodecContext, value: Failure.Blabber): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "code" -> Json.fromString(value.code),
          "message" -> Json.fromString(value.message),
          "reason" -> value.reason.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Failure.Blabber] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
              message <- getField(jsonObject, "message").flatMap(v => decodeString(v.hcursor))
              reason <- getField(jsonObject, "reason").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Failure.Blabber(code,message,reason)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Blabber: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Failure.Blabber.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Blabber.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Blabber.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Blabber.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Blabber.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Failure.Blabber]] = Lazy(Failure.Blabber_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Failure.Blabber]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Failure.Blabber] = LazyInstance.value
    }
    
    
    object Blabber_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Failure.Blabber, BaboonBinCodec[Failure.Blabber]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Failure.Blabber): Unit = {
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
                // code: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.code)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // message: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.message)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // reason: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.reason.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.reason.get)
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
          BaboonBinTools.writeString(writer, value.code)
          BaboonBinTools.writeString(writer, value.message)
          if (value.reason.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.reason.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Failure.Blabber] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Failure.Blabber(
              code = _root_.ponygirls.wire.Ueba.string(wire),
              message = _root_.ponygirls.wire.Ueba.string(wire),
              reason = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // code: #str
        // message: #str
        // reason: #opt[#str]
        3
      }
    
      def baboonDomainVersion: String = Failure.Blabber.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Blabber.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Blabber.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Blabber.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Blabber.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Failure.Blabber]] = Lazy(Failure.Blabber_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Failure.Blabber]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Failure.Blabber] = LazyInstance.value
    }
         
    
    final case class Haystack(
      code: String,
      message: String,
      spans: List[Span],
      currentRevision: Option[Int]
    ) extends Failure with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Failure.Haystack.baboonDomainVersion
      override def baboonDomainIdentifier: String = Failure.Haystack.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Failure.Haystack.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Failure.Haystack.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Failure.Haystack.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Failure.Haystack.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Failure.Haystack.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Failure.Haystack.baboonAdtType
    }
    
    object Haystack {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Haystack"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Failure"
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.getClass
      def codecJson: BaboonJsonCodec[Failure.Haystack] = Failure.Haystack_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Failure.Haystack] = Failure.Haystack_UEBACodec.instance
    }
    
    object Haystack_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Failure.Haystack, BaboonJsonCodec[Failure.Haystack]] {
      def encode(ctx: BaboonCodecContext, value: Failure.Haystack): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "code" -> Json.fromString(value.code),
          "message" -> Json.fromString(value.message),
          "spans" -> Json.fromValues(value.spans.map(e => Span_JsonCodec.instance.encode(ctx, e))),
          "currentRevision" -> value.currentRevision.map(v => Json.fromInt(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Failure.Haystack] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
              message <- getField(jsonObject, "message").flatMap(v => decodeString(v.hcursor))
              spans <- getField(jsonObject, "spans").flatMap(v => decodeList(Span_JsonCodec.circeDecoder)(v.hcursor))
              currentRevision <- getField(jsonObject, "currentRevision").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            } yield Failure.Haystack(code,message,spans,currentRevision)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Haystack: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Failure.Haystack.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Haystack.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Haystack.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Haystack.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Haystack.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Failure.Haystack]] = Lazy(Failure.Haystack_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Failure.Haystack]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Failure.Haystack] = LazyInstance.value
    }
    
    
    object Haystack_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Failure.Haystack, BaboonBinCodec[Failure.Haystack]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Failure.Haystack): Unit = {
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
                // code: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.code)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // message: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.message)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // spans: #lst[ponygirls.models.api/:#Span]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.spans.size)
                value.spans.foreach {
                  i =>
                    Span_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // currentRevision: #opt[#i32]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.currentRevision.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeInt(value.currentRevision.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.code)
          BaboonBinTools.writeString(writer, value.message)
          writer.writeInt(value.spans.size)
          value.spans.foreach {
            i =>
              Span_UEBACodec.instance.encode(ctx, writer, i)
          }
          if (value.currentRevision.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeInt(value.currentRevision.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Failure.Haystack] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Failure.Haystack(
              code = _root_.ponygirls.wire.Ueba.string(wire),
              message = _root_.ponygirls.wire.Ueba.string(wire),
              spans = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Span_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              currentRevision = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // code: #str
        // message: #str
        // spans: #lst[ponygirls.models.api/:#Span]
        // currentRevision: #opt[#i32]
        4
      }
    
      def baboonDomainVersion: String = Failure.Haystack.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Haystack.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Haystack.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Haystack.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Haystack.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Failure.Haystack]] = Lazy(Failure.Haystack_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Failure.Haystack]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Failure.Haystack] = LazyInstance.value
    }
         
    
    final case class Manure(
      requestId: UUID,
      failure: ManagementFailure
    ) extends Failure with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Failure.Manure.baboonDomainVersion
      override def baboonDomainIdentifier: String = Failure.Manure.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Failure.Manure.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Failure.Manure.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Failure.Manure.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Failure.Manure.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Failure.Manure.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Failure.Manure.baboonAdtType
    }
    
    object Manure {
      def baboonDomainVersion: String = "1.0.0"
      def baboonDomainIdentifier: String = "ponygirls.models.api"
      def baboonTypeIdentifier: String = "ponygirls.models.api/[ponygirls.models.api/:#Failure]#Manure"
      private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ponygirls.models.api/:#Failure"
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.getClass
      def codecJson: BaboonJsonCodec[Failure.Manure] = Failure.Manure_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Failure.Manure] = Failure.Manure_UEBACodec.instance
    }
    
    object Manure_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Failure.Manure, BaboonJsonCodec[Failure.Manure]] {
      def encode(ctx: BaboonCodecContext, value: Failure.Manure): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "requestId" -> Json.fromString(value.requestId.toString()),
          "failure" -> ManagementFailure_JsonCodec.instance.encode(ctx, value.failure)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Failure.Manure] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
              failure <- getField(jsonObject, "failure").flatMap(v => ManagementFailure_JsonCodec.circeDecoder(v.hcursor))
            } yield Failure.Manure(requestId,failure)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Manure: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Failure.Manure.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Manure.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Manure.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Manure.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Manure.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Failure.Manure]] = Lazy(Failure.Manure_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Failure.Manure]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Failure.Manure] = LazyInstance.value
    }
    
    
    object Manure_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Failure.Manure, BaboonBinCodec[Failure.Manure]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Failure.Manure): Unit = {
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
                // requestId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.requestId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // failure: ponygirls.models.api/:#ManagementFailure
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ManagementFailure_UEBACodec.instance.encode(ctx, fakeWriter, value.failure)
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
          BaboonBinTools.writeUid(writer, value.requestId)
          ManagementFailure_UEBACodec.instance.encode(ctx, writer, value.failure)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Failure.Manure] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Failure.Manure(
              requestId = BaboonBinTools.readUid(wire),
              failure = ManagementFailure_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // failure: ponygirls.models.api/:#ManagementFailure
        1
      }
    
      def baboonDomainVersion: String = Failure.Manure.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Failure.Manure.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Failure.Manure.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Failure.Manure.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Failure.Manure.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Failure.Manure]] = Lazy(Failure.Manure_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Failure.Manure]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Failure.Manure] = LazyInstance.value
    }
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Failure"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Failure] = Failure_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Failure] = Failure_UEBACodec.instance
  }
  
  object Failure_JsonCodec extends BaboonJsonCodec.BaseGenerated[Failure, BaboonJsonCodec[Failure]] {
    def encode(ctx: BaboonCodecContext, value: Failure): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case chronicle: Failure.Chronicle => Json.obj("Chronicle" -> Failure.Chronicle_JsonCodec.instance.encode(ctx, chronicle))
        
        case blabber: Failure.Blabber => Json.obj("Blabber" -> Failure.Blabber_JsonCodec.instance.encode(ctx, blabber))
        
        case haystack: Failure.Haystack => Json.obj("Haystack" -> Failure.Haystack_JsonCodec.instance.encode(ctx, haystack))
        
        case manure: Failure.Manure => Json.obj("Manure" -> Failure.Manure_JsonCodec.instance.encode(ctx, manure))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Failure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Chronicle" =>
                  Failure.Chronicle_JsonCodec.instance.decode(ctx, json)
                
                case "Blabber" =>
                  Failure.Blabber_JsonCodec.instance.decode(ctx, json)
                
                case "Haystack" =>
                  Failure.Haystack_JsonCodec.instance.decode(ctx, json)
                
                case "Manure" =>
                  Failure.Manure_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Failure: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Failure: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Failure: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Failure.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Failure.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Failure.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Failure]] = Lazy(Failure_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Failure]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Failure] = LazyInstance.value
  }
  
  
  object Failure_UEBACodec extends BaboonBinCodec.BaseGenerated[Failure, BaboonBinCodec[Failure]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Failure): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case chronicle: Failure.Chronicle => writer.writeByte(0)
          Failure.Chronicle_UEBACodec.instance.encode(ctx, writer, chronicle)
        case blabber: Failure.Blabber => writer.writeByte(1)
          Failure.Blabber_UEBACodec.instance.encode(ctx, writer, blabber)
        case haystack: Failure.Haystack => writer.writeByte(2)
          Failure.Haystack_UEBACodec.instance.encode(ctx, writer, haystack)
        case manure: Failure.Manure => writer.writeByte(3)
          Failure.Manure_UEBACodec.instance.encode(ctx, writer, manure)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Failure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Failure.Chronicle_UEBACodec.instance.decode(ctx, wire)
        case 1 => Failure.Blabber_UEBACodec.instance.decode(ctx, wire)
        case 2 => Failure.Haystack_UEBACodec.instance.decode(ctx, wire)
        case 3 => Failure.Manure_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Failure: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Failure.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Failure.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Failure.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Failure]] = Lazy(Failure_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Failure]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Failure] = LazyInstance.value
  }
}