import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package reins.api {
  sealed trait ServerFrame extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ServerFrame.baboonDomainVersion
    override def baboonDomainIdentifier: String = ServerFrame.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ServerFrame.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ServerFrame.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ServerFrame.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ServerFrame.baboonMinReaderVersions
  }
  
  object ServerFrame {
    final case class Roster(
      sessions: List[Session]
    ) extends ServerFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ServerFrame.Roster.baboonDomainVersion
      override def baboonDomainIdentifier: String = ServerFrame.Roster.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ServerFrame.Roster.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ServerFrame.Roster.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ServerFrame.Roster.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ServerFrame.Roster.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ServerFrame.Roster.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Roster.baboonAdtType
    }
    
    object Roster {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ServerFrame]#Roster"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ServerFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.getClass
      def codecJson: BaboonJsonCodec[ServerFrame.Roster] = ServerFrame.Roster_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ServerFrame.Roster] = ServerFrame.Roster_UEBACodec.instance
    }
    
    object Roster_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ServerFrame.Roster, BaboonJsonCodec[ServerFrame.Roster]] {
      def encode(ctx: BaboonCodecContext, value: ServerFrame.Roster): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessions" -> Json.fromValues(value.sessions.map(e => Session_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ServerFrame.Roster] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessions <- getField(jsonObject, "sessions").flatMap(v => decodeList(Session_JsonCodec.circeDecoder)(v.hcursor))
            } yield ServerFrame.Roster(sessions)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Roster: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ServerFrame.Roster.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Roster.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Roster.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Roster.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Roster.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Roster]] = Lazy(ServerFrame.Roster_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Roster]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ServerFrame.Roster] = LazyInstance.value
    }
    
    
    object Roster_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ServerFrame.Roster, BaboonBinCodec[ServerFrame.Roster]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ServerFrame.Roster): Unit = {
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
                // sessions: #lst[reins.api/:#Session]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.sessions.size)
                value.sessions.foreach {
                  i =>
                    Session_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          writer.writeInt(value.sessions.size)
          value.sessions.foreach {
            i =>
              Session_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ServerFrame.Roster] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ServerFrame.Roster(
              sessions = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Session_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // sessions: #lst[reins.api/:#Session]
        1
      }
    
      def baboonDomainVersion: String = ServerFrame.Roster.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Roster.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Roster.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Roster.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Roster.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ServerFrame.Roster]] = Lazy(ServerFrame.Roster_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ServerFrame.Roster]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ServerFrame.Roster] = LazyInstance.value
    }
         
    
    final case class Dispatch(
      ticket: String,
      command: Command
    ) extends ServerFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ServerFrame.Dispatch.baboonDomainVersion
      override def baboonDomainIdentifier: String = ServerFrame.Dispatch.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ServerFrame.Dispatch.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ServerFrame.Dispatch.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ServerFrame.Dispatch.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ServerFrame.Dispatch.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ServerFrame.Dispatch.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Dispatch.baboonAdtType
    }
    
    object Dispatch {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ServerFrame]#Dispatch"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ServerFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.getClass
      def codecJson: BaboonJsonCodec[ServerFrame.Dispatch] = ServerFrame.Dispatch_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ServerFrame.Dispatch] = ServerFrame.Dispatch_UEBACodec.instance
    }
    
    object Dispatch_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ServerFrame.Dispatch, BaboonJsonCodec[ServerFrame.Dispatch]] {
      def encode(ctx: BaboonCodecContext, value: ServerFrame.Dispatch): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "ticket" -> Json.fromString(value.ticket),
          "command" -> Command_JsonCodec.instance.encode(ctx, value.command)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ServerFrame.Dispatch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              ticket <- getField(jsonObject, "ticket").flatMap(v => decodeString(v.hcursor))
              command <- getField(jsonObject, "command").flatMap(v => Command_JsonCodec.circeDecoder(v.hcursor))
            } yield ServerFrame.Dispatch(ticket,command)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Dispatch: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ServerFrame.Dispatch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Dispatch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Dispatch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Dispatch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Dispatch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Dispatch]] = Lazy(ServerFrame.Dispatch_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Dispatch]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ServerFrame.Dispatch] = LazyInstance.value
    }
    
    
    object Dispatch_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ServerFrame.Dispatch, BaboonBinCodec[ServerFrame.Dispatch]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ServerFrame.Dispatch): Unit = {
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
          BaboonBinTools.writeString(writer, value.ticket)
          Command_UEBACodec.instance.encode(ctx, writer, value.command)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ServerFrame.Dispatch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ServerFrame.Dispatch(
              ticket = _root_.ponygirls.wire.Ueba.string(wire),
              command = Command_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // ticket: #str
        // command: reins.api/:#Command
        2
      }
    
      def baboonDomainVersion: String = ServerFrame.Dispatch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Dispatch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Dispatch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Dispatch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Dispatch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ServerFrame.Dispatch]] = Lazy(ServerFrame.Dispatch_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ServerFrame.Dispatch]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ServerFrame.Dispatch] = LazyInstance.value
    }
         
    
    final case class Reply(
      id: Int,
      result: Result
    ) extends ServerFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ServerFrame.Reply.baboonDomainVersion
      override def baboonDomainIdentifier: String = ServerFrame.Reply.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ServerFrame.Reply.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ServerFrame.Reply.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ServerFrame.Reply.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ServerFrame.Reply.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ServerFrame.Reply.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Reply.baboonAdtType
    }
    
    object Reply {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ServerFrame]#Reply"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ServerFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.getClass
      def codecJson: BaboonJsonCodec[ServerFrame.Reply] = ServerFrame.Reply_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ServerFrame.Reply] = ServerFrame.Reply_UEBACodec.instance
    }
    
    object Reply_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ServerFrame.Reply, BaboonJsonCodec[ServerFrame.Reply]] {
      def encode(ctx: BaboonCodecContext, value: ServerFrame.Reply): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "id" -> Json.fromInt(value.id),
          "result" -> Result_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ServerFrame.Reply] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              id <- getField(jsonObject, "id").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              result <- getField(jsonObject, "result").flatMap(v => Result_JsonCodec.circeDecoder(v.hcursor))
            } yield ServerFrame.Reply(id,result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Reply: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ServerFrame.Reply.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Reply.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Reply.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Reply.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Reply.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Reply]] = Lazy(ServerFrame.Reply_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Reply]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ServerFrame.Reply] = LazyInstance.value
    }
    
    
    object Reply_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ServerFrame.Reply, BaboonBinCodec[ServerFrame.Reply]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ServerFrame.Reply): Unit = {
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
          writer.writeInt(value.id)
          Result_UEBACodec.instance.encode(ctx, writer, value.result)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ServerFrame.Reply] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ServerFrame.Reply(
              id = wire.readInt(),
              result = Result_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // result: reins.api/:#Result
        1
      }
    
      def baboonDomainVersion: String = ServerFrame.Reply.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Reply.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Reply.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Reply.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Reply.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ServerFrame.Reply]] = Lazy(ServerFrame.Reply_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ServerFrame.Reply]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ServerFrame.Reply] = LazyInstance.value
    }
         
    
    final case class Transcript(
      route: String,
      reset: Boolean,
      entries: List[Entry]
    ) extends ServerFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ServerFrame.Transcript.baboonDomainVersion
      override def baboonDomainIdentifier: String = ServerFrame.Transcript.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ServerFrame.Transcript.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ServerFrame.Transcript.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ServerFrame.Transcript.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ServerFrame.Transcript.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ServerFrame.Transcript.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Transcript.baboonAdtType
    }
    
    object Transcript {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ServerFrame]#Transcript"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ServerFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.getClass
      def codecJson: BaboonJsonCodec[ServerFrame.Transcript] = ServerFrame.Transcript_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ServerFrame.Transcript] = ServerFrame.Transcript_UEBACodec.instance
    }
    
    object Transcript_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ServerFrame.Transcript, BaboonJsonCodec[ServerFrame.Transcript]] {
      def encode(ctx: BaboonCodecContext, value: ServerFrame.Transcript): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "route" -> Json.fromString(value.route),
          "reset" -> Json.fromBoolean(value.reset),
          "entries" -> Json.fromValues(value.entries.map(e => Entry_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ServerFrame.Transcript] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              route <- getField(jsonObject, "route").flatMap(v => decodeString(v.hcursor))
              reset <- getField(jsonObject, "reset").flatMap(v => decodeBoolean(v.hcursor))
              entries <- getField(jsonObject, "entries").flatMap(v => decodeList(Entry_JsonCodec.circeDecoder)(v.hcursor))
            } yield ServerFrame.Transcript(route,reset,entries)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Transcript: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ServerFrame.Transcript.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Transcript.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Transcript.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Transcript.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Transcript.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Transcript]] = Lazy(ServerFrame.Transcript_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ServerFrame.Transcript]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ServerFrame.Transcript] = LazyInstance.value
    }
    
    
    object Transcript_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ServerFrame.Transcript, BaboonBinCodec[ServerFrame.Transcript]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ServerFrame.Transcript): Unit = {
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
                // route: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.route)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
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
          BaboonBinTools.writeString(writer, value.route)
          writer.writeBoolean(value.reset)
          writer.writeInt(value.entries.size)
          value.entries.foreach {
            i =>
              Entry_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ServerFrame.Transcript] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ServerFrame.Transcript(
              route = _root_.ponygirls.wire.Ueba.string(wire),
              reset = _root_.ponygirls.wire.Ueba.flag(wire),
              entries = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Entry_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // route: #str
        // entries: #lst[reins.api/:#Entry]
        2
      }
    
      def baboonDomainVersion: String = ServerFrame.Transcript.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ServerFrame.Transcript.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ServerFrame.Transcript.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ServerFrame.Transcript.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ServerFrame.Transcript.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ServerFrame.Transcript]] = Lazy(ServerFrame.Transcript_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ServerFrame.Transcript]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ServerFrame.Transcript] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#ServerFrame"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ServerFrame] = ServerFrame_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ServerFrame] = ServerFrame_UEBACodec.instance
  }
  
  object ServerFrame_JsonCodec extends BaboonJsonCodec.BaseGenerated[ServerFrame, BaboonJsonCodec[ServerFrame]] {
    def encode(ctx: BaboonCodecContext, value: ServerFrame): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case roster: ServerFrame.Roster => Json.obj("Roster" -> ServerFrame.Roster_JsonCodec.instance.encode(ctx, roster))
        
        case dispatch: ServerFrame.Dispatch => Json.obj("Dispatch" -> ServerFrame.Dispatch_JsonCodec.instance.encode(ctx, dispatch))
        
        case reply: ServerFrame.Reply => Json.obj("Reply" -> ServerFrame.Reply_JsonCodec.instance.encode(ctx, reply))
        
        case transcript: ServerFrame.Transcript => Json.obj("Transcript" -> ServerFrame.Transcript_JsonCodec.instance.encode(ctx, transcript))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ServerFrame] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Roster" =>
                  ServerFrame.Roster_JsonCodec.instance.decode(ctx, json)
                
                case "Dispatch" =>
                  ServerFrame.Dispatch_JsonCodec.instance.decode(ctx, json)
                
                case "Reply" =>
                  ServerFrame.Reply_JsonCodec.instance.decode(ctx, json)
                
                case "Transcript" =>
                  ServerFrame.Transcript_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ServerFrame: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ServerFrame: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ServerFrame: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ServerFrame.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ServerFrame.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ServerFrame.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ServerFrame]] = Lazy(ServerFrame_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ServerFrame]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ServerFrame] = LazyInstance.value
  }
  
  
  object ServerFrame_UEBACodec extends BaboonBinCodec.BaseGenerated[ServerFrame, BaboonBinCodec[ServerFrame]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ServerFrame): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case roster: ServerFrame.Roster => writer.writeByte(0)
          ServerFrame.Roster_UEBACodec.instance.encode(ctx, writer, roster)
        case dispatch: ServerFrame.Dispatch => writer.writeByte(1)
          ServerFrame.Dispatch_UEBACodec.instance.encode(ctx, writer, dispatch)
        case reply: ServerFrame.Reply => writer.writeByte(2)
          ServerFrame.Reply_UEBACodec.instance.encode(ctx, writer, reply)
        case transcript: ServerFrame.Transcript => writer.writeByte(3)
          ServerFrame.Transcript_UEBACodec.instance.encode(ctx, writer, transcript)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ServerFrame] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => ServerFrame.Roster_UEBACodec.instance.decode(ctx, wire)
        case 1 => ServerFrame.Dispatch_UEBACodec.instance.decode(ctx, wire)
        case 2 => ServerFrame.Reply_UEBACodec.instance.decode(ctx, wire)
        case 3 => ServerFrame.Transcript_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ServerFrame: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = ServerFrame.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ServerFrame.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ServerFrame.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ServerFrame]] = Lazy(ServerFrame_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ServerFrame]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ServerFrame] = LazyInstance.value
  }
}