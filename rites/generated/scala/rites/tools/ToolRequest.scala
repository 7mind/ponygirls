import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeDouble, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package rites.tools {
  sealed trait ToolRequest extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ToolRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ToolRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ToolRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ToolRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ToolRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ToolRequest.baboonMinReaderVersions
  }
  
  object ToolRequest {
    final case class Read(
      path: String,
      offset: Option[Double],
      limit: Option[Double]
    ) extends ToolRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolRequest.Read.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolRequest.Read.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolRequest.Read.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolRequest.Read.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolRequest.Read.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolRequest.Read.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolRequest.Read.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Read.baboonAdtType
    }
    
    object Read {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolRequest]#Read"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.getClass
      def codecJson: BaboonJsonCodec[ToolRequest.Read] = ToolRequest.Read_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolRequest.Read] = ToolRequest.Read_UEBACodec.instance
    }
    
    object Read_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolRequest.Read, BaboonJsonCodec[ToolRequest.Read]] {
      def encode(ctx: BaboonCodecContext, value: ToolRequest.Read): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "path" -> Json.fromString(value.path),
          "offset" -> value.offset.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
          "limit" -> value.limit.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest.Read] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              path <- getField(jsonObject, "path").flatMap(v => decodeString(v.hcursor))
              offset <- getField(jsonObject, "offset").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolRequest.Read(path,offset,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Read: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolRequest.Read.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Read.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Read.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Read.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Read.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Read]] = Lazy(ToolRequest.Read_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Read]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolRequest.Read] = LazyInstance.value
    }
    
    
    object Read_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolRequest.Read, BaboonBinCodec[ToolRequest.Read]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest.Read): Unit = {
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
                // path: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.path)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // offset: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.offset.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.offset.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // limit: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.limit.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.limit.get)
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
          BaboonBinTools.writeString(writer, value.path)
          if (value.offset.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.offset.get)
          }
          if (value.limit.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.limit.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest.Read] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolRequest.Read(
              path = _root_.ponygirls.wire.Ueba.string(wire),
              offset = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
              limit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // path: #str
        // offset: #opt[#f64]
        // limit: #opt[#f64]
        3
      }
    
      def baboonDomainVersion: String = ToolRequest.Read.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Read.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Read.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Read.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Read.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest.Read]] = Lazy(ToolRequest.Read_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest.Read]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolRequest.Read] = LazyInstance.value
    }
         
    
    final case class Bash(
      command: String,
      timeout: Option[Double]
    ) extends ToolRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolRequest.Bash.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolRequest.Bash.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolRequest.Bash.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolRequest.Bash.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolRequest.Bash.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolRequest.Bash.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolRequest.Bash.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Bash.baboonAdtType
    }
    
    object Bash {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolRequest]#Bash"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.getClass
      def codecJson: BaboonJsonCodec[ToolRequest.Bash] = ToolRequest.Bash_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolRequest.Bash] = ToolRequest.Bash_UEBACodec.instance
    }
    
    object Bash_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolRequest.Bash, BaboonJsonCodec[ToolRequest.Bash]] {
      def encode(ctx: BaboonCodecContext, value: ToolRequest.Bash): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "command" -> Json.fromString(value.command),
          "timeout" -> value.timeout.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest.Bash] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              command <- getField(jsonObject, "command").flatMap(v => decodeString(v.hcursor))
              timeout <- getField(jsonObject, "timeout").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolRequest.Bash(command,timeout)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Bash: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolRequest.Bash.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Bash.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Bash.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Bash.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Bash.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Bash]] = Lazy(ToolRequest.Bash_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Bash]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolRequest.Bash] = LazyInstance.value
    }
    
    
    object Bash_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolRequest.Bash, BaboonBinCodec[ToolRequest.Bash]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest.Bash): Unit = {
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
                // command: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.command)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // timeout: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.timeout.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.timeout.get)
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
          BaboonBinTools.writeString(writer, value.command)
          if (value.timeout.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.timeout.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest.Bash] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolRequest.Bash(
              command = _root_.ponygirls.wire.Ueba.string(wire),
              timeout = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // command: #str
        // timeout: #opt[#f64]
        2
      }
    
      def baboonDomainVersion: String = ToolRequest.Bash.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Bash.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Bash.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Bash.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Bash.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest.Bash]] = Lazy(ToolRequest.Bash_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest.Bash]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolRequest.Bash] = LazyInstance.value
    }
         
    
    final case class Edit(
      path: String,
      edits: List[Replacement]
    ) extends ToolRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolRequest.Edit.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolRequest.Edit.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolRequest.Edit.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolRequest.Edit.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolRequest.Edit.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolRequest.Edit.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolRequest.Edit.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Edit.baboonAdtType
    }
    
    object Edit {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolRequest]#Edit"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.getClass
      def codecJson: BaboonJsonCodec[ToolRequest.Edit] = ToolRequest.Edit_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolRequest.Edit] = ToolRequest.Edit_UEBACodec.instance
    }
    
    object Edit_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolRequest.Edit, BaboonJsonCodec[ToolRequest.Edit]] {
      def encode(ctx: BaboonCodecContext, value: ToolRequest.Edit): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "path" -> Json.fromString(value.path),
          "edits" -> Json.fromValues(value.edits.map(e => Replacement_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest.Edit] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              path <- getField(jsonObject, "path").flatMap(v => decodeString(v.hcursor))
              edits <- getField(jsonObject, "edits").flatMap(v => decodeList(Replacement_JsonCodec.circeDecoder)(v.hcursor))
            } yield ToolRequest.Edit(path,edits)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Edit: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolRequest.Edit.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Edit.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Edit.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Edit.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Edit.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Edit]] = Lazy(ToolRequest.Edit_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Edit]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolRequest.Edit] = LazyInstance.value
    }
    
    
    object Edit_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolRequest.Edit, BaboonBinCodec[ToolRequest.Edit]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest.Edit): Unit = {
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
                // path: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.path)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // edits: #lst[rites.tools/:#Replacement]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.edits.size)
                value.edits.foreach {
                  i =>
                    Replacement_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          BaboonBinTools.writeString(writer, value.path)
          writer.writeInt(value.edits.size)
          value.edits.foreach {
            i =>
              Replacement_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest.Edit] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolRequest.Edit(
              path = _root_.ponygirls.wire.Ueba.string(wire),
              edits = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Replacement_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // path: #str
        // edits: #lst[rites.tools/:#Replacement]
        2
      }
    
      def baboonDomainVersion: String = ToolRequest.Edit.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Edit.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Edit.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Edit.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Edit.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest.Edit]] = Lazy(ToolRequest.Edit_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest.Edit]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolRequest.Edit] = LazyInstance.value
    }
         
    
    final case class Write(
      path: String,
      content: String
    ) extends ToolRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolRequest.Write.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolRequest.Write.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolRequest.Write.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolRequest.Write.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolRequest.Write.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolRequest.Write.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolRequest.Write.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Write.baboonAdtType
    }
    
    object Write {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolRequest]#Write"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.getClass
      def codecJson: BaboonJsonCodec[ToolRequest.Write] = ToolRequest.Write_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolRequest.Write] = ToolRequest.Write_UEBACodec.instance
    }
    
    object Write_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolRequest.Write, BaboonJsonCodec[ToolRequest.Write]] {
      def encode(ctx: BaboonCodecContext, value: ToolRequest.Write): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "path" -> Json.fromString(value.path),
          "content" -> Json.fromString(value.content)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest.Write] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              path <- getField(jsonObject, "path").flatMap(v => decodeString(v.hcursor))
              content <- getField(jsonObject, "content").flatMap(v => decodeString(v.hcursor))
            } yield ToolRequest.Write(path,content)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Write: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolRequest.Write.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Write.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Write.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Write.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Write.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Write]] = Lazy(ToolRequest.Write_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Write]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolRequest.Write] = LazyInstance.value
    }
    
    
    object Write_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolRequest.Write, BaboonBinCodec[ToolRequest.Write]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest.Write): Unit = {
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
                // path: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.path)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // content: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.content)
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
          BaboonBinTools.writeString(writer, value.path)
          BaboonBinTools.writeString(writer, value.content)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest.Write] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolRequest.Write(
              path = _root_.ponygirls.wire.Ueba.string(wire),
              content = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // path: #str
        // content: #str
        2
      }
    
      def baboonDomainVersion: String = ToolRequest.Write.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Write.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Write.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Write.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Write.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest.Write]] = Lazy(ToolRequest.Write_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest.Write]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolRequest.Write] = LazyInstance.value
    }
         
    
    final case class Grep(
      pattern: String,
      path: Option[String],
      glob: Option[String],
      ignoreCase: Option[Boolean],
      literal: Option[Boolean],
      context: Option[Double],
      limit: Option[Double]
    ) extends ToolRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolRequest.Grep.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolRequest.Grep.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolRequest.Grep.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolRequest.Grep.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolRequest.Grep.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolRequest.Grep.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolRequest.Grep.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Grep.baboonAdtType
    }
    
    object Grep {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolRequest]#Grep"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.getClass
      def codecJson: BaboonJsonCodec[ToolRequest.Grep] = ToolRequest.Grep_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolRequest.Grep] = ToolRequest.Grep_UEBACodec.instance
    }
    
    object Grep_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolRequest.Grep, BaboonJsonCodec[ToolRequest.Grep]] {
      def encode(ctx: BaboonCodecContext, value: ToolRequest.Grep): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "pattern" -> Json.fromString(value.pattern),
          "path" -> value.path.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "glob" -> value.glob.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "ignoreCase" -> value.ignoreCase.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
          "literal" -> value.literal.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
          "context" -> value.context.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
          "limit" -> value.limit.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest.Grep] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              pattern <- getField(jsonObject, "pattern").flatMap(v => decodeString(v.hcursor))
              path <- getField(jsonObject, "path").flatMap(v => decodeOption(decodeString)(v.hcursor))
              glob <- getField(jsonObject, "glob").flatMap(v => decodeOption(decodeString)(v.hcursor))
              ignoreCase <- getField(jsonObject, "ignoreCase").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
              literal <- getField(jsonObject, "literal").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
              context <- getField(jsonObject, "context").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolRequest.Grep(pattern,path,glob,ignoreCase,literal,context,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Grep: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolRequest.Grep.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Grep.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Grep.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Grep.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Grep.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Grep]] = Lazy(ToolRequest.Grep_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Grep]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolRequest.Grep] = LazyInstance.value
    }
    
    
    object Grep_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolRequest.Grep, BaboonBinCodec[ToolRequest.Grep]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest.Grep): Unit = {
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
                // pattern: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.pattern)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // path: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.path.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.path.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // glob: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.glob.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.glob.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // ignoreCase: #opt[#bit]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.ignoreCase.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeBoolean(value.ignoreCase.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // literal: #opt[#bit]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.literal.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeBoolean(value.literal.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // context: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.context.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.context.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // limit: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.limit.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.limit.get)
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
          BaboonBinTools.writeString(writer, value.pattern)
          if (value.path.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.path.get)
          }
          if (value.glob.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.glob.get)
          }
          if (value.ignoreCase.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeBoolean(value.ignoreCase.get)
          }
          if (value.literal.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeBoolean(value.literal.get)
          }
          if (value.context.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.context.get)
          }
          if (value.limit.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.limit.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest.Grep] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolRequest.Grep(
              pattern = _root_.ponygirls.wire.Ueba.string(wire),
              path = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              glob = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              ignoreCase = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire))),
              literal = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire))),
              context = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
              limit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // pattern: #str
        // path: #opt[#str]
        // glob: #opt[#str]
        // ignoreCase: #opt[#bit]
        // literal: #opt[#bit]
        // context: #opt[#f64]
        // limit: #opt[#f64]
        7
      }
    
      def baboonDomainVersion: String = ToolRequest.Grep.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Grep.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Grep.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Grep.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Grep.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest.Grep]] = Lazy(ToolRequest.Grep_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest.Grep]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolRequest.Grep] = LazyInstance.value
    }
         
    
    final case class Find(
      pattern: String,
      path: Option[String],
      limit: Option[Double]
    ) extends ToolRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolRequest.Find.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolRequest.Find.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolRequest.Find.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolRequest.Find.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolRequest.Find.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolRequest.Find.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolRequest.Find.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Find.baboonAdtType
    }
    
    object Find {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolRequest]#Find"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.getClass
      def codecJson: BaboonJsonCodec[ToolRequest.Find] = ToolRequest.Find_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolRequest.Find] = ToolRequest.Find_UEBACodec.instance
    }
    
    object Find_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolRequest.Find, BaboonJsonCodec[ToolRequest.Find]] {
      def encode(ctx: BaboonCodecContext, value: ToolRequest.Find): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "pattern" -> Json.fromString(value.pattern),
          "path" -> value.path.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "limit" -> value.limit.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest.Find] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              pattern <- getField(jsonObject, "pattern").flatMap(v => decodeString(v.hcursor))
              path <- getField(jsonObject, "path").flatMap(v => decodeOption(decodeString)(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolRequest.Find(pattern,path,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Find: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolRequest.Find.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Find.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Find.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Find.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Find.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Find]] = Lazy(ToolRequest.Find_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Find]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolRequest.Find] = LazyInstance.value
    }
    
    
    object Find_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolRequest.Find, BaboonBinCodec[ToolRequest.Find]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest.Find): Unit = {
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
                // pattern: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.pattern)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // path: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.path.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.path.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.limit.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.limit.get)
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
          BaboonBinTools.writeString(writer, value.pattern)
          if (value.path.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.path.get)
          }
          if (value.limit.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.limit.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest.Find] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolRequest.Find(
              pattern = _root_.ponygirls.wire.Ueba.string(wire),
              path = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              limit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // pattern: #str
        // path: #opt[#str]
        // limit: #opt[#f64]
        3
      }
    
      def baboonDomainVersion: String = ToolRequest.Find.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Find.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Find.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Find.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Find.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest.Find]] = Lazy(ToolRequest.Find_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest.Find]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolRequest.Find] = LazyInstance.value
    }
         
    
    final case class Ls(
      path: Option[String],
      limit: Option[Double]
    ) extends ToolRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ToolRequest.Ls.baboonDomainVersion
      override def baboonDomainIdentifier: String = ToolRequest.Ls.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ToolRequest.Ls.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ToolRequest.Ls.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ToolRequest.Ls.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ToolRequest.Ls.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ToolRequest.Ls.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Ls.baboonAdtType
    }
    
    object Ls {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "rites.tools"
      def baboonTypeIdentifier: String = "rites.tools/[rites.tools/:#ToolRequest]#Ls"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "rites.tools/:#ToolRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.getClass
      def codecJson: BaboonJsonCodec[ToolRequest.Ls] = ToolRequest.Ls_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ToolRequest.Ls] = ToolRequest.Ls_UEBACodec.instance
    }
    
    object Ls_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ToolRequest.Ls, BaboonJsonCodec[ToolRequest.Ls]] {
      def encode(ctx: BaboonCodecContext, value: ToolRequest.Ls): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "path" -> value.path.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "limit" -> value.limit.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest.Ls] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              path <- getField(jsonObject, "path").flatMap(v => decodeOption(decodeString)(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            } yield ToolRequest.Ls(path,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Ls: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ToolRequest.Ls.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Ls.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Ls.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Ls.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Ls.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Ls]] = Lazy(ToolRequest.Ls_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest.Ls]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ToolRequest.Ls] = LazyInstance.value
    }
    
    
    object Ls_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ToolRequest.Ls, BaboonBinCodec[ToolRequest.Ls]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest.Ls): Unit = {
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
                // path: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.path.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.path.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #opt[#f64]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.limit.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeDouble(value.limit.get)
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
          if (value.path.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.path.get)
          }
          if (value.limit.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeDouble(value.limit.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest.Ls] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ToolRequest.Ls(
              path = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              limit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // path: #opt[#str]
        // limit: #opt[#f64]
        2
      }
    
      def baboonDomainVersion: String = ToolRequest.Ls.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ToolRequest.Ls.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ToolRequest.Ls.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ToolRequest.Ls.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ToolRequest.Ls.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest.Ls]] = Lazy(ToolRequest.Ls_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest.Ls]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ToolRequest.Ls] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#ToolRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ToolRequest] = ToolRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ToolRequest] = ToolRequest_UEBACodec.instance
  }
  
  object ToolRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ToolRequest, BaboonJsonCodec[ToolRequest]] {
    def encode(ctx: BaboonCodecContext, value: ToolRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case read: ToolRequest.Read => Json.obj("Read" -> ToolRequest.Read_JsonCodec.instance.encode(ctx, read))
        
        case bash: ToolRequest.Bash => Json.obj("Bash" -> ToolRequest.Bash_JsonCodec.instance.encode(ctx, bash))
        
        case edit: ToolRequest.Edit => Json.obj("Edit" -> ToolRequest.Edit_JsonCodec.instance.encode(ctx, edit))
        
        case write: ToolRequest.Write => Json.obj("Write" -> ToolRequest.Write_JsonCodec.instance.encode(ctx, write))
        
        case grep: ToolRequest.Grep => Json.obj("Grep" -> ToolRequest.Grep_JsonCodec.instance.encode(ctx, grep))
        
        case find: ToolRequest.Find => Json.obj("Find" -> ToolRequest.Find_JsonCodec.instance.encode(ctx, find))
        
        case ls: ToolRequest.Ls => Json.obj("Ls" -> ToolRequest.Ls_JsonCodec.instance.encode(ctx, ls))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Read" =>
                  ToolRequest.Read_JsonCodec.instance.decode(ctx, json)
                
                case "Bash" =>
                  ToolRequest.Bash_JsonCodec.instance.decode(ctx, json)
                
                case "Edit" =>
                  ToolRequest.Edit_JsonCodec.instance.decode(ctx, json)
                
                case "Write" =>
                  ToolRequest.Write_JsonCodec.instance.decode(ctx, json)
                
                case "Grep" =>
                  ToolRequest.Grep_JsonCodec.instance.decode(ctx, json)
                
                case "Find" =>
                  ToolRequest.Find_JsonCodec.instance.decode(ctx, json)
                
                case "Ls" =>
                  ToolRequest.Ls_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolRequest: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolRequest: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ToolRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ToolRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolRequest]] = Lazy(ToolRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ToolRequest] = LazyInstance.value
  }
  
  
  object ToolRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ToolRequest, BaboonBinCodec[ToolRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolRequest): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case read: ToolRequest.Read => writer.writeByte(0)
          ToolRequest.Read_UEBACodec.instance.encode(ctx, writer, read)
        case bash: ToolRequest.Bash => writer.writeByte(1)
          ToolRequest.Bash_UEBACodec.instance.encode(ctx, writer, bash)
        case edit: ToolRequest.Edit => writer.writeByte(2)
          ToolRequest.Edit_UEBACodec.instance.encode(ctx, writer, edit)
        case write: ToolRequest.Write => writer.writeByte(3)
          ToolRequest.Write_UEBACodec.instance.encode(ctx, writer, write)
        case grep: ToolRequest.Grep => writer.writeByte(4)
          ToolRequest.Grep_UEBACodec.instance.encode(ctx, writer, grep)
        case find: ToolRequest.Find => writer.writeByte(5)
          ToolRequest.Find_UEBACodec.instance.encode(ctx, writer, find)
        case ls: ToolRequest.Ls => writer.writeByte(6)
          ToolRequest.Ls_UEBACodec.instance.encode(ctx, writer, ls)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => ToolRequest.Read_UEBACodec.instance.decode(ctx, wire)
        case 1 => ToolRequest.Bash_UEBACodec.instance.decode(ctx, wire)
        case 2 => ToolRequest.Edit_UEBACodec.instance.decode(ctx, wire)
        case 3 => ToolRequest.Write_UEBACodec.instance.decode(ctx, wire)
        case 4 => ToolRequest.Grep_UEBACodec.instance.decode(ctx, wire)
        case 5 => ToolRequest.Find_UEBACodec.instance.decode(ctx, wire)
        case 6 => ToolRequest.Ls_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ToolRequest: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = ToolRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolRequest]] = Lazy(ToolRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ToolRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ToolRequest] = LazyInstance.value
  }
}