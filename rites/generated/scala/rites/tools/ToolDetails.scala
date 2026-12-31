import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeDouble, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package rites.tools {
  sealed trait ToolDetails extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ToolDetails.baboonDomainVersion
    override def baboonDomainIdentifier: String = ToolDetails.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ToolDetails.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ToolDetails.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ToolDetails.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ToolDetails.baboonMinReaderVersions
  }
  
  object ToolDetails {
    final case class Read(
      truncation: Option[Truncation],
      imageUnsupportedByModel: Option[String]
    ) extends ToolDetails with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolDetails.Read.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolDetails.Read.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolDetails.Read.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolDetails.Read.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolDetails.Read.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolDetails.Read.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolDetails.Read.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Read.baboonAdtType
    }
    
    object Read {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolDetails]#Read"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolDetails"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.getClass
      def codecJson: BaboonJsonCodec[ToolDetails.Read] = ToolDetails.Read_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolDetails.Read] = ToolDetails.Read_UEBACodec.instance
    }
    
    object Read_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolDetails.Read, BaboonJsonCodec[ToolDetails.Read]] {
      def encode(ctx: BaboonCodecContext, value: ToolDetails.Read): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "truncation" -> value.truncation.map(v => Truncation_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "imageUnsupportedByModel" -> value.imageUnsupportedByModel.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolDetails.Read] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              truncation <- getField(jsonObject, "truncation").flatMap(v => decodeOption(Truncation_JsonCodec.circeDecoder)(v.hcursor))
              imageUnsupportedByModel <- getField(jsonObject, "imageUnsupportedByModel").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield ToolDetails.Read(truncation,imageUnsupportedByModel)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Read: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolDetails.Read.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Read.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Read.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Read.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Read.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Read]] = Lazy(ToolDetails.Read_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Read]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolDetails.Read] = LazyInstance.value
    }
    
    
    object Read_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolDetails.Read, BaboonBinCodec[ToolDetails.Read]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolDetails.Read): Unit = {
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
                // truncation: #opt[rites.tools/:#Truncation]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.truncation.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Truncation_UEBACodec.instance.encode(ctx, fakeWriter, value.truncation.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // imageUnsupportedByModel: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.imageUnsupportedByModel.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.imageUnsupportedByModel.get)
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
          if (value.truncation.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Truncation_UEBACodec.instance.encode(ctx, writer, value.truncation.get)
          }
          if (value.imageUnsupportedByModel.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.imageUnsupportedByModel.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolDetails.Read] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolDetails.Read(
              truncation = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Truncation_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              imageUnsupportedByModel = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // truncation: #opt[rites.tools/:#Truncation]
        // imageUnsupportedByModel: #opt[#str]
        2
      }
    
      def baboonDomainVersion: String = ToolDetails.Read.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Read.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Read.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Read.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Read.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolDetails.Read]] = Lazy(ToolDetails.Read_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolDetails.Read]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolDetails.Read] = LazyInstance.value
    }
         
    
    final case class Bash(
      truncation: Option[Truncation],
      fullOutputPath: Option[String],
      fullOutputError: Option[String]
    ) extends ToolDetails with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolDetails.Bash.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolDetails.Bash.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolDetails.Bash.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolDetails.Bash.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolDetails.Bash.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolDetails.Bash.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolDetails.Bash.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Bash.baboonAdtType
    }
    
    object Bash {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolDetails]#Bash"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolDetails"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.getClass
      def codecJson: BaboonJsonCodec[ToolDetails.Bash] = ToolDetails.Bash_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolDetails.Bash] = ToolDetails.Bash_UEBACodec.instance
    }
    
    object Bash_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolDetails.Bash, BaboonJsonCodec[ToolDetails.Bash]] {
      def encode(ctx: BaboonCodecContext, value: ToolDetails.Bash): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "truncation" -> value.truncation.map(v => Truncation_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "fullOutputPath" -> value.fullOutputPath.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "fullOutputError" -> value.fullOutputError.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolDetails.Bash] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              truncation <- getField(jsonObject, "truncation").flatMap(v => decodeOption(Truncation_JsonCodec.circeDecoder)(v.hcursor))
              fullOutputPath <- getField(jsonObject, "fullOutputPath").flatMap(v => decodeOption(decodeString)(v.hcursor))
              fullOutputError <- getField(jsonObject, "fullOutputError").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield ToolDetails.Bash(truncation,fullOutputPath,fullOutputError)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Bash: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolDetails.Bash.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Bash.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Bash.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Bash.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Bash.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Bash]] = Lazy(ToolDetails.Bash_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Bash]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolDetails.Bash] = LazyInstance.value
    }
    
    
    object Bash_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolDetails.Bash, BaboonBinCodec[ToolDetails.Bash]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolDetails.Bash): Unit = {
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
                // truncation: #opt[rites.tools/:#Truncation]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.truncation.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Truncation_UEBACodec.instance.encode(ctx, fakeWriter, value.truncation.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
          if (value.truncation.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Truncation_UEBACodec.instance.encode(ctx, writer, value.truncation.get)
          }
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
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolDetails.Bash] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolDetails.Bash(
              truncation = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Truncation_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              fullOutputPath = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              fullOutputError = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // truncation: #opt[rites.tools/:#Truncation]
        // fullOutputPath: #opt[#str]
        // fullOutputError: #opt[#str]
        3
      }
    
      def baboonDomainVersion: String = ToolDetails.Bash.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Bash.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Bash.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Bash.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Bash.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolDetails.Bash]] = Lazy(ToolDetails.Bash_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolDetails.Bash]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolDetails.Bash] = LazyInstance.value
    }
         
    
    final case class Edit(
      diff: String,
      patch: String,
      firstChangedLine: Option[Double]
    ) extends ToolDetails with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolDetails.Edit.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolDetails.Edit.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolDetails.Edit.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolDetails.Edit.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolDetails.Edit.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolDetails.Edit.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolDetails.Edit.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Edit.baboonAdtType
    }
    
    object Edit {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolDetails]#Edit"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolDetails"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.getClass
      def codecJson: BaboonJsonCodec[ToolDetails.Edit] = ToolDetails.Edit_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolDetails.Edit] = ToolDetails.Edit_UEBACodec.instance
    }
    
    object Edit_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolDetails.Edit, BaboonJsonCodec[ToolDetails.Edit]] {
      def encode(ctx: BaboonCodecContext, value: ToolDetails.Edit): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "diff" -> Json.fromString(value.diff),
          "patch" -> Json.fromString(value.patch),
          "firstChangedLine" -> value.firstChangedLine.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolDetails.Edit] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              diff <- getField(jsonObject, "diff").flatMap(v => decodeString(v.hcursor))
              patch <- getField(jsonObject, "patch").flatMap(v => decodeString(v.hcursor))
              firstChangedLine <- getField(jsonObject, "firstChangedLine").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolDetails.Edit(diff,patch,firstChangedLine)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Edit: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolDetails.Edit.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Edit.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Edit.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Edit.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Edit.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Edit]] = Lazy(ToolDetails.Edit_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Edit]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolDetails.Edit] = LazyInstance.value
    }
    
    
    object Edit_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolDetails.Edit, BaboonBinCodec[ToolDetails.Edit]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolDetails.Edit): Unit = {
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
                // diff: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.diff)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // patch: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.patch)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // firstChangedLine: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.firstChangedLine.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.firstChangedLine.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.diff)
          BaboonBinTools.writeString(writer, value.patch)
          if (value.firstChangedLine.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.firstChangedLine.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolDetails.Edit] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolDetails.Edit(
              diff = _root_.ponygirls.wire.Ueba.string(wire),
              patch = _root_.ponygirls.wire.Ueba.string(wire),
              firstChangedLine = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // diff: #str
        // patch: #str
        // firstChangedLine: #opt[#f64]
        3
      }
    
      def baboonDomainVersion: String = ToolDetails.Edit.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Edit.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Edit.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Edit.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Edit.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolDetails.Edit]] = Lazy(ToolDetails.Edit_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolDetails.Edit]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolDetails.Edit] = LazyInstance.value
    }
         
    
    final case class Grep(
      truncation: Option[Truncation],
      matchLimitReached: Option[Double],
      linesTruncated: Option[Boolean]
    ) extends ToolDetails with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolDetails.Grep.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolDetails.Grep.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolDetails.Grep.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolDetails.Grep.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolDetails.Grep.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolDetails.Grep.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolDetails.Grep.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Grep.baboonAdtType
    }
    
    object Grep {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolDetails]#Grep"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolDetails"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.getClass
      def codecJson: BaboonJsonCodec[ToolDetails.Grep] = ToolDetails.Grep_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolDetails.Grep] = ToolDetails.Grep_UEBACodec.instance
    }
    
    object Grep_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolDetails.Grep, BaboonJsonCodec[ToolDetails.Grep]] {
      def encode(ctx: BaboonCodecContext, value: ToolDetails.Grep): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "truncation" -> value.truncation.map(v => Truncation_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "matchLimitReached" -> value.matchLimitReached.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
          "linesTruncated" -> value.linesTruncated.map(v => Json.fromBoolean(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolDetails.Grep] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              truncation <- getField(jsonObject, "truncation").flatMap(v => decodeOption(Truncation_JsonCodec.circeDecoder)(v.hcursor))
              matchLimitReached <- getField(jsonObject, "matchLimitReached").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
              linesTruncated <- getField(jsonObject, "linesTruncated").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
            } yield ToolDetails.Grep(truncation,matchLimitReached,linesTruncated)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Grep: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolDetails.Grep.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Grep.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Grep.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Grep.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Grep.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Grep]] = Lazy(ToolDetails.Grep_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Grep]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolDetails.Grep] = LazyInstance.value
    }
    
    
    object Grep_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolDetails.Grep, BaboonBinCodec[ToolDetails.Grep]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolDetails.Grep): Unit = {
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
                // truncation: #opt[rites.tools/:#Truncation]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.truncation.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Truncation_UEBACodec.instance.encode(ctx, fakeWriter, value.truncation.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // matchLimitReached: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.matchLimitReached.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.matchLimitReached.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // linesTruncated: #opt[#bit]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.linesTruncated.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeBoolean(value.linesTruncated.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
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
          if (value.truncation.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Truncation_UEBACodec.instance.encode(ctx, writer, value.truncation.get)
          }
          if (value.matchLimitReached.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.matchLimitReached.get)
          }
          if (value.linesTruncated.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeBoolean(value.linesTruncated.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolDetails.Grep] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolDetails.Grep(
              truncation = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Truncation_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              matchLimitReached = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
              linesTruncated = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // truncation: #opt[rites.tools/:#Truncation]
        // matchLimitReached: #opt[#f64]
        // linesTruncated: #opt[#bit]
        3
      }
    
      def baboonDomainVersion: String = ToolDetails.Grep.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Grep.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Grep.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Grep.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Grep.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolDetails.Grep]] = Lazy(ToolDetails.Grep_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolDetails.Grep]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolDetails.Grep] = LazyInstance.value
    }
         
    
    final case class Find(
      truncation: Option[Truncation],
      resultLimitReached: Option[Double]
    ) extends ToolDetails with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolDetails.Find.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolDetails.Find.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolDetails.Find.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolDetails.Find.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolDetails.Find.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolDetails.Find.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolDetails.Find.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Find.baboonAdtType
    }
    
    object Find {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolDetails]#Find"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolDetails"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.getClass
      def codecJson: BaboonJsonCodec[ToolDetails.Find] = ToolDetails.Find_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolDetails.Find] = ToolDetails.Find_UEBACodec.instance
    }
    
    object Find_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolDetails.Find, BaboonJsonCodec[ToolDetails.Find]] {
      def encode(ctx: BaboonCodecContext, value: ToolDetails.Find): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "truncation" -> value.truncation.map(v => Truncation_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "resultLimitReached" -> value.resultLimitReached.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolDetails.Find] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              truncation <- getField(jsonObject, "truncation").flatMap(v => decodeOption(Truncation_JsonCodec.circeDecoder)(v.hcursor))
              resultLimitReached <- getField(jsonObject, "resultLimitReached").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolDetails.Find(truncation,resultLimitReached)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Find: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolDetails.Find.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Find.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Find.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Find.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Find.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Find]] = Lazy(ToolDetails.Find_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Find]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolDetails.Find] = LazyInstance.value
    }
    
    
    object Find_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolDetails.Find, BaboonBinCodec[ToolDetails.Find]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolDetails.Find): Unit = {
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
                // truncation: #opt[rites.tools/:#Truncation]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.truncation.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Truncation_UEBACodec.instance.encode(ctx, fakeWriter, value.truncation.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // resultLimitReached: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.resultLimitReached.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.resultLimitReached.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
          if (value.truncation.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Truncation_UEBACodec.instance.encode(ctx, writer, value.truncation.get)
          }
          if (value.resultLimitReached.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.resultLimitReached.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolDetails.Find] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolDetails.Find(
              truncation = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Truncation_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              resultLimitReached = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // truncation: #opt[rites.tools/:#Truncation]
        // resultLimitReached: #opt[#f64]
        2
      }
    
      def baboonDomainVersion: String = ToolDetails.Find.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Find.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Find.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Find.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Find.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolDetails.Find]] = Lazy(ToolDetails.Find_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolDetails.Find]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolDetails.Find] = LazyInstance.value
    }
         
    
    final case class Ls(
      truncation: Option[Truncation],
      entryLimitReached: Option[Double]
    ) extends ToolDetails with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolDetails.Ls.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolDetails.Ls.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolDetails.Ls.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolDetails.Ls.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolDetails.Ls.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolDetails.Ls.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolDetails.Ls.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Ls.baboonAdtType
    }
    
    object Ls {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolDetails]#Ls"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolDetails"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.getClass
      def codecJson: BaboonJsonCodec[ToolDetails.Ls] = ToolDetails.Ls_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolDetails.Ls] = ToolDetails.Ls_UEBACodec.instance
    }
    
    object Ls_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolDetails.Ls, BaboonJsonCodec[ToolDetails.Ls]] {
      def encode(ctx: BaboonCodecContext, value: ToolDetails.Ls): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "truncation" -> value.truncation.map(v => Truncation_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "entryLimitReached" -> value.entryLimitReached.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolDetails.Ls] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              truncation <- getField(jsonObject, "truncation").flatMap(v => decodeOption(Truncation_JsonCodec.circeDecoder)(v.hcursor))
              entryLimitReached <- getField(jsonObject, "entryLimitReached").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolDetails.Ls(truncation,entryLimitReached)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Ls: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolDetails.Ls.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Ls.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Ls.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Ls.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Ls.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Ls]] = Lazy(ToolDetails.Ls_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolDetails.Ls]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolDetails.Ls] = LazyInstance.value
    }
    
    
    object Ls_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolDetails.Ls, BaboonBinCodec[ToolDetails.Ls]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolDetails.Ls): Unit = {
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
                // truncation: #opt[rites.tools/:#Truncation]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.truncation.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Truncation_UEBACodec.instance.encode(ctx, fakeWriter, value.truncation.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // entryLimitReached: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.entryLimitReached.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.entryLimitReached.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
          if (value.truncation.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Truncation_UEBACodec.instance.encode(ctx, writer, value.truncation.get)
          }
          if (value.entryLimitReached.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.entryLimitReached.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolDetails.Ls] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolDetails.Ls(
              truncation = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Truncation_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              entryLimitReached = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // truncation: #opt[rites.tools/:#Truncation]
        // entryLimitReached: #opt[#f64]
        2
      }
    
      def baboonDomainVersion: String = ToolDetails.Ls.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolDetails.Ls.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolDetails.Ls.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolDetails.Ls.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolDetails.Ls.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolDetails.Ls]] = Lazy(ToolDetails.Ls_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolDetails.Ls]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolDetails.Ls] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#ToolDetails"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ToolDetails] = ToolDetails_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ToolDetails] = ToolDetails_UEBACodec.instance
  }
  
  object ToolDetails_JsonCodec extends BaboonJsonCodec.BaseGenerated[ToolDetails, BaboonJsonCodec[ToolDetails]] {
    def encode(ctx: BaboonCodecContext, value: ToolDetails): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case read: ToolDetails.Read => Json.obj("Read" -> ToolDetails.Read_JsonCodec.instance.encode(ctx, read))
        
        case bash: ToolDetails.Bash => Json.obj("Bash" -> ToolDetails.Bash_JsonCodec.instance.encode(ctx, bash))
        
        case edit: ToolDetails.Edit => Json.obj("Edit" -> ToolDetails.Edit_JsonCodec.instance.encode(ctx, edit))
        
        case grep: ToolDetails.Grep => Json.obj("Grep" -> ToolDetails.Grep_JsonCodec.instance.encode(ctx, grep))
        
        case find: ToolDetails.Find => Json.obj("Find" -> ToolDetails.Find_JsonCodec.instance.encode(ctx, find))
        
        case ls: ToolDetails.Ls => Json.obj("Ls" -> ToolDetails.Ls_JsonCodec.instance.encode(ctx, ls))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolDetails] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Read" =>
                  ToolDetails.Read_JsonCodec.instance.decode(ctx, json)
                
                case "Bash" =>
                  ToolDetails.Bash_JsonCodec.instance.decode(ctx, json)
                
                case "Edit" =>
                  ToolDetails.Edit_JsonCodec.instance.decode(ctx, json)
                
                case "Grep" =>
                  ToolDetails.Grep_JsonCodec.instance.decode(ctx, json)
                
                case "Find" =>
                  ToolDetails.Find_JsonCodec.instance.decode(ctx, json)
                
                case "Ls" =>
                  ToolDetails.Ls_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolDetails: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolDetails: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolDetails: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ToolDetails.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolDetails.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolDetails.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolDetails]] = Lazy(ToolDetails_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolDetails]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ToolDetails] = LazyInstance.value
  }
  
  
  object ToolDetails_UEBACodec extends BaboonBinCodec.BaseGenerated[ToolDetails, BaboonBinCodec[ToolDetails]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolDetails): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case read: ToolDetails.Read => writer.writeByte(0)
          ToolDetails.Read_UEBACodec.instance.encode(ctx, writer, read)
        case bash: ToolDetails.Bash => writer.writeByte(1)
          ToolDetails.Bash_UEBACodec.instance.encode(ctx, writer, bash)
        case edit: ToolDetails.Edit => writer.writeByte(2)
          ToolDetails.Edit_UEBACodec.instance.encode(ctx, writer, edit)
        case grep: ToolDetails.Grep => writer.writeByte(3)
          ToolDetails.Grep_UEBACodec.instance.encode(ctx, writer, grep)
        case find: ToolDetails.Find => writer.writeByte(4)
          ToolDetails.Find_UEBACodec.instance.encode(ctx, writer, find)
        case ls: ToolDetails.Ls => writer.writeByte(5)
          ToolDetails.Ls_UEBACodec.instance.encode(ctx, writer, ls)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolDetails] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => ToolDetails.Read_UEBACodec.instance.decode(ctx, wire)
        case 1 => ToolDetails.Bash_UEBACodec.instance.decode(ctx, wire)
        case 2 => ToolDetails.Edit_UEBACodec.instance.decode(ctx, wire)
        case 3 => ToolDetails.Grep_UEBACodec.instance.decode(ctx, wire)
        case 4 => ToolDetails.Find_UEBACodec.instance.decode(ctx, wire)
        case 5 => ToolDetails.Ls_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ToolDetails: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = ToolDetails.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolDetails.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolDetails.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolDetails]] = Lazy(ToolDetails_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ToolDetails]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ToolDetails] = LazyInstance.value
  }
}