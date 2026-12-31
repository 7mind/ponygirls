import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package reins.api {
  sealed trait GatewayReply extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GatewayReply.baboonDomainVersion
    override def baboonDomainIdentifier: String = GatewayReply.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GatewayReply.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GatewayReply.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GatewayReply.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GatewayReply.baboonMinReaderVersions
  }
  
  object GatewayReply {
    final case class Status(
      state: NetworkState,
      url: String,
      reason: Option[String],
      detail: Option[String]
    ) extends GatewayReply with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = GatewayReply.Status.baboonDomainVersion
      override def baboonDomainIdentifier: String = GatewayReply.Status.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = GatewayReply.Status.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = GatewayReply.Status.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = GatewayReply.Status.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = GatewayReply.Status.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = GatewayReply.Status.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Status.baboonAdtType
    }
    
    object Status {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#GatewayReply]#Status"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#GatewayReply"
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.getClass
      def codecJson: BaboonJsonCodec[GatewayReply.Status] = GatewayReply.Status_JsonCodec.instance
      def codecUeba: BaboonBinCodec[GatewayReply.Status] = GatewayReply.Status_UEBACodec.instance
    }
    
    object Status_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[GatewayReply.Status, BaboonJsonCodec[GatewayReply.Status]] {
      def encode(ctx: BaboonCodecContext, value: GatewayReply.Status): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "state" -> NetworkState_JsonCodec.instance.encode(ctx, value.state),
          "url" -> Json.fromString(value.url),
          "reason" -> value.reason.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "detail" -> value.detail.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GatewayReply.Status] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              state <- getField(jsonObject, "state").flatMap(v => NetworkState_JsonCodec.circeDecoder(v.hcursor))
              url <- getField(jsonObject, "url").flatMap(v => decodeString(v.hcursor))
              reason <- getField(jsonObject, "reason").flatMap(v => decodeOption(decodeString)(v.hcursor))
              detail <- getField(jsonObject, "detail").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield GatewayReply.Status(state,url,reason,detail)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Status: object expected"))
        }
      }
    
      def baboonDomainVersion: String = GatewayReply.Status.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Status.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Status.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Status.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Status.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Status]] = Lazy(GatewayReply.Status_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Status]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[GatewayReply.Status] = LazyInstance.value
    }
    
    
    object Status_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[GatewayReply.Status, BaboonBinCodec[GatewayReply.Status]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GatewayReply.Status): Unit = {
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
          if (value.reason.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.reason.get)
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GatewayReply.Status] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            GatewayReply.Status(
              state = NetworkState_UEBACodec.instance.decode(ctx, wire).toTry.get,
              url = _root_.ponygirls.wire.Ueba.string(wire),
              reason = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              detail = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // url: #str
        // reason: #opt[#str]
        // detail: #opt[#str]
        3
      }
    
      def baboonDomainVersion: String = GatewayReply.Status.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Status.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Status.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Status.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Status.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GatewayReply.Status]] = Lazy(GatewayReply.Status_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[GatewayReply.Status]] = cachedLazyInstance
      override def instance: BaboonBinCodec[GatewayReply.Status] = LazyInstance.value
    }
         
    
    final case class Invalid(
      
    ) extends GatewayReply with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = GatewayReply.Invalid.baboonDomainVersion
      override def baboonDomainIdentifier: String = GatewayReply.Invalid.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = GatewayReply.Invalid.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = GatewayReply.Invalid.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = GatewayReply.Invalid.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = GatewayReply.Invalid.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = GatewayReply.Invalid.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Invalid.baboonAdtType
    }
    
    object Invalid {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#GatewayReply]#Invalid"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#GatewayReply"
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.getClass
      def codecJson: BaboonJsonCodec[GatewayReply.Invalid] = GatewayReply.Invalid_JsonCodec.instance
      def codecUeba: BaboonBinCodec[GatewayReply.Invalid] = GatewayReply.Invalid_UEBACodec.instance
    }
    
    object Invalid_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[GatewayReply.Invalid, BaboonJsonCodec[GatewayReply.Invalid]] {
      def encode(ctx: BaboonCodecContext, value: GatewayReply.Invalid): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GatewayReply.Invalid] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(GatewayReply.Invalid())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Invalid: object expected"))
        }
      }
    
      def baboonDomainVersion: String = GatewayReply.Invalid.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Invalid.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Invalid.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Invalid.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Invalid.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Invalid]] = Lazy(GatewayReply.Invalid_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Invalid]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[GatewayReply.Invalid] = LazyInstance.value
    }
    
    
    object Invalid_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[GatewayReply.Invalid, BaboonBinCodec[GatewayReply.Invalid]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GatewayReply.Invalid): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GatewayReply.Invalid] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            GatewayReply.Invalid(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = GatewayReply.Invalid.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Invalid.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Invalid.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Invalid.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Invalid.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GatewayReply.Invalid]] = Lazy(GatewayReply.Invalid_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[GatewayReply.Invalid]] = cachedLazyInstance
      override def instance: BaboonBinCodec[GatewayReply.Invalid] = LazyInstance.value
    }
         
    
    final case class Conflict(
      
    ) extends GatewayReply with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = GatewayReply.Conflict.baboonDomainVersion
      override def baboonDomainIdentifier: String = GatewayReply.Conflict.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = GatewayReply.Conflict.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = GatewayReply.Conflict.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = GatewayReply.Conflict.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = GatewayReply.Conflict.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = GatewayReply.Conflict.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Conflict.baboonAdtType
    }
    
    object Conflict {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#GatewayReply]#Conflict"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#GatewayReply"
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.getClass
      def codecJson: BaboonJsonCodec[GatewayReply.Conflict] = GatewayReply.Conflict_JsonCodec.instance
      def codecUeba: BaboonBinCodec[GatewayReply.Conflict] = GatewayReply.Conflict_UEBACodec.instance
    }
    
    object Conflict_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[GatewayReply.Conflict, BaboonJsonCodec[GatewayReply.Conflict]] {
      def encode(ctx: BaboonCodecContext, value: GatewayReply.Conflict): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GatewayReply.Conflict] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(GatewayReply.Conflict())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Conflict: object expected"))
        }
      }
    
      def baboonDomainVersion: String = GatewayReply.Conflict.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Conflict.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Conflict.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Conflict.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Conflict.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Conflict]] = Lazy(GatewayReply.Conflict_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Conflict]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[GatewayReply.Conflict] = LazyInstance.value
    }
    
    
    object Conflict_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[GatewayReply.Conflict, BaboonBinCodec[GatewayReply.Conflict]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GatewayReply.Conflict): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GatewayReply.Conflict] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            GatewayReply.Conflict(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = GatewayReply.Conflict.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Conflict.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Conflict.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Conflict.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Conflict.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GatewayReply.Conflict]] = Lazy(GatewayReply.Conflict_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[GatewayReply.Conflict]] = cachedLazyInstance
      override def instance: BaboonBinCodec[GatewayReply.Conflict] = LazyInstance.value
    }
         
    
    final case class Unavailable(
      
    ) extends GatewayReply with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = GatewayReply.Unavailable.baboonDomainVersion
      override def baboonDomainIdentifier: String = GatewayReply.Unavailable.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = GatewayReply.Unavailable.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = GatewayReply.Unavailable.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = GatewayReply.Unavailable.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = GatewayReply.Unavailable.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = GatewayReply.Unavailable.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Unavailable.baboonAdtType
    }
    
    object Unavailable {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#GatewayReply]#Unavailable"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#GatewayReply"
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.getClass
      def codecJson: BaboonJsonCodec[GatewayReply.Unavailable] = GatewayReply.Unavailable_JsonCodec.instance
      def codecUeba: BaboonBinCodec[GatewayReply.Unavailable] = GatewayReply.Unavailable_UEBACodec.instance
    }
    
    object Unavailable_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[GatewayReply.Unavailable, BaboonJsonCodec[GatewayReply.Unavailable]] {
      def encode(ctx: BaboonCodecContext, value: GatewayReply.Unavailable): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GatewayReply.Unavailable] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(GatewayReply.Unavailable())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Unavailable: object expected"))
        }
      }
    
      def baboonDomainVersion: String = GatewayReply.Unavailable.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Unavailable.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Unavailable.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Unavailable.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Unavailable.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Unavailable]] = Lazy(GatewayReply.Unavailable_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[GatewayReply.Unavailable]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[GatewayReply.Unavailable] = LazyInstance.value
    }
    
    
    object Unavailable_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[GatewayReply.Unavailable, BaboonBinCodec[GatewayReply.Unavailable]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GatewayReply.Unavailable): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GatewayReply.Unavailable] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            GatewayReply.Unavailable(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = GatewayReply.Unavailable.baboonDomainVersion
      
      def baboonDomainIdentifier: String = GatewayReply.Unavailable.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = GatewayReply.Unavailable.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = GatewayReply.Unavailable.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = GatewayReply.Unavailable.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GatewayReply.Unavailable]] = Lazy(GatewayReply.Unavailable_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[GatewayReply.Unavailable]] = cachedLazyInstance
      override def instance: BaboonBinCodec[GatewayReply.Unavailable] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#GatewayReply"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GatewayReply] = GatewayReply_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GatewayReply] = GatewayReply_UEBACodec.instance
  }
  
  object GatewayReply_JsonCodec extends BaboonJsonCodec.BaseGenerated[GatewayReply, BaboonJsonCodec[GatewayReply]] {
    def encode(ctx: BaboonCodecContext, value: GatewayReply): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case status: GatewayReply.Status => Json.obj("Status" -> GatewayReply.Status_JsonCodec.instance.encode(ctx, status))
        
        case invalid: GatewayReply.Invalid => Json.obj("Invalid" -> GatewayReply.Invalid_JsonCodec.instance.encode(ctx, invalid))
        
        case conflict: GatewayReply.Conflict => Json.obj("Conflict" -> GatewayReply.Conflict_JsonCodec.instance.encode(ctx, conflict))
        
        case unavailable: GatewayReply.Unavailable => Json.obj("Unavailable" -> GatewayReply.Unavailable_JsonCodec.instance.encode(ctx, unavailable))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GatewayReply] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Status" =>
                  GatewayReply.Status_JsonCodec.instance.decode(ctx, json)
                
                case "Invalid" =>
                  GatewayReply.Invalid_JsonCodec.instance.decode(ctx, json)
                
                case "Conflict" =>
                  GatewayReply.Conflict_JsonCodec.instance.decode(ctx, json)
                
                case "Unavailable" =>
                  GatewayReply.Unavailable_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to GatewayReply: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to GatewayReply: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to GatewayReply: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GatewayReply.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GatewayReply.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GatewayReply.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GatewayReply]] = Lazy(GatewayReply_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GatewayReply]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GatewayReply] = LazyInstance.value
  }
  
  
  object GatewayReply_UEBACodec extends BaboonBinCodec.BaseGenerated[GatewayReply, BaboonBinCodec[GatewayReply]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GatewayReply): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case status: GatewayReply.Status => writer.writeByte(0)
          GatewayReply.Status_UEBACodec.instance.encode(ctx, writer, status)
        case invalid: GatewayReply.Invalid => writer.writeByte(1)
          GatewayReply.Invalid_UEBACodec.instance.encode(ctx, writer, invalid)
        case conflict: GatewayReply.Conflict => writer.writeByte(2)
          GatewayReply.Conflict_UEBACodec.instance.encode(ctx, writer, conflict)
        case unavailable: GatewayReply.Unavailable => writer.writeByte(3)
          GatewayReply.Unavailable_UEBACodec.instance.encode(ctx, writer, unavailable)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GatewayReply] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => GatewayReply.Status_UEBACodec.instance.decode(ctx, wire)
        case 1 => GatewayReply.Invalid_UEBACodec.instance.decode(ctx, wire)
        case 2 => GatewayReply.Conflict_UEBACodec.instance.decode(ctx, wire)
        case 3 => GatewayReply.Unavailable_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to GatewayReply: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = GatewayReply.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GatewayReply.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GatewayReply.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GatewayReply]] = Lazy(GatewayReply_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GatewayReply]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GatewayReply] = LazyInstance.value
  }
}