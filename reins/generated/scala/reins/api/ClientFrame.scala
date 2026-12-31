import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package reins.api {
  sealed trait ClientFrame extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ClientFrame.baboonDomainVersion
    override def baboonDomainIdentifier: String = ClientFrame.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ClientFrame.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ClientFrame.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ClientFrame.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ClientFrame.baboonMinReaderVersions
  }
  
  object ClientFrame {
    final case class Publish(
      presence: Presence
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Publish.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Publish.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Publish.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Publish.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Publish.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Publish.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Publish.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Publish.baboonAdtType
    }
    
    object Publish {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Publish"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Publish] = ClientFrame.Publish_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ClientFrame.Publish] = ClientFrame.Publish_UEBACodec.instance
    }
    
    object Publish_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Publish, BaboonJsonCodec[ClientFrame.Publish]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Publish): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "presence" -> Presence_JsonCodec.instance.encode(ctx, value.presence)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Publish] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              presence <- getField(jsonObject, "presence").flatMap(v => Presence_JsonCodec.circeDecoder(v.hcursor))
            } yield ClientFrame.Publish(presence)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Publish: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Publish.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Publish.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Publish.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Publish.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Publish.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Publish]] = Lazy(ClientFrame.Publish_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Publish]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Publish] = LazyInstance.value
    }
    
    
    object Publish_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ClientFrame.Publish, BaboonBinCodec[ClientFrame.Publish]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ClientFrame.Publish): Unit = {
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
                // presence: reins.api/:#Presence
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Presence_UEBACodec.instance.encode(ctx, fakeWriter, value.presence)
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
          Presence_UEBACodec.instance.encode(ctx, writer, value.presence)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ClientFrame.Publish] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ClientFrame.Publish(
              presence = Presence_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // presence: reins.api/:#Presence
        1
      }
    
      def baboonDomainVersion: String = ClientFrame.Publish.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Publish.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Publish.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Publish.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Publish.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ClientFrame.Publish]] = Lazy(ClientFrame.Publish_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ClientFrame.Publish]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ClientFrame.Publish] = LazyInstance.value
    }
         
    
    final case class Finish(
      ticket: String,
      result: Result
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Finish.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Finish.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Finish.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Finish.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Finish.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Finish.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Finish.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Finish.baboonAdtType
    }
    
    object Finish {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Finish"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Finish] = ClientFrame.Finish_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ClientFrame.Finish] = ClientFrame.Finish_UEBACodec.instance
    }
    
    object Finish_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Finish, BaboonJsonCodec[ClientFrame.Finish]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Finish): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "ticket" -> Json.fromString(value.ticket),
          "result" -> Result_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Finish] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              ticket <- getField(jsonObject, "ticket").flatMap(v => decodeString(v.hcursor))
              result <- getField(jsonObject, "result").flatMap(v => Result_JsonCodec.circeDecoder(v.hcursor))
            } yield ClientFrame.Finish(ticket,result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Finish: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Finish.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Finish.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Finish.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Finish.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Finish.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Finish]] = Lazy(ClientFrame.Finish_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Finish]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Finish] = LazyInstance.value
    }
    
    
    object Finish_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ClientFrame.Finish, BaboonBinCodec[ClientFrame.Finish]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ClientFrame.Finish): Unit = {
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
                // ticket: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.ticket)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // result: reins.api/:#Result
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Result_UEBACodec.instance.encode(ctx, fakeWriter, value.result)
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
          BaboonBinTools.writeString(writer, value.ticket)
          Result_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ClientFrame.Finish] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ClientFrame.Finish(
              ticket = _root_.ponygirls.wire.Ueba.string(wire),
              result = Result_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // ticket: #str
        // result: reins.api/:#Result
        2
      }
    
      def baboonDomainVersion: String = ClientFrame.Finish.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Finish.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Finish.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Finish.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Finish.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ClientFrame.Finish]] = Lazy(ClientFrame.Finish_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ClientFrame.Finish]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ClientFrame.Finish] = LazyInstance.value
    }
         
    
    final case class Call(
      id: Int,
      target: Target,
      command: Command
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Call.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Call.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Call.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Call.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Call.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Call.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Call.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Call.baboonAdtType
    }
    
    object Call {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Call"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Call] = ClientFrame.Call_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ClientFrame.Call] = ClientFrame.Call_UEBACodec.instance
    }
    
    object Call_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Call, BaboonJsonCodec[ClientFrame.Call]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Call): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "id" -> Json.fromInt(value.id),
          "target" -> Target_JsonCodec.instance.encode(ctx, value.target),
          "command" -> Command_JsonCodec.instance.encode(ctx, value.command)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Call] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              id <- getField(jsonObject, "id").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              target <- getField(jsonObject, "target").flatMap(v => Target_JsonCodec.circeDecoder(v.hcursor))
              command <- getField(jsonObject, "command").flatMap(v => Command_JsonCodec.circeDecoder(v.hcursor))
            } yield ClientFrame.Call(id,target,command)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Call: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Call.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Call.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Call.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Call.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Call.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Call]] = Lazy(ClientFrame.Call_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Call]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Call] = LazyInstance.value
    }
    
    
    object Call_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ClientFrame.Call, BaboonBinCodec[ClientFrame.Call]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ClientFrame.Call): Unit = {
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
                // id: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.id)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // target: reins.api/:#Target
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Target_UEBACodec.instance.encode(ctx, fakeWriter, value.target)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // command: reins.api/:#Command
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Command_UEBACodec.instance.encode(ctx, fakeWriter, value.command)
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
          writer.writeInt(value.id)
          Target_UEBACodec.instance.encode(ctx, writer, value.target)
          Command_UEBACodec.instance.encode(ctx, writer, value.command)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ClientFrame.Call] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ClientFrame.Call(
              id = wire.readInt(),
              target = Target_UEBACodec.instance.decode(ctx, wire).toTry.get,
              command = Command_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // target: reins.api/:#Target
        // command: reins.api/:#Command
        2
      }
    
      def baboonDomainVersion: String = ClientFrame.Call.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Call.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Call.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Call.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Call.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ClientFrame.Call]] = Lazy(ClientFrame.Call_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ClientFrame.Call]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ClientFrame.Call] = LazyInstance.value
    }
         
    
    final case class Transcript(
      reset: Boolean,
      entries: List[Entry]
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Transcript.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Transcript.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Transcript.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Transcript.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Transcript.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Transcript.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Transcript.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Transcript.baboonAdtType
    }
    
    object Transcript {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Transcript"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Transcript] = ClientFrame.Transcript_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ClientFrame.Transcript] = ClientFrame.Transcript_UEBACodec.instance
    }
    
    object Transcript_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Transcript, BaboonJsonCodec[ClientFrame.Transcript]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Transcript): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "reset" -> Json.fromBoolean(value.reset),
          "entries" -> Json.fromValues(value.entries.map(e => Entry_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Transcript] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              reset <- getField(jsonObject, "reset").flatMap(v => decodeBoolean(v.hcursor))
              entries <- getField(jsonObject, "entries").flatMap(v => decodeList(Entry_JsonCodec.circeDecoder)(v.hcursor))
            } yield ClientFrame.Transcript(reset,entries)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Transcript: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Transcript.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Transcript.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Transcript.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Transcript.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Transcript.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Transcript]] = Lazy(ClientFrame.Transcript_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Transcript]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Transcript] = LazyInstance.value
    }
    
    
    object Transcript_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ClientFrame.Transcript, BaboonBinCodec[ClientFrame.Transcript]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ClientFrame.Transcript): Unit = {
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
                // reset: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.reset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // entries: #lst[reins.api/:#Entry]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.entries.size)
                value.entries.foreach {
                  i =>
                    Entry_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          writer.writeBoolean(value.reset)
          writer.writeInt(value.entries.size)
          value.entries.foreach {
            i =>
              Entry_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ClientFrame.Transcript] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ClientFrame.Transcript(
              reset = _root_.ponygirls.wire.Ueba.flag(wire),
              entries = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Entry_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // entries: #lst[reins.api/:#Entry]
        1
      }
    
      def baboonDomainVersion: String = ClientFrame.Transcript.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Transcript.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Transcript.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Transcript.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Transcript.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ClientFrame.Transcript]] = Lazy(ClientFrame.Transcript_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ClientFrame.Transcript]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ClientFrame.Transcript] = LazyInstance.value
    }
         
    
    final case class Watch(
      route: Option[String]
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Watch.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Watch.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Watch.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Watch.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Watch.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Watch.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Watch.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Watch.baboonAdtType
    }
    
    object Watch {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Watch"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Watch] = ClientFrame.Watch_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ClientFrame.Watch] = ClientFrame.Watch_UEBACodec.instance
    }
    
    object Watch_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Watch, BaboonJsonCodec[ClientFrame.Watch]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Watch): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "route" -> value.route.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Watch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              route <- getField(jsonObject, "route").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield ClientFrame.Watch(route)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Watch: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Watch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Watch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Watch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Watch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Watch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Watch]] = Lazy(ClientFrame.Watch_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Watch]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Watch] = LazyInstance.value
    }
    
    
    object Watch_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ClientFrame.Watch, BaboonBinCodec[ClientFrame.Watch]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ClientFrame.Watch): Unit = {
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
                // route: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.route.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.route.get)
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
          if (value.route.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.route.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ClientFrame.Watch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ClientFrame.Watch(
              route = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // route: #opt[#str]
        1
      }
    
      def baboonDomainVersion: String = ClientFrame.Watch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Watch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Watch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Watch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Watch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ClientFrame.Watch]] = Lazy(ClientFrame.Watch_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ClientFrame.Watch]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ClientFrame.Watch] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#ClientFrame"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ClientFrame] = ClientFrame_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ClientFrame] = ClientFrame_UEBACodec.instance
  }
  
  object ClientFrame_JsonCodec extends BaboonJsonCodec.BaseGenerated[ClientFrame, BaboonJsonCodec[ClientFrame]] {
    def encode(ctx: BaboonCodecContext, value: ClientFrame): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case publish: ClientFrame.Publish => Json.obj("Publish" -> ClientFrame.Publish_JsonCodec.instance.encode(ctx, publish))
        
        case finish: ClientFrame.Finish => Json.obj("Finish" -> ClientFrame.Finish_JsonCodec.instance.encode(ctx, finish))
        
        case call: ClientFrame.Call => Json.obj("Call" -> ClientFrame.Call_JsonCodec.instance.encode(ctx, call))
        
        case transcript: ClientFrame.Transcript => Json.obj("Transcript" -> ClientFrame.Transcript_JsonCodec.instance.encode(ctx, transcript))
        
        case watch: ClientFrame.Watch => Json.obj("Watch" -> ClientFrame.Watch_JsonCodec.instance.encode(ctx, watch))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Publish" =>
                  ClientFrame.Publish_JsonCodec.instance.decode(ctx, json)
                
                case "Finish" =>
                  ClientFrame.Finish_JsonCodec.instance.decode(ctx, json)
                
                case "Call" =>
                  ClientFrame.Call_JsonCodec.instance.decode(ctx, json)
                
                case "Transcript" =>
                  ClientFrame.Transcript_JsonCodec.instance.decode(ctx, json)
                
                case "Watch" =>
                  ClientFrame.Watch_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ClientFrame: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ClientFrame: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ClientFrame: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ClientFrame.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ClientFrame.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ClientFrame.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame]] = Lazy(ClientFrame_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ClientFrame] = LazyInstance.value
  }
  
  
  object ClientFrame_UEBACodec extends BaboonBinCodec.BaseGenerated[ClientFrame, BaboonBinCodec[ClientFrame]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ClientFrame): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case publish: ClientFrame.Publish => writer.writeByte(0)
          ClientFrame.Publish_UEBACodec.instance.encode(ctx, writer, publish)
        case finish: ClientFrame.Finish => writer.writeByte(1)
          ClientFrame.Finish_UEBACodec.instance.encode(ctx, writer, finish)
        case call: ClientFrame.Call => writer.writeByte(2)
          ClientFrame.Call_UEBACodec.instance.encode(ctx, writer, call)
        case transcript: ClientFrame.Transcript => writer.writeByte(3)
          ClientFrame.Transcript_UEBACodec.instance.encode(ctx, writer, transcript)
        case watch: ClientFrame.Watch => writer.writeByte(4)
          ClientFrame.Watch_UEBACodec.instance.encode(ctx, writer, watch)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ClientFrame] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => ClientFrame.Publish_UEBACodec.instance.decode(ctx, wire)
        case 1 => ClientFrame.Finish_UEBACodec.instance.decode(ctx, wire)
        case 2 => ClientFrame.Call_UEBACodec.instance.decode(ctx, wire)
        case 3 => ClientFrame.Transcript_UEBACodec.instance.decode(ctx, wire)
        case 4 => ClientFrame.Watch_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ClientFrame: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = ClientFrame.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ClientFrame.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ClientFrame.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ClientFrame]] = Lazy(ClientFrame_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ClientFrame]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ClientFrame] = LazyInstance.value
  }
}