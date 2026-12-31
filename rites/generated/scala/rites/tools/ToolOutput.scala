import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeDouble, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}

import java.io.ByteArrayOutputStream

package rites.tools {
  sealed trait ToolOutput extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ToolOutput.baboonDomainVersion
    override def baboonDomainIdentifier: String = ToolOutput.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ToolOutput.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ToolOutput.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ToolOutput.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ToolOutput.baboonMinReaderVersions
  }
  
  object ToolOutput {
    final case class ReadText(
      text: String
    ) extends ToolOutput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolOutput.ReadText.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolOutput.ReadText.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolOutput.ReadText.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolOutput.ReadText.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolOutput.ReadText.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolOutput.ReadText.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolOutput.ReadText.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.ReadText.baboonAdtType
    }
    
    object ReadText {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolOutput]#ReadText"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolOutput"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.getClass
      def codecJson: BaboonJsonCodec[ToolOutput.ReadText] = ToolOutput.ReadText_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolOutput.ReadText] = ToolOutput.ReadText_UEBACodec.instance
    }
    
    object ReadText_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolOutput.ReadText, BaboonJsonCodec[ToolOutput.ReadText]] {
      def encode(ctx: BaboonCodecContext, value: ToolOutput.ReadText): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolOutput.ReadText] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            } yield ToolOutput.ReadText(text)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReadText: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolOutput.ReadText.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolOutput.ReadText.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolOutput.ReadText.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolOutput.ReadText.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.ReadText.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolOutput.ReadText]] = Lazy(ToolOutput.ReadText_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolOutput.ReadText]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolOutput.ReadText] = LazyInstance.value
    }
    
    
    object ReadText_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolOutput.ReadText, BaboonBinCodec[ToolOutput.ReadText]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolOutput.ReadText): Unit = {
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
                // text: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.text)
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
          BaboonBinTools.writeString(writer, value.text)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolOutput.ReadText] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolOutput.ReadText(
              text = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        1
      }
    
      def baboonDomainVersion: String = ToolOutput.ReadText.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolOutput.ReadText.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolOutput.ReadText.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolOutput.ReadText.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.ReadText.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolOutput.ReadText]] = Lazy(ToolOutput.ReadText_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolOutput.ReadText]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolOutput.ReadText] = LazyInstance.value
    }
         
    
    final case class ReadImage(
      image: ToolImage,
      note: String
    ) extends ToolOutput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolOutput.ReadImage.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolOutput.ReadImage.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolOutput.ReadImage.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolOutput.ReadImage.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolOutput.ReadImage.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolOutput.ReadImage.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolOutput.ReadImage.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.ReadImage.baboonAdtType
    }
    
    object ReadImage {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolOutput]#ReadImage"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolOutput"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.getClass
      def codecJson: BaboonJsonCodec[ToolOutput.ReadImage] = ToolOutput.ReadImage_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolOutput.ReadImage] = ToolOutput.ReadImage_UEBACodec.instance
    }
    
    object ReadImage_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolOutput.ReadImage, BaboonJsonCodec[ToolOutput.ReadImage]] {
      def encode(ctx: BaboonCodecContext, value: ToolOutput.ReadImage): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "image" -> ToolImage_JsonCodec.instance.encode(ctx, value.image),
          "note" -> Json.fromString(value.note)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolOutput.ReadImage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              image <- getField(jsonObject, "image").flatMap(v => ToolImage_JsonCodec.circeDecoder(v.hcursor))
              note <- getField(jsonObject, "note").flatMap(v => decodeString(v.hcursor))
            } yield ToolOutput.ReadImage(image,note)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReadImage: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolOutput.ReadImage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolOutput.ReadImage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolOutput.ReadImage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolOutput.ReadImage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.ReadImage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolOutput.ReadImage]] = Lazy(ToolOutput.ReadImage_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolOutput.ReadImage]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolOutput.ReadImage] = LazyInstance.value
    }
    
    
    object ReadImage_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolOutput.ReadImage, BaboonBinCodec[ToolOutput.ReadImage]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolOutput.ReadImage): Unit = {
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
                // image: rites.tools/:#ToolImage
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ToolImage_UEBACodec.instance.encode(ctx, fakeWriter, value.image)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // note: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.note)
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
          ToolImage_UEBACodec.instance.encode(ctx, writer, value.image)
          BaboonBinTools.writeString(writer, value.note)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolOutput.ReadImage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolOutput.ReadImage(
              image = ToolImage_UEBACodec.instance.decode(ctx, wire).toTry.get,
              note = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // image: rites.tools/:#ToolImage
        // note: #str
        2
      }
    
      def baboonDomainVersion: String = ToolOutput.ReadImage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolOutput.ReadImage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolOutput.ReadImage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolOutput.ReadImage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.ReadImage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolOutput.ReadImage]] = Lazy(ToolOutput.ReadImage_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolOutput.ReadImage]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolOutput.ReadImage] = LazyInstance.value
    }
         
    
    final case class Bash(
      output: String,
      truncated: Boolean,
      fullOutputPath: Option[String],
      fullOutputError: Option[String],
      exitCode: Double,
      wallTimeSeconds: Double
    ) extends ToolOutput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolOutput.Bash.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolOutput.Bash.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolOutput.Bash.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolOutput.Bash.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolOutput.Bash.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolOutput.Bash.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolOutput.Bash.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.Bash.baboonAdtType
    }
    
    object Bash {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolOutput]#Bash"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolOutput"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.getClass
      def codecJson: BaboonJsonCodec[ToolOutput.Bash] = ToolOutput.Bash_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolOutput.Bash] = ToolOutput.Bash_UEBACodec.instance
    }
    
    object Bash_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolOutput.Bash, BaboonJsonCodec[ToolOutput.Bash]] {
      def encode(ctx: BaboonCodecContext, value: ToolOutput.Bash): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "output" -> Json.fromString(value.output),
          "truncated" -> Json.fromBoolean(value.truncated),
          "fullOutputPath" -> value.fullOutputPath.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "fullOutputError" -> value.fullOutputError.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "exitCode" -> Json.fromDouble(value.exitCode).get,
          "wallTimeSeconds" -> Json.fromDouble(value.wallTimeSeconds).get
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolOutput.Bash] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              output <- getField(jsonObject, "output").flatMap(v => decodeString(v.hcursor))
              truncated <- getField(jsonObject, "truncated").flatMap(v => decodeBoolean(v.hcursor))
              fullOutputPath <- getField(jsonObject, "fullOutputPath").flatMap(v => decodeOption(decodeString)(v.hcursor))
              fullOutputError <- getField(jsonObject, "fullOutputError").flatMap(v => decodeOption(decodeString)(v.hcursor))
              exitCode <- getField(jsonObject, "exitCode").flatMap(v => decodeDouble(v.hcursor))
              wallTimeSeconds <- getField(jsonObject, "wallTimeSeconds").flatMap(v => decodeDouble(v.hcursor))
            } yield ToolOutput.Bash(output,truncated,fullOutputPath,fullOutputError,exitCode,wallTimeSeconds)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Bash: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolOutput.Bash.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolOutput.Bash.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolOutput.Bash.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolOutput.Bash.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.Bash.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolOutput.Bash]] = Lazy(ToolOutput.Bash_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolOutput.Bash]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolOutput.Bash] = LazyInstance.value
    }
    
    
    object Bash_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolOutput.Bash, BaboonBinCodec[ToolOutput.Bash]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolOutput.Bash): Unit = {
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
                // output: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.output)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // truncated: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.truncated)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // fullOutputPath: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.fullOutputPath.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.fullOutputPath.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // fullOutputError: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.fullOutputError.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.fullOutputError.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // exitCode: #f64
                val before = writeMemoryStream.size()
                fakeWriter.writeDouble(value.exitCode)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 8, "Invalid UEBA field length: " + length)
              }
              {
                // wallTimeSeconds: #f64
                val before = writeMemoryStream.size()
                fakeWriter.writeDouble(value.wallTimeSeconds)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 8, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.output)
          writer.writeBoolean(value.truncated)
          if (value.fullOutputPath.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.fullOutputPath.get)
          }
          if (value.fullOutputError.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.fullOutputError.get)
          }
          writer.writeDouble(value.exitCode)
          writer.writeDouble(value.wallTimeSeconds)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolOutput.Bash] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolOutput.Bash(
              output = _root_.ponygirls.wire.Ueba.string(wire),
              truncated = _root_.ponygirls.wire.Ueba.flag(wire),
              fullOutputPath = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              fullOutputError = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              exitCode = wire.readDouble(),
              wallTimeSeconds = wire.readDouble()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // output: #str
        // fullOutputPath: #opt[#str]
        // fullOutputError: #opt[#str]
        3
      }
    
      def baboonDomainVersion: String = ToolOutput.Bash.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolOutput.Bash.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolOutput.Bash.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolOutput.Bash.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolOutput.Bash.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolOutput.Bash]] = Lazy(ToolOutput.Bash_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolOutput.Bash]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolOutput.Bash] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#ToolOutput"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ToolOutput] = ToolOutput_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ToolOutput] = ToolOutput_UEBACodec.instance
  }
  
  object ToolOutput_JsonCodec extends BaboonJsonCodec.BaseGenerated[ToolOutput, BaboonJsonCodec[ToolOutput]] {
    def encode(ctx: BaboonCodecContext, value: ToolOutput): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case readtext: ToolOutput.ReadText => Json.obj("ReadText" -> ToolOutput.ReadText_JsonCodec.instance.encode(ctx, readtext))
        
        case readimage: ToolOutput.ReadImage => Json.obj("ReadImage" -> ToolOutput.ReadImage_JsonCodec.instance.encode(ctx, readimage))
        
        case bash: ToolOutput.Bash => Json.obj("Bash" -> ToolOutput.Bash_JsonCodec.instance.encode(ctx, bash))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolOutput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "ReadText" =>
                  ToolOutput.ReadText_JsonCodec.instance.decode(ctx, json)
                
                case "ReadImage" =>
                  ToolOutput.ReadImage_JsonCodec.instance.decode(ctx, json)
                
                case "Bash" =>
                  ToolOutput.Bash_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolOutput: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolOutput: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolOutput: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ToolOutput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolOutput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolOutput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolOutput]] = Lazy(ToolOutput_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolOutput]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ToolOutput] = LazyInstance.value
  }
  
  
  object ToolOutput_UEBACodec extends BaboonBinCodec.BaseGenerated[ToolOutput, BaboonBinCodec[ToolOutput]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolOutput): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case readtext: ToolOutput.ReadText => writer.writeByte(0)
          ToolOutput.ReadText_UEBACodec.instance.encode(ctx, writer, readtext)
        case readimage: ToolOutput.ReadImage => writer.writeByte(1)
          ToolOutput.ReadImage_UEBACodec.instance.encode(ctx, writer, readimage)
        case bash: ToolOutput.Bash => writer.writeByte(2)
          ToolOutput.Bash_UEBACodec.instance.encode(ctx, writer, bash)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolOutput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => ToolOutput.ReadText_UEBACodec.instance.decode(ctx, wire)
        case 1 => ToolOutput.ReadImage_UEBACodec.instance.decode(ctx, wire)
        case 2 => ToolOutput.Bash_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ToolOutput: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = ToolOutput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolOutput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolOutput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolOutput]] = Lazy(ToolOutput_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ToolOutput]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ToolOutput] = LazyInstance.value
  }
}