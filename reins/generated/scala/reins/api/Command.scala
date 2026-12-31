import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package reins.api {
  sealed trait Command extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Command.baboonDomainVersion
    override def baboonDomainIdentifier: String = Command.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Command.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Command.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Command.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Command.baboonMinReaderVersions
  }
  
  object Command {
    final case class ListInbox(
      pendingOnly: Boolean,
      offset: Int
    ) extends Command with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Command.ListInbox.baboonDomainVersion
      override def baboonDomainIdentifier: String = Command.ListInbox.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Command.ListInbox.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Command.ListInbox.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Command.ListInbox.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Command.ListInbox.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Command.ListInbox.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Command.ListInbox.baboonAdtType
    }
    
    object ListInbox {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Command]#ListInbox"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Command"
      def baboonAdtType: _root_.java.lang.Class[?] = Command.getClass
      def codecJson: BaboonJsonCodec[Command.ListInbox] = Command.ListInbox_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Command.ListInbox] = Command.ListInbox_UEBACodec.instance
    }
    
    object ListInbox_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Command.ListInbox, BaboonJsonCodec[Command.ListInbox]] {
      def encode(ctx: BaboonCodecContext, value: Command.ListInbox): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "pendingOnly" -> Json.fromBoolean(value.pendingOnly),
          "offset" -> Json.fromInt(value.offset)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Command.ListInbox] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              pendingOnly <- getField(jsonObject, "pendingOnly").flatMap(v => decodeBoolean(v.hcursor))
              offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Command.ListInbox(pendingOnly,offset)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ListInbox: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Command.ListInbox.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.ListInbox.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.ListInbox.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.ListInbox.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.ListInbox.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Command.ListInbox]] = Lazy(Command.ListInbox_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Command.ListInbox]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Command.ListInbox] = LazyInstance.value
    }
    
    
    object ListInbox_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Command.ListInbox, BaboonBinCodec[Command.ListInbox]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Command.ListInbox): Unit = {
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
                // pendingOnly: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.pendingOnly)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // offset: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.offset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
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
          writer.writeBoolean(value.pendingOnly)
          writer.writeInt(value.offset)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Command.ListInbox] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Command.ListInbox(
              pendingOnly = _root_.ponygirls.wire.Ueba.flag(wire),
              offset = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Command.ListInbox.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.ListInbox.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.ListInbox.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.ListInbox.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.ListInbox.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Command.ListInbox]] = Lazy(Command.ListInbox_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Command.ListInbox]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Command.ListInbox] = LazyInstance.value
    }
         
    
    final case class ReadItem(
      id: String,
      activityOffset: Int
    ) extends Command with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Command.ReadItem.baboonDomainVersion
      override def baboonDomainIdentifier: String = Command.ReadItem.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Command.ReadItem.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Command.ReadItem.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Command.ReadItem.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Command.ReadItem.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Command.ReadItem.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Command.ReadItem.baboonAdtType
    }
    
    object ReadItem {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Command]#ReadItem"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Command"
      def baboonAdtType: _root_.java.lang.Class[?] = Command.getClass
      def codecJson: BaboonJsonCodec[Command.ReadItem] = Command.ReadItem_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Command.ReadItem] = Command.ReadItem_UEBACodec.instance
    }
    
    object ReadItem_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Command.ReadItem, BaboonJsonCodec[Command.ReadItem]] {
      def encode(ctx: BaboonCodecContext, value: Command.ReadItem): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "id" -> Json.fromString(value.id),
          "activityOffset" -> Json.fromInt(value.activityOffset)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Command.ReadItem] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
              activityOffset <- getField(jsonObject, "activityOffset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Command.ReadItem(id,activityOffset)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReadItem: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Command.ReadItem.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.ReadItem.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.ReadItem.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.ReadItem.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.ReadItem.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Command.ReadItem]] = Lazy(Command.ReadItem_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Command.ReadItem]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Command.ReadItem] = LazyInstance.value
    }
    
    
    object ReadItem_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Command.ReadItem, BaboonBinCodec[Command.ReadItem]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Command.ReadItem): Unit = {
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
                // id: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.id)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // activityOffset: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.activityOffset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.id)
          writer.writeInt(value.activityOffset)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Command.ReadItem] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Command.ReadItem(
              id = _root_.ponygirls.wire.Ueba.string(wire),
              activityOffset = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // id: #str
        1
      }
    
      def baboonDomainVersion: String = Command.ReadItem.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.ReadItem.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.ReadItem.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.ReadItem.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.ReadItem.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Command.ReadItem]] = Lazy(Command.ReadItem_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Command.ReadItem]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Command.ReadItem] = LazyInstance.value
    }
         
    
    final case class UpdateItem(
      id: String,
      revision: Int,
      change: Change
    ) extends Command with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Command.UpdateItem.baboonDomainVersion
      override def baboonDomainIdentifier: String = Command.UpdateItem.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Command.UpdateItem.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Command.UpdateItem.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Command.UpdateItem.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Command.UpdateItem.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Command.UpdateItem.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Command.UpdateItem.baboonAdtType
    }
    
    object UpdateItem {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Command]#UpdateItem"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Command"
      def baboonAdtType: _root_.java.lang.Class[?] = Command.getClass
      def codecJson: BaboonJsonCodec[Command.UpdateItem] = Command.UpdateItem_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Command.UpdateItem] = Command.UpdateItem_UEBACodec.instance
    }
    
    object UpdateItem_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Command.UpdateItem, BaboonJsonCodec[Command.UpdateItem]] {
      def encode(ctx: BaboonCodecContext, value: Command.UpdateItem): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "id" -> Json.fromString(value.id),
          "revision" -> Json.fromInt(value.revision),
          "change" -> Change_JsonCodec.instance.encode(ctx, value.change)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Command.UpdateItem] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
              revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              change <- getField(jsonObject, "change").flatMap(v => Change_JsonCodec.circeDecoder(v.hcursor))
            } yield Command.UpdateItem(id,revision,change)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to UpdateItem: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Command.UpdateItem.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.UpdateItem.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.UpdateItem.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.UpdateItem.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.UpdateItem.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Command.UpdateItem]] = Lazy(Command.UpdateItem_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Command.UpdateItem]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Command.UpdateItem] = LazyInstance.value
    }
    
    
    object UpdateItem_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Command.UpdateItem, BaboonBinCodec[Command.UpdateItem]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Command.UpdateItem): Unit = {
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
                // id: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.id)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // revision: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.revision)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // change: reins.api/:#Change
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Change_UEBACodec.instance.encode(ctx, fakeWriter, value.change)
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
          BaboonBinTools.writeString(writer, value.id)
          writer.writeInt(value.revision)
          Change_UEBACodec.instance.encode(ctx, writer, value.change)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Command.UpdateItem] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Command.UpdateItem(
              id = _root_.ponygirls.wire.Ueba.string(wire),
              revision = wire.readInt(),
              change = Change_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // id: #str
        // change: reins.api/:#Change
        2
      }
    
      def baboonDomainVersion: String = Command.UpdateItem.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.UpdateItem.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.UpdateItem.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.UpdateItem.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.UpdateItem.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Command.UpdateItem]] = Lazy(Command.UpdateItem_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Command.UpdateItem]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Command.UpdateItem] = LazyInstance.value
    }
         
    
    final case class Prompt(
      text: String
    ) extends Command with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Command.Prompt.baboonDomainVersion
      override def baboonDomainIdentifier: String = Command.Prompt.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Command.Prompt.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Command.Prompt.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Command.Prompt.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Command.Prompt.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Command.Prompt.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Command.Prompt.baboonAdtType
    }
    
    object Prompt {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Command]#Prompt"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Command"
      def baboonAdtType: _root_.java.lang.Class[?] = Command.getClass
      def codecJson: BaboonJsonCodec[Command.Prompt] = Command.Prompt_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Command.Prompt] = Command.Prompt_UEBACodec.instance
    }
    
    object Prompt_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Command.Prompt, BaboonJsonCodec[Command.Prompt]] {
      def encode(ctx: BaboonCodecContext, value: Command.Prompt): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Command.Prompt] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            } yield Command.Prompt(text)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Prompt: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Command.Prompt.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.Prompt.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.Prompt.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.Prompt.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.Prompt.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Command.Prompt]] = Lazy(Command.Prompt_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Command.Prompt]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Command.Prompt] = LazyInstance.value
    }
    
    
    object Prompt_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Command.Prompt, BaboonBinCodec[Command.Prompt]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Command.Prompt): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Command.Prompt] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Command.Prompt(
              text = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        1
      }
    
      def baboonDomainVersion: String = Command.Prompt.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.Prompt.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.Prompt.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.Prompt.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.Prompt.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Command.Prompt]] = Lazy(Command.Prompt_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Command.Prompt]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Command.Prompt] = LazyInstance.value
    }
         
    
    final case class Rename(
      name: String
    ) extends Command with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Command.Rename.baboonDomainVersion
      override def baboonDomainIdentifier: String = Command.Rename.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Command.Rename.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Command.Rename.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Command.Rename.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Command.Rename.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Command.Rename.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Command.Rename.baboonAdtType
    }
    
    object Rename {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Command]#Rename"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Command"
      def baboonAdtType: _root_.java.lang.Class[?] = Command.getClass
      def codecJson: BaboonJsonCodec[Command.Rename] = Command.Rename_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Command.Rename] = Command.Rename_UEBACodec.instance
    }
    
    object Rename_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Command.Rename, BaboonJsonCodec[Command.Rename]] {
      def encode(ctx: BaboonCodecContext, value: Command.Rename): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "name" -> Json.fromString(value.name)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Command.Rename] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            } yield Command.Rename(name)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Rename: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Command.Rename.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.Rename.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.Rename.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.Rename.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.Rename.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Command.Rename]] = Lazy(Command.Rename_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Command.Rename]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Command.Rename] = LazyInstance.value
    }
    
    
    object Rename_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Command.Rename, BaboonBinCodec[Command.Rename]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Command.Rename): Unit = {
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
                // name: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.name)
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
          BaboonBinTools.writeString(writer, value.name)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Command.Rename] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Command.Rename(
              name = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // name: #str
        1
      }
    
      def baboonDomainVersion: String = Command.Rename.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Command.Rename.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Command.Rename.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Command.Rename.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Command.Rename.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Command.Rename]] = Lazy(Command.Rename_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Command.Rename]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Command.Rename] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Command"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Command] = Command_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Command] = Command_UEBACodec.instance
  }
  
  object Command_JsonCodec extends BaboonJsonCodec.BaseGenerated[Command, BaboonJsonCodec[Command]] {
    def encode(ctx: BaboonCodecContext, value: Command): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case listinbox: Command.ListInbox => Json.obj("ListInbox" -> Command.ListInbox_JsonCodec.instance.encode(ctx, listinbox))
        
        case readitem: Command.ReadItem => Json.obj("ReadItem" -> Command.ReadItem_JsonCodec.instance.encode(ctx, readitem))
        
        case updateitem: Command.UpdateItem => Json.obj("UpdateItem" -> Command.UpdateItem_JsonCodec.instance.encode(ctx, updateitem))
        
        case prompt: Command.Prompt => Json.obj("Prompt" -> Command.Prompt_JsonCodec.instance.encode(ctx, prompt))
        
        case rename: Command.Rename => Json.obj("Rename" -> Command.Rename_JsonCodec.instance.encode(ctx, rename))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Command] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "ListInbox" =>
                  Command.ListInbox_JsonCodec.instance.decode(ctx, json)
                
                case "ReadItem" =>
                  Command.ReadItem_JsonCodec.instance.decode(ctx, json)
                
                case "UpdateItem" =>
                  Command.UpdateItem_JsonCodec.instance.decode(ctx, json)
                
                case "Prompt" =>
                  Command.Prompt_JsonCodec.instance.decode(ctx, json)
                
                case "Rename" =>
                  Command.Rename_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Command: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Command: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Command: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Command.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Command.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Command.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Command]] = Lazy(Command_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Command]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Command] = LazyInstance.value
  }
  
  
  object Command_UEBACodec extends BaboonBinCodec.BaseGenerated[Command, BaboonBinCodec[Command]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Command): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case listinbox: Command.ListInbox => writer.writeByte(0)
          Command.ListInbox_UEBACodec.instance.encode(ctx, writer, listinbox)
        case readitem: Command.ReadItem => writer.writeByte(1)
          Command.ReadItem_UEBACodec.instance.encode(ctx, writer, readitem)
        case updateitem: Command.UpdateItem => writer.writeByte(2)
          Command.UpdateItem_UEBACodec.instance.encode(ctx, writer, updateitem)
        case prompt: Command.Prompt => writer.writeByte(3)
          Command.Prompt_UEBACodec.instance.encode(ctx, writer, prompt)
        case rename: Command.Rename => writer.writeByte(4)
          Command.Rename_UEBACodec.instance.encode(ctx, writer, rename)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Command] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Command.ListInbox_UEBACodec.instance.decode(ctx, wire)
        case 1 => Command.ReadItem_UEBACodec.instance.decode(ctx, wire)
        case 2 => Command.UpdateItem_UEBACodec.instance.decode(ctx, wire)
        case 3 => Command.Prompt_UEBACodec.instance.decode(ctx, wire)
        case 4 => Command.Rename_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Command: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Command.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Command.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Command.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Command]] = Lazy(Command_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Command]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Command] = LazyInstance.value
  }
}