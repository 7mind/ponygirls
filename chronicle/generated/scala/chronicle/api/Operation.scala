import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

import java.util.UUID

package chronicle.api {
  sealed trait Operation extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Operation.baboonDomainVersion
    override def baboonDomainIdentifier: String = Operation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Operation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Operation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Operation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Operation.baboonMinReaderVersions
  }
  
  object Operation {
    final case class Hello(
      versions: List[String]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Hello.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Hello.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Hello.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Hello.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Hello.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Hello.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Hello.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Hello.baboonAdtType
    }
    
    object Hello {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Hello"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Hello] = Operation.Hello_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Hello] = Operation.Hello_UEBACodec.instance
    }
    
    object Hello_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Hello, BaboonJsonCodec[Operation.Hello]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Hello): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "versions" -> Json.fromValues(value.versions.map(e => Json.fromString(e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Hello] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              versions <- getField(jsonObject, "versions").flatMap(v => decodeList(decodeString)(v.hcursor))
            } yield Operation.Hello(versions)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Hello: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Hello.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Hello.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Hello.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Hello.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Hello.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Hello]] = Lazy(Operation.Hello_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Hello]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Hello] = LazyInstance.value
    }
    
    
    object Hello_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Hello, BaboonBinCodec[Operation.Hello]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Hello): Unit = {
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
                // versions: #lst[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.versions.size)
                value.versions.foreach {
                  i =>
                    BaboonBinTools.writeString(fakeWriter, i)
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
          writer.writeInt(value.versions.size)
          value.versions.foreach {
            i =>
              BaboonBinTools.writeString(writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Hello] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Hello(
              versions = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // versions: #lst[#str]
        1
      }
    
      def baboonDomainVersion: String = Operation.Hello.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Hello.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Hello.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Hello.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Hello.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Hello]] = Lazy(Operation.Hello_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Hello]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Hello] = LazyInstance.value
    }
         
    
    final case class Ping(
      nonce: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Ping.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Ping.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Ping.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Ping.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Ping.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Ping.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Ping.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Ping.baboonAdtType
    }
    
    object Ping {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Ping"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Ping] = Operation.Ping_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Ping] = Operation.Ping_UEBACodec.instance
    }
    
    object Ping_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Ping, BaboonJsonCodec[Operation.Ping]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Ping): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "nonce" -> Json.fromString(value.nonce)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Ping] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              nonce <- getField(jsonObject, "nonce").flatMap(v => decodeString(v.hcursor))
            } yield Operation.Ping(nonce)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Ping: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Ping.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Ping.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Ping.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Ping.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Ping.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Ping]] = Lazy(Operation.Ping_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Ping]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Ping] = LazyInstance.value
    }
    
    
    object Ping_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Ping, BaboonBinCodec[Operation.Ping]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Ping): Unit = {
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
                // nonce: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.nonce)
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
          BaboonBinTools.writeString(writer, value.nonce)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Ping] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Ping(
              nonce = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // nonce: #str
        1
      }
    
      def baboonDomainVersion: String = Operation.Ping.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Ping.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Ping.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Ping.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Ping.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Ping]] = Lazy(Operation.Ping_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Ping]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Ping] = LazyInstance.value
    }
         
    
    final case class Pong(
      nonce: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Pong.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Pong.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Pong.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Pong.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Pong.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Pong.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Pong.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Pong.baboonAdtType
    }
    
    object Pong {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Pong"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Pong] = Operation.Pong_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Pong] = Operation.Pong_UEBACodec.instance
    }
    
    object Pong_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Pong, BaboonJsonCodec[Operation.Pong]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Pong): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "nonce" -> Json.fromString(value.nonce)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Pong] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              nonce <- getField(jsonObject, "nonce").flatMap(v => decodeString(v.hcursor))
            } yield Operation.Pong(nonce)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Pong: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Pong.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Pong.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Pong.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Pong.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Pong.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Pong]] = Lazy(Operation.Pong_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Pong]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Pong] = LazyInstance.value
    }
    
    
    object Pong_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Pong, BaboonBinCodec[Operation.Pong]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Pong): Unit = {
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
                // nonce: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.nonce)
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
          BaboonBinTools.writeString(writer, value.nonce)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Pong] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Pong(
              nonce = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // nonce: #str
        1
      }
    
      def baboonDomainVersion: String = Operation.Pong.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Pong.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Pong.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Pong.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Pong.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Pong]] = Lazy(Operation.Pong_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Pong]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Pong] = LazyInstance.value
    }
         
    
    final case class Whoami(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Whoami.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Whoami.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Whoami.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Whoami.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Whoami.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Whoami.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Whoami.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Whoami.baboonAdtType
    }
    
    object Whoami {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Whoami"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Whoami] = Operation.Whoami_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Whoami] = Operation.Whoami_UEBACodec.instance
    }
    
    object Whoami_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Whoami, BaboonJsonCodec[Operation.Whoami]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Whoami): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Whoami] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.Whoami())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Whoami: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Whoami.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Whoami.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Whoami.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Whoami.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Whoami.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Whoami]] = Lazy(Operation.Whoami_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Whoami]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Whoami] = LazyInstance.value
    }
    
    
    object Whoami_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Whoami, BaboonBinCodec[Operation.Whoami]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Whoami): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Whoami] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Whoami(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.Whoami.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Whoami.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Whoami.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Whoami.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Whoami.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Whoami]] = Lazy(Operation.Whoami_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Whoami]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Whoami] = LazyInstance.value
    }
         
    
    final case class Search(
      query: SearchQuery
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Search.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Search.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Search.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Search.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Search.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Search.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Search.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Search.baboonAdtType
    }
    
    object Search {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Search"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Search] = Operation.Search_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Search] = Operation.Search_UEBACodec.instance
    }
    
    object Search_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Search, BaboonJsonCodec[Operation.Search]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Search): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> SearchQuery_JsonCodec.instance.encode(ctx, value.query)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Search] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => SearchQuery_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.Search(query)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Search: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Search.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Search.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Search.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Search.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Search.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Search]] = Lazy(Operation.Search_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Search]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Search] = LazyInstance.value
    }
    
    
    object Search_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Search, BaboonBinCodec[Operation.Search]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Search): Unit = {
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
                // query: chronicle.api/:#SearchQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SearchQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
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
          SearchQuery_UEBACodec.instance.encode(ctx, writer, value.query)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Search] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Search(
              query = SearchQuery_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#SearchQuery
        1
      }
    
      def baboonDomainVersion: String = Operation.Search.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Search.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Search.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Search.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Search.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Search]] = Lazy(Operation.Search_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Search]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Search] = LazyInstance.value
    }
         
    
    final case class GetSession(
      sessionId: UUID,
      view: Option[ContentView]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.GetSession.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.GetSession.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.GetSession.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.GetSession.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.GetSession.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.GetSession.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.GetSession.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetSession.baboonAdtType
    }
    
    object GetSession {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#GetSession"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.GetSession] = Operation.GetSession_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.GetSession] = Operation.GetSession_UEBACodec.instance
    }
    
    object GetSession_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.GetSession, BaboonJsonCodec[Operation.GetSession]] {
      def encode(ctx: BaboonCodecContext, value: Operation.GetSession): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "view" -> value.view.map(v => ContentView_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.GetSession] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => decodeOption(ContentView_JsonCodec.circeDecoder)(v.hcursor))
            } yield Operation.GetSession(sessionId,view)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetSession: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.GetSession.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetSession.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetSession.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetSession.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetSession.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.GetSession]] = Lazy(Operation.GetSession_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.GetSession]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.GetSession] = LazyInstance.value
    }
    
    
    object GetSession_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.GetSession, BaboonBinCodec[Operation.GetSession]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.GetSession): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // view: #opt[chronicle.api/:#ContentView]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.view.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view.get)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          if (value.view.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            ContentView_UEBACodec.instance.encode(ctx, writer, value.view.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.GetSession] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.GetSession(
              sessionId = BaboonBinTools.readUid(wire),
              view = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: #opt[chronicle.api/:#ContentView]
        1
      }
    
      def baboonDomainVersion: String = Operation.GetSession.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetSession.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetSession.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetSession.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetSession.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.GetSession]] = Lazy(Operation.GetSession_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.GetSession]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.GetSession] = LazyInstance.value
    }
         
    
    final case class GetChunks(
      sessionId: UUID,
      offset: Int,
      limit: Int,
      view: Option[ContentView]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.GetChunks.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.GetChunks.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.GetChunks.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.GetChunks.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.GetChunks.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.GetChunks.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.GetChunks.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetChunks.baboonAdtType
    }
    
    object GetChunks {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#GetChunks"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.GetChunks] = Operation.GetChunks_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.GetChunks] = Operation.GetChunks_UEBACodec.instance
    }
    
    object GetChunks_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.GetChunks, BaboonJsonCodec[Operation.GetChunks]] {
      def encode(ctx: BaboonCodecContext, value: Operation.GetChunks): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "offset" -> Json.fromInt(value.offset),
          "limit" -> Json.fromInt(value.limit),
          "view" -> value.view.map(v => ContentView_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.GetChunks] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => decodeOption(ContentView_JsonCodec.circeDecoder)(v.hcursor))
            } yield Operation.GetChunks(sessionId,offset,limit,view)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetChunks: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.GetChunks.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetChunks.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetChunks.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetChunks.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetChunks.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.GetChunks]] = Lazy(Operation.GetChunks_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.GetChunks]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.GetChunks] = LazyInstance.value
    }
    
    
    object GetChunks_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.GetChunks, BaboonBinCodec[Operation.GetChunks]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.GetChunks): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // offset: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.offset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // view: #opt[chronicle.api/:#ContentView]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.view.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view.get)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          writer.writeInt(value.offset)
          writer.writeInt(value.limit)
          if (value.view.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            ContentView_UEBACodec.instance.encode(ctx, writer, value.view.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.GetChunks] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.GetChunks(
              sessionId = BaboonBinTools.readUid(wire),
              offset = wire.readInt(),
              limit = wire.readInt(),
              view = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: #opt[chronicle.api/:#ContentView]
        1
      }
    
      def baboonDomainVersion: String = Operation.GetChunks.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetChunks.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetChunks.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetChunks.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetChunks.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.GetChunks]] = Lazy(Operation.GetChunks_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.GetChunks]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.GetChunks] = LazyInstance.value
    }
         
    
    final case class GetMessages(
      sessionId: UUID,
      offset: Int,
      limit: Int,
      view: Option[ContentView]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.GetMessages.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.GetMessages.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.GetMessages.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.GetMessages.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.GetMessages.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.GetMessages.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.GetMessages.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetMessages.baboonAdtType
    }
    
    object GetMessages {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#GetMessages"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.GetMessages] = Operation.GetMessages_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.GetMessages] = Operation.GetMessages_UEBACodec.instance
    }
    
    object GetMessages_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.GetMessages, BaboonJsonCodec[Operation.GetMessages]] {
      def encode(ctx: BaboonCodecContext, value: Operation.GetMessages): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "offset" -> Json.fromInt(value.offset),
          "limit" -> Json.fromInt(value.limit),
          "view" -> value.view.map(v => ContentView_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.GetMessages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => decodeOption(ContentView_JsonCodec.circeDecoder)(v.hcursor))
            } yield Operation.GetMessages(sessionId,offset,limit,view)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetMessages: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.GetMessages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetMessages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetMessages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetMessages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetMessages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.GetMessages]] = Lazy(Operation.GetMessages_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.GetMessages]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.GetMessages] = LazyInstance.value
    }
    
    
    object GetMessages_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.GetMessages, BaboonBinCodec[Operation.GetMessages]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.GetMessages): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // offset: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.offset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // view: #opt[chronicle.api/:#ContentView]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.view.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view.get)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          writer.writeInt(value.offset)
          writer.writeInt(value.limit)
          if (value.view.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            ContentView_UEBACodec.instance.encode(ctx, writer, value.view.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.GetMessages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.GetMessages(
              sessionId = BaboonBinTools.readUid(wire),
              offset = wire.readInt(),
              limit = wire.readInt(),
              view = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: #opt[chronicle.api/:#ContentView]
        1
      }
    
      def baboonDomainVersion: String = Operation.GetMessages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetMessages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetMessages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetMessages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetMessages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.GetMessages]] = Lazy(Operation.GetMessages_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.GetMessages]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.GetMessages] = LazyInstance.value
    }
         
    
    final case class SearchSessionMessages(
      sessionId: UUID,
      view: ContentView,
      literal: String,
      cursor: Option[String],
      limit: Int
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.SearchSessionMessages.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.SearchSessionMessages.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.SearchSessionMessages.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.SearchSessionMessages.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.SearchSessionMessages.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.SearchSessionMessages.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.SearchSessionMessages.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.SearchSessionMessages.baboonAdtType
    }
    
    object SearchSessionMessages {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#SearchSessionMessages"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.SearchSessionMessages] = Operation.SearchSessionMessages_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.SearchSessionMessages] = Operation.SearchSessionMessages_UEBACodec.instance
    }
    
    object SearchSessionMessages_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.SearchSessionMessages, BaboonJsonCodec[Operation.SearchSessionMessages]] {
      def encode(ctx: BaboonCodecContext, value: Operation.SearchSessionMessages): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
          "literal" -> Json.fromString(value.literal),
          "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "limit" -> Json.fromInt(value.limit)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.SearchSessionMessages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
              literal <- getField(jsonObject, "literal").flatMap(v => decodeString(v.hcursor))
              cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Operation.SearchSessionMessages(sessionId,view,literal,cursor,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchSessionMessages: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.SearchSessionMessages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.SearchSessionMessages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.SearchSessionMessages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.SearchSessionMessages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.SearchSessionMessages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.SearchSessionMessages]] = Lazy(Operation.SearchSessionMessages_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.SearchSessionMessages]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.SearchSessionMessages] = LazyInstance.value
    }
    
    
    object SearchSessionMessages_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.SearchSessionMessages, BaboonBinCodec[Operation.SearchSessionMessages]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.SearchSessionMessages): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // view: chronicle.api/:#ContentView
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // literal: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.literal)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // cursor: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.cursor.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.cursor.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
          BaboonBinTools.writeString(writer, value.literal)
          if (value.cursor.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.cursor.get)
          }
          writer.writeInt(value.limit)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.SearchSessionMessages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.SearchSessionMessages(
              sessionId = BaboonBinTools.readUid(wire),
              view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
              literal = _root_.ponygirls.wire.Ueba.string(wire),
              cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              limit = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: chronicle.api/:#ContentView
        // literal: #str
        // cursor: #opt[#str]
        3
      }
    
      def baboonDomainVersion: String = Operation.SearchSessionMessages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.SearchSessionMessages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.SearchSessionMessages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.SearchSessionMessages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.SearchSessionMessages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.SearchSessionMessages]] = Lazy(Operation.SearchSessionMessages_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.SearchSessionMessages]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.SearchSessionMessages] = LazyInstance.value
    }
         
    
    final case class ReadMessageContext(
      sessionId: UUID,
      view: ContentView,
      anchor: Span,
      beforeBytes: Int,
      afterBytes: Int
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ReadMessageContext.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ReadMessageContext.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ReadMessageContext.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ReadMessageContext.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ReadMessageContext.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ReadMessageContext.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ReadMessageContext.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReadMessageContext.baboonAdtType
    }
    
    object ReadMessageContext {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ReadMessageContext"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ReadMessageContext] = Operation.ReadMessageContext_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ReadMessageContext] = Operation.ReadMessageContext_UEBACodec.instance
    }
    
    object ReadMessageContext_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ReadMessageContext, BaboonJsonCodec[Operation.ReadMessageContext]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ReadMessageContext): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
          "anchor" -> Span_JsonCodec.instance.encode(ctx, value.anchor),
          "beforeBytes" -> Json.fromInt(value.beforeBytes),
          "afterBytes" -> Json.fromInt(value.afterBytes)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ReadMessageContext] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
              anchor <- getField(jsonObject, "anchor").flatMap(v => Span_JsonCodec.circeDecoder(v.hcursor))
              beforeBytes <- getField(jsonObject, "beforeBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              afterBytes <- getField(jsonObject, "afterBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Operation.ReadMessageContext(sessionId,view,anchor,beforeBytes,afterBytes)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReadMessageContext: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ReadMessageContext.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ReadMessageContext.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ReadMessageContext.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ReadMessageContext.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReadMessageContext.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ReadMessageContext]] = Lazy(Operation.ReadMessageContext_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ReadMessageContext]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ReadMessageContext] = LazyInstance.value
    }
    
    
    object ReadMessageContext_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ReadMessageContext, BaboonBinCodec[Operation.ReadMessageContext]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ReadMessageContext): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // view: chronicle.api/:#ContentView
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // anchor: chronicle.api/:#Span
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Span_UEBACodec.instance.encode(ctx, fakeWriter, value.anchor)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // beforeBytes: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.beforeBytes)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // afterBytes: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.afterBytes)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
          Span_UEBACodec.instance.encode(ctx, writer, value.anchor)
          writer.writeInt(value.beforeBytes)
          writer.writeInt(value.afterBytes)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ReadMessageContext] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ReadMessageContext(
              sessionId = BaboonBinTools.readUid(wire),
              view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
              anchor = Span_UEBACodec.instance.decode(ctx, wire).toTry.get,
              beforeBytes = wire.readInt(),
              afterBytes = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: chronicle.api/:#ContentView
        // anchor: chronicle.api/:#Span
        2
      }
    
      def baboonDomainVersion: String = Operation.ReadMessageContext.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ReadMessageContext.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ReadMessageContext.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ReadMessageContext.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReadMessageContext.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ReadMessageContext]] = Lazy(Operation.ReadMessageContext_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ReadMessageContext]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ReadMessageContext] = LazyInstance.value
    }
         
    
    final case class GetRaw(
      sessionId: UUID,
      revision: Option[Int]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.GetRaw.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.GetRaw.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.GetRaw.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.GetRaw.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.GetRaw.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.GetRaw.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.GetRaw.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetRaw.baboonAdtType
    }
    
    object GetRaw {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#GetRaw"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.GetRaw] = Operation.GetRaw_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.GetRaw] = Operation.GetRaw_UEBACodec.instance
    }
    
    object GetRaw_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.GetRaw, BaboonJsonCodec[Operation.GetRaw]] {
      def encode(ctx: BaboonCodecContext, value: Operation.GetRaw): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "revision" -> value.revision.map(v => Json.fromInt(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.GetRaw] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              revision <- getField(jsonObject, "revision").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            } yield Operation.GetRaw(sessionId,revision)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetRaw: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.GetRaw.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetRaw.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetRaw.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetRaw.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetRaw.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.GetRaw]] = Lazy(Operation.GetRaw_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.GetRaw]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.GetRaw] = LazyInstance.value
    }
    
    
    object GetRaw_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.GetRaw, BaboonBinCodec[Operation.GetRaw]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.GetRaw): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // revision: #opt[#i32]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.revision.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeInt(value.revision.get)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          if (value.revision.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeInt(value.revision.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.GetRaw] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.GetRaw(
              sessionId = BaboonBinTools.readUid(wire),
              revision = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // revision: #opt[#i32]
        1
      }
    
      def baboonDomainVersion: String = Operation.GetRaw.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetRaw.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetRaw.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetRaw.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetRaw.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.GetRaw]] = Lazy(Operation.GetRaw_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.GetRaw]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.GetRaw] = LazyInstance.value
    }
         
    
    final case class Related(
      sessionId: UUID,
      limit: Int
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Related.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Related.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Related.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Related.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Related.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Related.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Related.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Related.baboonAdtType
    }
    
    object Related {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Related"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Related] = Operation.Related_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Related] = Operation.Related_UEBACodec.instance
    }
    
    object Related_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Related, BaboonJsonCodec[Operation.Related]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Related): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "limit" -> Json.fromInt(value.limit)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Related] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Operation.Related(sessionId,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Related: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Related.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Related.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Related.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Related.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Related.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Related]] = Lazy(Operation.Related_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Related]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Related] = LazyInstance.value
    }
    
    
    object Related_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Related, BaboonBinCodec[Operation.Related]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Related): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          writer.writeInt(value.limit)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Related] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Related(
              sessionId = BaboonBinTools.readUid(wire),
              limit = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.Related.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Related.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Related.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Related.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Related.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Related]] = Lazy(Operation.Related_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Related]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Related] = LazyInstance.value
    }
         
    
    final case class Facets(
      filter: SearchFilter
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Facets.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Facets.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Facets.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Facets.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Facets.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Facets.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Facets.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Facets.baboonAdtType
    }
    
    object Facets {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Facets"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Facets] = Operation.Facets_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Facets] = Operation.Facets_UEBACodec.instance
    }
    
    object Facets_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Facets, BaboonJsonCodec[Operation.Facets]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Facets): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "filter" -> SearchFilter_JsonCodec.instance.encode(ctx, value.filter)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Facets] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              filter <- getField(jsonObject, "filter").flatMap(v => SearchFilter_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.Facets(filter)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Facets: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Facets.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Facets.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Facets.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Facets.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Facets.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Facets]] = Lazy(Operation.Facets_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Facets]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Facets] = LazyInstance.value
    }
    
    
    object Facets_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Facets, BaboonBinCodec[Operation.Facets]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Facets): Unit = {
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
                // filter: chronicle.api/:#SearchFilter
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SearchFilter_UEBACodec.instance.encode(ctx, fakeWriter, value.filter)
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
          SearchFilter_UEBACodec.instance.encode(ctx, writer, value.filter)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Facets] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Facets(
              filter = SearchFilter_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // filter: chronicle.api/:#SearchFilter
        1
      }
    
      def baboonDomainVersion: String = Operation.Facets.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Facets.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Facets.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Facets.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Facets.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Facets]] = Lazy(Operation.Facets_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Facets]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Facets] = LazyInstance.value
    }
         
    
    final case class CollectionStatus(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.CollectionStatus.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.CollectionStatus.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.CollectionStatus.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.CollectionStatus.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.CollectionStatus.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.CollectionStatus.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.CollectionStatus.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.CollectionStatus.baboonAdtType
    }
    
    object CollectionStatus {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#CollectionStatus"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.CollectionStatus] = Operation.CollectionStatus_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.CollectionStatus] = Operation.CollectionStatus_UEBACodec.instance
    }
    
    object CollectionStatus_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.CollectionStatus, BaboonJsonCodec[Operation.CollectionStatus]] {
      def encode(ctx: BaboonCodecContext, value: Operation.CollectionStatus): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.CollectionStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.CollectionStatus())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to CollectionStatus: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.CollectionStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.CollectionStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.CollectionStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.CollectionStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.CollectionStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.CollectionStatus]] = Lazy(Operation.CollectionStatus_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.CollectionStatus]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.CollectionStatus] = LazyInstance.value
    }
    
    
    object CollectionStatus_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.CollectionStatus, BaboonBinCodec[Operation.CollectionStatus]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.CollectionStatus): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.CollectionStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.CollectionStatus(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.CollectionStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.CollectionStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.CollectionStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.CollectionStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.CollectionStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.CollectionStatus]] = Lazy(Operation.CollectionStatus_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.CollectionStatus]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.CollectionStatus] = LazyInstance.value
    }
         
    
    final case class IngestStatus(
      offset: Int,
      limit: Int
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.IngestStatus.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.IngestStatus.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.IngestStatus.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.IngestStatus.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.IngestStatus.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.IngestStatus.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.IngestStatus.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.IngestStatus.baboonAdtType
    }
    
    object IngestStatus {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#IngestStatus"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.IngestStatus] = Operation.IngestStatus_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.IngestStatus] = Operation.IngestStatus_UEBACodec.instance
    }
    
    object IngestStatus_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.IngestStatus, BaboonJsonCodec[Operation.IngestStatus]] {
      def encode(ctx: BaboonCodecContext, value: Operation.IngestStatus): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "offset" -> Json.fromInt(value.offset),
          "limit" -> Json.fromInt(value.limit)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.IngestStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Operation.IngestStatus(offset,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to IngestStatus: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.IngestStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.IngestStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.IngestStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.IngestStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.IngestStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.IngestStatus]] = Lazy(Operation.IngestStatus_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.IngestStatus]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.IngestStatus] = LazyInstance.value
    }
    
    
    object IngestStatus_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.IngestStatus, BaboonBinCodec[Operation.IngestStatus]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.IngestStatus): Unit = {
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
                // offset: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.offset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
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
          writer.writeInt(value.offset)
          writer.writeInt(value.limit)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.IngestStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.IngestStatus(
              offset = wire.readInt(),
              limit = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.IngestStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.IngestStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.IngestStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.IngestStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.IngestStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.IngestStatus]] = Lazy(Operation.IngestStatus_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.IngestStatus]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.IngestStatus] = LazyInstance.value
    }
         
    
    final case class RetryJob(
      jobId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.RetryJob.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.RetryJob.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.RetryJob.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.RetryJob.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.RetryJob.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.RetryJob.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.RetryJob.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.RetryJob.baboonAdtType
    }
    
    object RetryJob {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#RetryJob"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.RetryJob] = Operation.RetryJob_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.RetryJob] = Operation.RetryJob_UEBACodec.instance
    }
    
    object RetryJob_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.RetryJob, BaboonJsonCodec[Operation.RetryJob]] {
      def encode(ctx: BaboonCodecContext, value: Operation.RetryJob): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "jobId" -> Json.fromString(value.jobId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.RetryJob] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              jobId <- getField(jsonObject, "jobId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.RetryJob(jobId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetryJob: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.RetryJob.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.RetryJob.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.RetryJob.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.RetryJob.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.RetryJob.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.RetryJob]] = Lazy(Operation.RetryJob_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.RetryJob]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.RetryJob] = LazyInstance.value
    }
    
    
    object RetryJob_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.RetryJob, BaboonBinCodec[Operation.RetryJob]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.RetryJob): Unit = {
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
                // jobId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.jobId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.jobId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.RetryJob] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.RetryJob(
              jobId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.RetryJob.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.RetryJob.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.RetryJob.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.RetryJob.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.RetryJob.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.RetryJob]] = Lazy(Operation.RetryJob_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.RetryJob]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.RetryJob] = LazyInstance.value
    }
         
    
    final case class ListTokens(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ListTokens.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ListTokens.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ListTokens.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ListTokens.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ListTokens.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ListTokens.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ListTokens.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ListTokens.baboonAdtType
    }
    
    object ListTokens {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ListTokens"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ListTokens] = Operation.ListTokens_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ListTokens] = Operation.ListTokens_UEBACodec.instance
    }
    
    object ListTokens_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ListTokens, BaboonJsonCodec[Operation.ListTokens]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ListTokens): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ListTokens] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.ListTokens())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ListTokens: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ListTokens.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ListTokens.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ListTokens.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ListTokens.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ListTokens.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ListTokens]] = Lazy(Operation.ListTokens_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ListTokens]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ListTokens] = LazyInstance.value
    }
    
    
    object ListTokens_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ListTokens, BaboonBinCodec[Operation.ListTokens]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ListTokens): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ListTokens] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ListTokens(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.ListTokens.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ListTokens.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ListTokens.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ListTokens.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ListTokens.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ListTokens]] = Lazy(Operation.ListTokens_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ListTokens]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ListTokens] = LazyInstance.value
    }
         
    
    final case class MintToken(
      name: String,
      scopes: List[Scope]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.MintToken.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.MintToken.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.MintToken.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.MintToken.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.MintToken.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.MintToken.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.MintToken.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.MintToken.baboonAdtType
    }
    
    object MintToken {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#MintToken"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.MintToken] = Operation.MintToken_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.MintToken] = Operation.MintToken_UEBACodec.instance
    }
    
    object MintToken_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.MintToken, BaboonJsonCodec[Operation.MintToken]] {
      def encode(ctx: BaboonCodecContext, value: Operation.MintToken): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "name" -> Json.fromString(value.name),
          "scopes" -> Json.fromValues(value.scopes.map(e => Scope_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.MintToken] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
              scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(Scope_JsonCodec.circeDecoder)(v.hcursor))
            } yield Operation.MintToken(name,scopes)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to MintToken: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.MintToken.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.MintToken.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.MintToken.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.MintToken.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.MintToken.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.MintToken]] = Lazy(Operation.MintToken_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.MintToken]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.MintToken] = LazyInstance.value
    }
    
    
    object MintToken_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.MintToken, BaboonBinCodec[Operation.MintToken]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.MintToken): Unit = {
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
              {
                // scopes: #lst[chronicle.api/:#Scope]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.scopes.size)
                value.scopes.foreach {
                  i =>
                    Scope_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          BaboonBinTools.writeString(writer, value.name)
          writer.writeInt(value.scopes.size)
          value.scopes.foreach {
            i =>
              Scope_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.MintToken] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.MintToken(
              name = _root_.ponygirls.wire.Ueba.string(wire),
              scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Scope_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // name: #str
        // scopes: #lst[chronicle.api/:#Scope]
        2
      }
    
      def baboonDomainVersion: String = Operation.MintToken.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.MintToken.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.MintToken.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.MintToken.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.MintToken.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.MintToken]] = Lazy(Operation.MintToken_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.MintToken]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.MintToken] = LazyInstance.value
    }
         
    
    final case class RevokeToken(
      tokenId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.RevokeToken.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.RevokeToken.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.RevokeToken.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.RevokeToken.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.RevokeToken.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.RevokeToken.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.RevokeToken.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.RevokeToken.baboonAdtType
    }
    
    object RevokeToken {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#RevokeToken"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.RevokeToken] = Operation.RevokeToken_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.RevokeToken] = Operation.RevokeToken_UEBACodec.instance
    }
    
    object RevokeToken_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.RevokeToken, BaboonJsonCodec[Operation.RevokeToken]] {
      def encode(ctx: BaboonCodecContext, value: Operation.RevokeToken): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "tokenId" -> Json.fromString(value.tokenId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.RevokeToken] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              tokenId <- getField(jsonObject, "tokenId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.RevokeToken(tokenId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to RevokeToken: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.RevokeToken.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.RevokeToken.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.RevokeToken.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.RevokeToken.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.RevokeToken.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.RevokeToken]] = Lazy(Operation.RevokeToken_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.RevokeToken]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.RevokeToken] = LazyInstance.value
    }
    
    
    object RevokeToken_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.RevokeToken, BaboonBinCodec[Operation.RevokeToken]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.RevokeToken): Unit = {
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
                // tokenId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.tokenId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.tokenId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.RevokeToken] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.RevokeToken(
              tokenId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.RevokeToken.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.RevokeToken.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.RevokeToken.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.RevokeToken.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.RevokeToken.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.RevokeToken]] = Lazy(Operation.RevokeToken_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.RevokeToken]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.RevokeToken] = LazyInstance.value
    }
         
    
    final case class ListGroups(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ListGroups.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ListGroups.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ListGroups.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ListGroups.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ListGroups.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ListGroups.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ListGroups.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ListGroups.baboonAdtType
    }
    
    object ListGroups {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ListGroups"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ListGroups] = Operation.ListGroups_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ListGroups] = Operation.ListGroups_UEBACodec.instance
    }
    
    object ListGroups_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ListGroups, BaboonJsonCodec[Operation.ListGroups]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ListGroups): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ListGroups] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.ListGroups())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ListGroups: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ListGroups.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ListGroups.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ListGroups.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ListGroups.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ListGroups.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ListGroups]] = Lazy(Operation.ListGroups_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ListGroups]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ListGroups] = LazyInstance.value
    }
    
    
    object ListGroups_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ListGroups, BaboonBinCodec[Operation.ListGroups]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ListGroups): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ListGroups] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ListGroups(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.ListGroups.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ListGroups.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ListGroups.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ListGroups.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ListGroups.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ListGroups]] = Lazy(Operation.ListGroups_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ListGroups]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ListGroups] = LazyInstance.value
    }
         
    
    final case class CreateGroup(
      name: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.CreateGroup.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.CreateGroup.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.CreateGroup.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.CreateGroup.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.CreateGroup.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.CreateGroup.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.CreateGroup.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.CreateGroup.baboonAdtType
    }
    
    object CreateGroup {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#CreateGroup"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.CreateGroup] = Operation.CreateGroup_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.CreateGroup] = Operation.CreateGroup_UEBACodec.instance
    }
    
    object CreateGroup_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.CreateGroup, BaboonJsonCodec[Operation.CreateGroup]] {
      def encode(ctx: BaboonCodecContext, value: Operation.CreateGroup): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "name" -> Json.fromString(value.name)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.CreateGroup] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            } yield Operation.CreateGroup(name)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to CreateGroup: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.CreateGroup.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.CreateGroup.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.CreateGroup.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.CreateGroup.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.CreateGroup.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.CreateGroup]] = Lazy(Operation.CreateGroup_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.CreateGroup]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.CreateGroup] = LazyInstance.value
    }
    
    
    object CreateGroup_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.CreateGroup, BaboonBinCodec[Operation.CreateGroup]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.CreateGroup): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.CreateGroup] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.CreateGroup(
              name = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // name: #str
        1
      }
    
      def baboonDomainVersion: String = Operation.CreateGroup.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.CreateGroup.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.CreateGroup.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.CreateGroup.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.CreateGroup.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.CreateGroup]] = Lazy(Operation.CreateGroup_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.CreateGroup]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.CreateGroup] = LazyInstance.value
    }
         
    
    final case class Invite(
      groupId: UUID,
      targetId: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Invite.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Invite.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Invite.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Invite.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Invite.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Invite.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Invite.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Invite.baboonAdtType
    }
    
    object Invite {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Invite"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Invite] = Operation.Invite_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Invite] = Operation.Invite_UEBACodec.instance
    }
    
    object Invite_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Invite, BaboonJsonCodec[Operation.Invite]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Invite): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "groupId" -> Json.fromString(value.groupId.toString()),
          "targetId" -> Json.fromString(value.targetId)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Invite] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              groupId <- getField(jsonObject, "groupId").flatMap(v => decodeUUID(v.hcursor))
              targetId <- getField(jsonObject, "targetId").flatMap(v => decodeString(v.hcursor))
            } yield Operation.Invite(groupId,targetId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Invite: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Invite.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Invite.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Invite.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Invite.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Invite.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Invite]] = Lazy(Operation.Invite_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Invite]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Invite] = LazyInstance.value
    }
    
    
    object Invite_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Invite, BaboonBinCodec[Operation.Invite]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Invite): Unit = {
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
                // groupId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.groupId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // targetId: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.targetId)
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
          BaboonBinTools.writeUid(writer, value.groupId)
          BaboonBinTools.writeString(writer, value.targetId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Invite] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Invite(
              groupId = BaboonBinTools.readUid(wire),
              targetId = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // targetId: #str
        1
      }
    
      def baboonDomainVersion: String = Operation.Invite.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Invite.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Invite.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Invite.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Invite.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Invite]] = Lazy(Operation.Invite_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Invite]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Invite] = LazyInstance.value
    }
         
    
    final case class AcceptInvite(
      invitationId: UUID,
      confirmSharing: Boolean
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.AcceptInvite.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.AcceptInvite.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.AcceptInvite.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.AcceptInvite.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.AcceptInvite.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.AcceptInvite.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.AcceptInvite.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.AcceptInvite.baboonAdtType
    }
    
    object AcceptInvite {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#AcceptInvite"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.AcceptInvite] = Operation.AcceptInvite_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.AcceptInvite] = Operation.AcceptInvite_UEBACodec.instance
    }
    
    object AcceptInvite_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.AcceptInvite, BaboonJsonCodec[Operation.AcceptInvite]] {
      def encode(ctx: BaboonCodecContext, value: Operation.AcceptInvite): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "invitationId" -> Json.fromString(value.invitationId.toString()),
          "confirmSharing" -> Json.fromBoolean(value.confirmSharing)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.AcceptInvite] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              invitationId <- getField(jsonObject, "invitationId").flatMap(v => decodeUUID(v.hcursor))
              confirmSharing <- getField(jsonObject, "confirmSharing").flatMap(v => decodeBoolean(v.hcursor))
            } yield Operation.AcceptInvite(invitationId,confirmSharing)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to AcceptInvite: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.AcceptInvite.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.AcceptInvite.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.AcceptInvite.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.AcceptInvite.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.AcceptInvite.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.AcceptInvite]] = Lazy(Operation.AcceptInvite_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.AcceptInvite]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.AcceptInvite] = LazyInstance.value
    }
    
    
    object AcceptInvite_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.AcceptInvite, BaboonBinCodec[Operation.AcceptInvite]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.AcceptInvite): Unit = {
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
                // invitationId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.invitationId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // confirmSharing: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.confirmSharing)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.invitationId)
          writer.writeBoolean(value.confirmSharing)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.AcceptInvite] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.AcceptInvite(
              invitationId = BaboonBinTools.readUid(wire),
              confirmSharing = _root_.ponygirls.wire.Ueba.flag(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.AcceptInvite.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.AcceptInvite.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.AcceptInvite.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.AcceptInvite.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.AcceptInvite.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.AcceptInvite]] = Lazy(Operation.AcceptInvite_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.AcceptInvite]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.AcceptInvite] = LazyInstance.value
    }
         
    
    final case class RemoveMember(
      groupId: UUID,
      userId: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.RemoveMember.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.RemoveMember.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.RemoveMember.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.RemoveMember.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.RemoveMember.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.RemoveMember.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.RemoveMember.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.RemoveMember.baboonAdtType
    }
    
    object RemoveMember {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#RemoveMember"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.RemoveMember] = Operation.RemoveMember_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.RemoveMember] = Operation.RemoveMember_UEBACodec.instance
    }
    
    object RemoveMember_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.RemoveMember, BaboonJsonCodec[Operation.RemoveMember]] {
      def encode(ctx: BaboonCodecContext, value: Operation.RemoveMember): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "groupId" -> Json.fromString(value.groupId.toString()),
          "userId" -> Json.fromString(value.userId)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.RemoveMember] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              groupId <- getField(jsonObject, "groupId").flatMap(v => decodeUUID(v.hcursor))
              userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            } yield Operation.RemoveMember(groupId,userId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to RemoveMember: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.RemoveMember.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.RemoveMember.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.RemoveMember.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.RemoveMember.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.RemoveMember.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.RemoveMember]] = Lazy(Operation.RemoveMember_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.RemoveMember]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.RemoveMember] = LazyInstance.value
    }
    
    
    object RemoveMember_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.RemoveMember, BaboonBinCodec[Operation.RemoveMember]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.RemoveMember): Unit = {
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
                // groupId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.groupId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // userId: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.userId)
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
          BaboonBinTools.writeUid(writer, value.groupId)
          BaboonBinTools.writeString(writer, value.userId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.RemoveMember] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.RemoveMember(
              groupId = BaboonBinTools.readUid(wire),
              userId = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // userId: #str
        1
      }
    
      def baboonDomainVersion: String = Operation.RemoveMember.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.RemoveMember.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.RemoveMember.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.RemoveMember.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.RemoveMember.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.RemoveMember]] = Lazy(Operation.RemoveMember_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.RemoveMember]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.RemoveMember] = LazyInstance.value
    }
         
    
    final case class LeaveGroup(
      groupId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.LeaveGroup.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.LeaveGroup.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.LeaveGroup.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.LeaveGroup.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.LeaveGroup.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.LeaveGroup.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.LeaveGroup.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.LeaveGroup.baboonAdtType
    }
    
    object LeaveGroup {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#LeaveGroup"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.LeaveGroup] = Operation.LeaveGroup_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.LeaveGroup] = Operation.LeaveGroup_UEBACodec.instance
    }
    
    object LeaveGroup_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.LeaveGroup, BaboonJsonCodec[Operation.LeaveGroup]] {
      def encode(ctx: BaboonCodecContext, value: Operation.LeaveGroup): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "groupId" -> Json.fromString(value.groupId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.LeaveGroup] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              groupId <- getField(jsonObject, "groupId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.LeaveGroup(groupId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to LeaveGroup: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.LeaveGroup.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.LeaveGroup.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.LeaveGroup.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.LeaveGroup.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.LeaveGroup.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.LeaveGroup]] = Lazy(Operation.LeaveGroup_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.LeaveGroup]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.LeaveGroup] = LazyInstance.value
    }
    
    
    object LeaveGroup_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.LeaveGroup, BaboonBinCodec[Operation.LeaveGroup]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.LeaveGroup): Unit = {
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
                // groupId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.groupId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.groupId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.LeaveGroup] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.LeaveGroup(
              groupId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.LeaveGroup.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.LeaveGroup.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.LeaveGroup.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.LeaveGroup.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.LeaveGroup.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.LeaveGroup]] = Lazy(Operation.LeaveGroup_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.LeaveGroup]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.LeaveGroup] = LazyInstance.value
    }
         
    
    final case class DeleteGroup(
      groupId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.DeleteGroup.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.DeleteGroup.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.DeleteGroup.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.DeleteGroup.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.DeleteGroup.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.DeleteGroup.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.DeleteGroup.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.DeleteGroup.baboonAdtType
    }
    
    object DeleteGroup {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#DeleteGroup"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.DeleteGroup] = Operation.DeleteGroup_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.DeleteGroup] = Operation.DeleteGroup_UEBACodec.instance
    }
    
    object DeleteGroup_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.DeleteGroup, BaboonJsonCodec[Operation.DeleteGroup]] {
      def encode(ctx: BaboonCodecContext, value: Operation.DeleteGroup): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "groupId" -> Json.fromString(value.groupId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.DeleteGroup] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              groupId <- getField(jsonObject, "groupId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.DeleteGroup(groupId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to DeleteGroup: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.DeleteGroup.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.DeleteGroup.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.DeleteGroup.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.DeleteGroup.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.DeleteGroup.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.DeleteGroup]] = Lazy(Operation.DeleteGroup_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.DeleteGroup]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.DeleteGroup] = LazyInstance.value
    }
    
    
    object DeleteGroup_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.DeleteGroup, BaboonBinCodec[Operation.DeleteGroup]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.DeleteGroup): Unit = {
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
                // groupId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.groupId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.groupId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.DeleteGroup] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.DeleteGroup(
              groupId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.DeleteGroup.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.DeleteGroup.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.DeleteGroup.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.DeleteGroup.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.DeleteGroup.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.DeleteGroup]] = Lazy(Operation.DeleteGroup_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.DeleteGroup]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.DeleteGroup] = LazyInstance.value
    }
         
    
    final case class Receipt(
      mutationId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Receipt.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Receipt.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Receipt.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Receipt.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Receipt.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Receipt.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Receipt.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Receipt.baboonAdtType
    }
    
    object Receipt {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Receipt"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Receipt] = Operation.Receipt_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Receipt] = Operation.Receipt_UEBACodec.instance
    }
    
    object Receipt_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Receipt, BaboonJsonCodec[Operation.Receipt]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Receipt): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "mutationId" -> Json.fromString(value.mutationId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Receipt] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              mutationId <- getField(jsonObject, "mutationId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.Receipt(mutationId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Receipt: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Receipt.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Receipt.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Receipt.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Receipt.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Receipt.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Receipt]] = Lazy(Operation.Receipt_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Receipt]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Receipt] = LazyInstance.value
    }
    
    
    object Receipt_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Receipt, BaboonBinCodec[Operation.Receipt]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Receipt): Unit = {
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
                // mutationId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.mutationId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.mutationId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Receipt] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Receipt(
              mutationId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.Receipt.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Receipt.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Receipt.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Receipt.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Receipt.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Receipt]] = Lazy(Operation.Receipt_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Receipt]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Receipt] = LazyInstance.value
    }
         
    
    final case class Purge(
      sessionId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Purge.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Purge.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Purge.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Purge.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Purge.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Purge.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Purge.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Purge.baboonAdtType
    }
    
    object Purge {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Purge"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Purge] = Operation.Purge_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Purge] = Operation.Purge_UEBACodec.instance
    }
    
    object Purge_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Purge, BaboonJsonCodec[Operation.Purge]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Purge): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Purge] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.Purge(sessionId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Purge: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Purge.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Purge.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Purge.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Purge.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Purge.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Purge]] = Lazy(Operation.Purge_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Purge]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Purge] = LazyInstance.value
    }
    
    
    object Purge_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Purge, BaboonBinCodec[Operation.Purge]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Purge): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Purge] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Purge(
              sessionId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.Purge.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Purge.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Purge.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Purge.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Purge.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Purge]] = Lazy(Operation.Purge_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Purge]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Purge] = LazyInstance.value
    }
         
    
    final case class Logout(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Logout.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Logout.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Logout.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Logout.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Logout.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Logout.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Logout.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Logout.baboonAdtType
    }
    
    object Logout {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Logout"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Logout] = Operation.Logout_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Logout] = Operation.Logout_UEBACodec.instance
    }
    
    object Logout_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Logout, BaboonJsonCodec[Operation.Logout]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Logout): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Logout] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.Logout())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Logout: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Logout.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Logout.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Logout.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Logout.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Logout.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Logout]] = Lazy(Operation.Logout_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Logout]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Logout] = LazyInstance.value
    }
    
    
    object Logout_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Logout, BaboonBinCodec[Operation.Logout]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Logout): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Logout] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Logout(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.Logout.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Logout.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Logout.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Logout.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Logout.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Logout]] = Lazy(Operation.Logout_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Logout]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Logout] = LazyInstance.value
    }
         
    
    final case class Archive(
      query: ArchiveQuery
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Archive.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Archive.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Archive.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Archive.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Archive.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Archive.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Archive.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Archive.baboonAdtType
    }
    
    object Archive {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Archive"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Archive] = Operation.Archive_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Archive] = Operation.Archive_UEBACodec.instance
    }
    
    object Archive_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Archive, BaboonJsonCodec[Operation.Archive]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Archive): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> ArchiveQuery_JsonCodec.instance.encode(ctx, value.query)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Archive] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => ArchiveQuery_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.Archive(query)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Archive: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Archive.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Archive.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Archive.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Archive.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Archive.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Archive]] = Lazy(Operation.Archive_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Archive]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Archive] = LazyInstance.value
    }
    
    
    object Archive_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Archive, BaboonBinCodec[Operation.Archive]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Archive): Unit = {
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
                // query: chronicle.api/:#ArchiveQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ArchiveQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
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
          ArchiveQuery_UEBACodec.instance.encode(ctx, writer, value.query)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Archive] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Archive(
              query = ArchiveQuery_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#ArchiveQuery
        1
      }
    
      def baboonDomainVersion: String = Operation.Archive.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Archive.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Archive.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Archive.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Archive.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Archive]] = Lazy(Operation.Archive_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Archive]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Archive] = LazyInstance.value
    }
         
    
    final case class ArchiveSearch(
      query: ArchiveQuery
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ArchiveSearch.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ArchiveSearch.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ArchiveSearch.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ArchiveSearch.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ArchiveSearch.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ArchiveSearch.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ArchiveSearch.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ArchiveSearch.baboonAdtType
    }
    
    object ArchiveSearch {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ArchiveSearch"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ArchiveSearch] = Operation.ArchiveSearch_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ArchiveSearch] = Operation.ArchiveSearch_UEBACodec.instance
    }
    
    object ArchiveSearch_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ArchiveSearch, BaboonJsonCodec[Operation.ArchiveSearch]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ArchiveSearch): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> ArchiveQuery_JsonCodec.instance.encode(ctx, value.query)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ArchiveSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => ArchiveQuery_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.ArchiveSearch(query)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveSearch: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ArchiveSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ArchiveSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ArchiveSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ArchiveSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ArchiveSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ArchiveSearch]] = Lazy(Operation.ArchiveSearch_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ArchiveSearch]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ArchiveSearch] = LazyInstance.value
    }
    
    
    object ArchiveSearch_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ArchiveSearch, BaboonBinCodec[Operation.ArchiveSearch]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ArchiveSearch): Unit = {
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
                // query: chronicle.api/:#ArchiveQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ArchiveQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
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
          ArchiveQuery_UEBACodec.instance.encode(ctx, writer, value.query)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ArchiveSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ArchiveSearch(
              query = ArchiveQuery_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#ArchiveQuery
        1
      }
    
      def baboonDomainVersion: String = Operation.ArchiveSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ArchiveSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ArchiveSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ArchiveSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ArchiveSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ArchiveSearch]] = Lazy(Operation.ArchiveSearch_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ArchiveSearch]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ArchiveSearch] = LazyInstance.value
    }
         
    
    final case class Activity(
      query: ActivityQuery
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Activity.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Activity.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Activity.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Activity.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Activity.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Activity.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Activity.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Activity.baboonAdtType
    }
    
    object Activity {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#Activity"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Activity] = Operation.Activity_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Activity] = Operation.Activity_UEBACodec.instance
    }
    
    object Activity_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Activity, BaboonJsonCodec[Operation.Activity]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Activity): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> ActivityQuery_JsonCodec.instance.encode(ctx, value.query)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Activity] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => ActivityQuery_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.Activity(query)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Activity: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Activity.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Activity.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Activity.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Activity.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Activity.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Activity]] = Lazy(Operation.Activity_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Activity]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Activity] = LazyInstance.value
    }
    
    
    object Activity_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Activity, BaboonBinCodec[Operation.Activity]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Activity): Unit = {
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
                // query: chronicle.api/:#ActivityQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ActivityQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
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
          ActivityQuery_UEBACodec.instance.encode(ctx, writer, value.query)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Activity] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Activity(
              query = ActivityQuery_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#ActivityQuery
        1
      }
    
      def baboonDomainVersion: String = Operation.Activity.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Activity.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Activity.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Activity.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Activity.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Activity]] = Lazy(Operation.Activity_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Activity]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Activity] = LazyInstance.value
    }
         
    
    final case class ActivityJobs(
      query: ActivityJobsQuery
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ActivityJobs.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ActivityJobs.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ActivityJobs.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ActivityJobs.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ActivityJobs.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ActivityJobs.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ActivityJobs.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityJobs.baboonAdtType
    }
    
    object ActivityJobs {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ActivityJobs"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ActivityJobs] = Operation.ActivityJobs_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ActivityJobs] = Operation.ActivityJobs_UEBACodec.instance
    }
    
    object ActivityJobs_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ActivityJobs, BaboonJsonCodec[Operation.ActivityJobs]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ActivityJobs): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> ActivityJobsQuery_JsonCodec.instance.encode(ctx, value.query)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ActivityJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => ActivityJobsQuery_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.ActivityJobs(query)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityJobs: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ActivityJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ActivityJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ActivityJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ActivityJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ActivityJobs]] = Lazy(Operation.ActivityJobs_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ActivityJobs]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ActivityJobs] = LazyInstance.value
    }
    
    
    object ActivityJobs_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ActivityJobs, BaboonBinCodec[Operation.ActivityJobs]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ActivityJobs): Unit = {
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
                // query: chronicle.api/:#ActivityJobsQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ActivityJobsQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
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
          ActivityJobsQuery_UEBACodec.instance.encode(ctx, writer, value.query)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ActivityJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ActivityJobs(
              query = ActivityJobsQuery_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#ActivityJobsQuery
        1
      }
    
      def baboonDomainVersion: String = Operation.ActivityJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ActivityJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ActivityJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ActivityJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ActivityJobs]] = Lazy(Operation.ActivityJobs_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ActivityJobs]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ActivityJobs] = LazyInstance.value
    }
         
    
    final case class LocateMessage(
      sessionId: UUID,
      view: ContentView,
      messageId: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.LocateMessage.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.LocateMessage.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.LocateMessage.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.LocateMessage.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.LocateMessage.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.LocateMessage.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.LocateMessage.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.LocateMessage.baboonAdtType
    }
    
    object LocateMessage {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#LocateMessage"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.LocateMessage] = Operation.LocateMessage_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.LocateMessage] = Operation.LocateMessage_UEBACodec.instance
    }
    
    object LocateMessage_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.LocateMessage, BaboonJsonCodec[Operation.LocateMessage]] {
      def encode(ctx: BaboonCodecContext, value: Operation.LocateMessage): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
          "messageId" -> Json.fromString(value.messageId)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.LocateMessage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
              messageId <- getField(jsonObject, "messageId").flatMap(v => decodeString(v.hcursor))
            } yield Operation.LocateMessage(sessionId,view,messageId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to LocateMessage: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.LocateMessage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.LocateMessage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.LocateMessage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.LocateMessage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.LocateMessage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.LocateMessage]] = Lazy(Operation.LocateMessage_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.LocateMessage]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.LocateMessage] = LazyInstance.value
    }
    
    
    object LocateMessage_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.LocateMessage, BaboonBinCodec[Operation.LocateMessage]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.LocateMessage): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // view: chronicle.api/:#ContentView
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // messageId: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.messageId)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
          BaboonBinTools.writeString(writer, value.messageId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.LocateMessage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.LocateMessage(
              sessionId = BaboonBinTools.readUid(wire),
              view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
              messageId = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: chronicle.api/:#ContentView
        // messageId: #str
        2
      }
    
      def baboonDomainVersion: String = Operation.LocateMessage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.LocateMessage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.LocateMessage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.LocateMessage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.LocateMessage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.LocateMessage]] = Lazy(Operation.LocateMessage_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.LocateMessage]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.LocateMessage] = LazyInstance.value
    }
         
    
    final case class PreviewRetryFailed(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.PreviewRetryFailed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.PreviewRetryFailed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.PreviewRetryFailed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.PreviewRetryFailed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.PreviewRetryFailed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.PreviewRetryFailed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.PreviewRetryFailed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewRetryFailed.baboonAdtType
    }
    
    object PreviewRetryFailed {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#PreviewRetryFailed"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.PreviewRetryFailed] = Operation.PreviewRetryFailed_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.PreviewRetryFailed] = Operation.PreviewRetryFailed_UEBACodec.instance
    }
    
    object PreviewRetryFailed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.PreviewRetryFailed, BaboonJsonCodec[Operation.PreviewRetryFailed]] {
      def encode(ctx: BaboonCodecContext, value: Operation.PreviewRetryFailed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.PreviewRetryFailed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.PreviewRetryFailed())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to PreviewRetryFailed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.PreviewRetryFailed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.PreviewRetryFailed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.PreviewRetryFailed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.PreviewRetryFailed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewRetryFailed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.PreviewRetryFailed]] = Lazy(Operation.PreviewRetryFailed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.PreviewRetryFailed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.PreviewRetryFailed] = LazyInstance.value
    }
    
    
    object PreviewRetryFailed_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.PreviewRetryFailed, BaboonBinCodec[Operation.PreviewRetryFailed]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.PreviewRetryFailed): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.PreviewRetryFailed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.PreviewRetryFailed(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.PreviewRetryFailed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.PreviewRetryFailed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.PreviewRetryFailed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.PreviewRetryFailed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewRetryFailed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.PreviewRetryFailed]] = Lazy(Operation.PreviewRetryFailed_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.PreviewRetryFailed]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.PreviewRetryFailed] = LazyInstance.value
    }
         
    
    final case class ApplyRetryFailed(
      targetProfile: String,
      selectionHash: String,
      confirm: Boolean
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ApplyRetryFailed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ApplyRetryFailed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ApplyRetryFailed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ApplyRetryFailed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ApplyRetryFailed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ApplyRetryFailed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ApplyRetryFailed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyRetryFailed.baboonAdtType
    }
    
    object ApplyRetryFailed {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ApplyRetryFailed"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ApplyRetryFailed] = Operation.ApplyRetryFailed_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ApplyRetryFailed] = Operation.ApplyRetryFailed_UEBACodec.instance
    }
    
    object ApplyRetryFailed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ApplyRetryFailed, BaboonJsonCodec[Operation.ApplyRetryFailed]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ApplyRetryFailed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "targetProfile" -> Json.fromString(value.targetProfile),
          "selectionHash" -> Json.fromString(value.selectionHash),
          "confirm" -> Json.fromBoolean(value.confirm)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ApplyRetryFailed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
              selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
              confirm <- getField(jsonObject, "confirm").flatMap(v => decodeBoolean(v.hcursor))
            } yield Operation.ApplyRetryFailed(targetProfile,selectionHash,confirm)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ApplyRetryFailed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ApplyRetryFailed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ApplyRetryFailed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ApplyRetryFailed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ApplyRetryFailed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyRetryFailed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ApplyRetryFailed]] = Lazy(Operation.ApplyRetryFailed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ApplyRetryFailed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ApplyRetryFailed] = LazyInstance.value
    }
    
    
    object ApplyRetryFailed_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ApplyRetryFailed, BaboonBinCodec[Operation.ApplyRetryFailed]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ApplyRetryFailed): Unit = {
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
                // targetProfile: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.targetProfile)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // selectionHash: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.selectionHash)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // confirm: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.confirm)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.targetProfile)
          BaboonBinTools.writeString(writer, value.selectionHash)
          writer.writeBoolean(value.confirm)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ApplyRetryFailed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ApplyRetryFailed(
              targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
              selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
              confirm = _root_.ponygirls.wire.Ueba.flag(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // targetProfile: #str
        // selectionHash: #str
        2
      }
    
      def baboonDomainVersion: String = Operation.ApplyRetryFailed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ApplyRetryFailed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ApplyRetryFailed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ApplyRetryFailed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyRetryFailed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ApplyRetryFailed]] = Lazy(Operation.ApplyRetryFailed_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ApplyRetryFailed]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ApplyRetryFailed] = LazyInstance.value
    }
         
    
    final case class ExpressionHints(
      query: ExpressionHintQuery
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ExpressionHints.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ExpressionHints.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ExpressionHints.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ExpressionHints.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ExpressionHints.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ExpressionHints.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ExpressionHints.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ExpressionHints.baboonAdtType
    }
    
    object ExpressionHints {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ExpressionHints"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ExpressionHints] = Operation.ExpressionHints_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ExpressionHints] = Operation.ExpressionHints_UEBACodec.instance
    }
    
    object ExpressionHints_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ExpressionHints, BaboonJsonCodec[Operation.ExpressionHints]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ExpressionHints): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> ExpressionHintQuery_JsonCodec.instance.encode(ctx, value.query)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ExpressionHints] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => ExpressionHintQuery_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.ExpressionHints(query)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ExpressionHints: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ExpressionHints.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ExpressionHints.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ExpressionHints.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ExpressionHints.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ExpressionHints.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ExpressionHints]] = Lazy(Operation.ExpressionHints_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ExpressionHints]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ExpressionHints] = LazyInstance.value
    }
    
    
    object ExpressionHints_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ExpressionHints, BaboonBinCodec[Operation.ExpressionHints]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ExpressionHints): Unit = {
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
                // query: chronicle.api/:#ExpressionHintQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ExpressionHintQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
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
          ExpressionHintQuery_UEBACodec.instance.encode(ctx, writer, value.query)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ExpressionHints] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ExpressionHints(
              query = ExpressionHintQuery_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#ExpressionHintQuery
        1
      }
    
      def baboonDomainVersion: String = Operation.ExpressionHints.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ExpressionHints.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ExpressionHints.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ExpressionHints.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ExpressionHints.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ExpressionHints]] = Lazy(Operation.ExpressionHints_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ExpressionHints]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ExpressionHints] = LazyInstance.value
    }
         
    
    final case class ModelUsage(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ModelUsage.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ModelUsage.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ModelUsage.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ModelUsage.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ModelUsage.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ModelUsage.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ModelUsage.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ModelUsage.baboonAdtType
    }
    
    object ModelUsage {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ModelUsage"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ModelUsage] = Operation.ModelUsage_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ModelUsage] = Operation.ModelUsage_UEBACodec.instance
    }
    
    object ModelUsage_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ModelUsage, BaboonJsonCodec[Operation.ModelUsage]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ModelUsage): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ModelUsage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.ModelUsage())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ModelUsage: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ModelUsage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ModelUsage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ModelUsage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ModelUsage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ModelUsage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ModelUsage]] = Lazy(Operation.ModelUsage_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ModelUsage]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ModelUsage] = LazyInstance.value
    }
    
    
    object ModelUsage_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ModelUsage, BaboonBinCodec[Operation.ModelUsage]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ModelUsage): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ModelUsage] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ModelUsage(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.ModelUsage.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ModelUsage.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ModelUsage.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ModelUsage.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ModelUsage.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ModelUsage]] = Lazy(Operation.ModelUsage_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ModelUsage]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ModelUsage] = LazyInstance.value
    }
         
    
    final case class GetPassages(
      sessionId: UUID,
      view: ContentView,
      offset: Int,
      limit: Int
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.GetPassages.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.GetPassages.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.GetPassages.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.GetPassages.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.GetPassages.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.GetPassages.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.GetPassages.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetPassages.baboonAdtType
    }
    
    object GetPassages {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#GetPassages"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.GetPassages] = Operation.GetPassages_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.GetPassages] = Operation.GetPassages_UEBACodec.instance
    }
    
    object GetPassages_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.GetPassages, BaboonJsonCodec[Operation.GetPassages]] {
      def encode(ctx: BaboonCodecContext, value: Operation.GetPassages): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
          "offset" -> Json.fromInt(value.offset),
          "limit" -> Json.fromInt(value.limit)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.GetPassages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
              offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Operation.GetPassages(sessionId,view,offset,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetPassages: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.GetPassages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetPassages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetPassages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetPassages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetPassages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.GetPassages]] = Lazy(Operation.GetPassages_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.GetPassages]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.GetPassages] = LazyInstance.value
    }
    
    
    object GetPassages_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.GetPassages, BaboonBinCodec[Operation.GetPassages]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.GetPassages): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // view: chronicle.api/:#ContentView
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // offset: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.offset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
          writer.writeInt(value.offset)
          writer.writeInt(value.limit)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.GetPassages] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.GetPassages(
              sessionId = BaboonBinTools.readUid(wire),
              view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
              offset = wire.readInt(),
              limit = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: chronicle.api/:#ContentView
        1
      }
    
      def baboonDomainVersion: String = Operation.GetPassages.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetPassages.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetPassages.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetPassages.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetPassages.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.GetPassages]] = Lazy(Operation.GetPassages_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.GetPassages]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.GetPassages] = LazyInstance.value
    }
         
    
    final case class GetPassageSpans(
      sessionId: UUID,
      view: ContentView,
      passageId: UUID,
      offset: Int,
      limit: Int
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.GetPassageSpans.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.GetPassageSpans.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.GetPassageSpans.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.GetPassageSpans.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.GetPassageSpans.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.GetPassageSpans.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.GetPassageSpans.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetPassageSpans.baboonAdtType
    }
    
    object GetPassageSpans {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#GetPassageSpans"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.GetPassageSpans] = Operation.GetPassageSpans_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.GetPassageSpans] = Operation.GetPassageSpans_UEBACodec.instance
    }
    
    object GetPassageSpans_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.GetPassageSpans, BaboonJsonCodec[Operation.GetPassageSpans]] {
      def encode(ctx: BaboonCodecContext, value: Operation.GetPassageSpans): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "sessionId" -> Json.fromString(value.sessionId.toString()),
          "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
          "passageId" -> Json.fromString(value.passageId.toString()),
          "offset" -> Json.fromInt(value.offset),
          "limit" -> Json.fromInt(value.limit)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.GetPassageSpans] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
              view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
              passageId <- getField(jsonObject, "passageId").flatMap(v => decodeUUID(v.hcursor))
              offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Operation.GetPassageSpans(sessionId,view,passageId,offset,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetPassageSpans: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.GetPassageSpans.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetPassageSpans.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetPassageSpans.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetPassageSpans.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetPassageSpans.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.GetPassageSpans]] = Lazy(Operation.GetPassageSpans_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.GetPassageSpans]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.GetPassageSpans] = LazyInstance.value
    }
    
    
    object GetPassageSpans_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.GetPassageSpans, BaboonBinCodec[Operation.GetPassageSpans]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.GetPassageSpans): Unit = {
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
                // sessionId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.sessionId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // view: chronicle.api/:#ContentView
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // passageId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.passageId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // offset: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.offset)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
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
          BaboonBinTools.writeUid(writer, value.sessionId)
          ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
          BaboonBinTools.writeUid(writer, value.passageId)
          writer.writeInt(value.offset)
          writer.writeInt(value.limit)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.GetPassageSpans] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.GetPassageSpans(
              sessionId = BaboonBinTools.readUid(wire),
              view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
              passageId = BaboonBinTools.readUid(wire),
              offset = wire.readInt(),
              limit = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // view: chronicle.api/:#ContentView
        1
      }
    
      def baboonDomainVersion: String = Operation.GetPassageSpans.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetPassageSpans.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetPassageSpans.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetPassageSpans.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetPassageSpans.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.GetPassageSpans]] = Lazy(Operation.GetPassageSpans_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.GetPassageSpans]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.GetPassageSpans] = LazyInstance.value
    }
         
    
    final case class PreviewOwnerReindex(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.PreviewOwnerReindex.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.PreviewOwnerReindex.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.PreviewOwnerReindex.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.PreviewOwnerReindex.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.PreviewOwnerReindex.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.PreviewOwnerReindex.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.PreviewOwnerReindex.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewOwnerReindex.baboonAdtType
    }
    
    object PreviewOwnerReindex {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#PreviewOwnerReindex"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.PreviewOwnerReindex] = Operation.PreviewOwnerReindex_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.PreviewOwnerReindex] = Operation.PreviewOwnerReindex_UEBACodec.instance
    }
    
    object PreviewOwnerReindex_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.PreviewOwnerReindex, BaboonJsonCodec[Operation.PreviewOwnerReindex]] {
      def encode(ctx: BaboonCodecContext, value: Operation.PreviewOwnerReindex): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.PreviewOwnerReindex] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.PreviewOwnerReindex())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to PreviewOwnerReindex: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.PreviewOwnerReindex.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.PreviewOwnerReindex.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.PreviewOwnerReindex.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.PreviewOwnerReindex.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewOwnerReindex.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.PreviewOwnerReindex]] = Lazy(Operation.PreviewOwnerReindex_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.PreviewOwnerReindex]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.PreviewOwnerReindex] = LazyInstance.value
    }
    
    
    object PreviewOwnerReindex_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.PreviewOwnerReindex, BaboonBinCodec[Operation.PreviewOwnerReindex]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.PreviewOwnerReindex): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.PreviewOwnerReindex] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.PreviewOwnerReindex(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.PreviewOwnerReindex.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.PreviewOwnerReindex.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.PreviewOwnerReindex.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.PreviewOwnerReindex.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewOwnerReindex.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.PreviewOwnerReindex]] = Lazy(Operation.PreviewOwnerReindex_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.PreviewOwnerReindex]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.PreviewOwnerReindex] = LazyInstance.value
    }
         
    
    final case class ApplyOwnerReindex(
      targetProfile: String,
      selectionHash: String,
      confirm: Boolean
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ApplyOwnerReindex.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ApplyOwnerReindex.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ApplyOwnerReindex.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ApplyOwnerReindex.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ApplyOwnerReindex.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ApplyOwnerReindex.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ApplyOwnerReindex.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyOwnerReindex.baboonAdtType
    }
    
    object ApplyOwnerReindex {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ApplyOwnerReindex"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ApplyOwnerReindex] = Operation.ApplyOwnerReindex_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ApplyOwnerReindex] = Operation.ApplyOwnerReindex_UEBACodec.instance
    }
    
    object ApplyOwnerReindex_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ApplyOwnerReindex, BaboonJsonCodec[Operation.ApplyOwnerReindex]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ApplyOwnerReindex): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "targetProfile" -> Json.fromString(value.targetProfile),
          "selectionHash" -> Json.fromString(value.selectionHash),
          "confirm" -> Json.fromBoolean(value.confirm)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ApplyOwnerReindex] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
              selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
              confirm <- getField(jsonObject, "confirm").flatMap(v => decodeBoolean(v.hcursor))
            } yield Operation.ApplyOwnerReindex(targetProfile,selectionHash,confirm)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ApplyOwnerReindex: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ApplyOwnerReindex.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ApplyOwnerReindex.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ApplyOwnerReindex.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ApplyOwnerReindex.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyOwnerReindex.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ApplyOwnerReindex]] = Lazy(Operation.ApplyOwnerReindex_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ApplyOwnerReindex]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ApplyOwnerReindex] = LazyInstance.value
    }
    
    
    object ApplyOwnerReindex_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ApplyOwnerReindex, BaboonBinCodec[Operation.ApplyOwnerReindex]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ApplyOwnerReindex): Unit = {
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
                // targetProfile: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.targetProfile)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // selectionHash: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.selectionHash)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // confirm: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.confirm)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.targetProfile)
          BaboonBinTools.writeString(writer, value.selectionHash)
          writer.writeBoolean(value.confirm)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ApplyOwnerReindex] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ApplyOwnerReindex(
              targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
              selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
              confirm = _root_.ponygirls.wire.Ueba.flag(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // targetProfile: #str
        // selectionHash: #str
        2
      }
    
      def baboonDomainVersion: String = Operation.ApplyOwnerReindex.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ApplyOwnerReindex.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ApplyOwnerReindex.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ApplyOwnerReindex.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyOwnerReindex.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ApplyOwnerReindex]] = Lazy(Operation.ApplyOwnerReindex_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ApplyOwnerReindex]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ApplyOwnerReindex] = LazyInstance.value
    }
         
    
    final case class GetReindexStatus(
      requestId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.GetReindexStatus.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.GetReindexStatus.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.GetReindexStatus.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.GetReindexStatus.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.GetReindexStatus.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.GetReindexStatus.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.GetReindexStatus.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetReindexStatus.baboonAdtType
    }
    
    object GetReindexStatus {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#GetReindexStatus"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.GetReindexStatus] = Operation.GetReindexStatus_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.GetReindexStatus] = Operation.GetReindexStatus_UEBACodec.instance
    }
    
    object GetReindexStatus_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.GetReindexStatus, BaboonJsonCodec[Operation.GetReindexStatus]] {
      def encode(ctx: BaboonCodecContext, value: Operation.GetReindexStatus): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "requestId" -> Json.fromString(value.requestId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.GetReindexStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.GetReindexStatus(requestId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetReindexStatus: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.GetReindexStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetReindexStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetReindexStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetReindexStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetReindexStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.GetReindexStatus]] = Lazy(Operation.GetReindexStatus_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.GetReindexStatus]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.GetReindexStatus] = LazyInstance.value
    }
    
    
    object GetReindexStatus_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.GetReindexStatus, BaboonBinCodec[Operation.GetReindexStatus]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.GetReindexStatus): Unit = {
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
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.GetReindexStatus] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.GetReindexStatus(
              requestId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.GetReindexStatus.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.GetReindexStatus.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.GetReindexStatus.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.GetReindexStatus.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.GetReindexStatus.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.GetReindexStatus]] = Lazy(Operation.GetReindexStatus_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.GetReindexStatus]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.GetReindexStatus] = LazyInstance.value
    }
         
    
    final case class McpTestTools(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.McpTestTools.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.McpTestTools.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.McpTestTools.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.McpTestTools.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.McpTestTools.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.McpTestTools.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.McpTestTools.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.McpTestTools.baboonAdtType
    }
    
    object McpTestTools {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#McpTestTools"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.McpTestTools] = Operation.McpTestTools_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.McpTestTools] = Operation.McpTestTools_UEBACodec.instance
    }
    
    object McpTestTools_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.McpTestTools, BaboonJsonCodec[Operation.McpTestTools]] {
      def encode(ctx: BaboonCodecContext, value: Operation.McpTestTools): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.McpTestTools] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.McpTestTools())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpTestTools: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.McpTestTools.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.McpTestTools.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.McpTestTools.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.McpTestTools.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.McpTestTools.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.McpTestTools]] = Lazy(Operation.McpTestTools_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.McpTestTools]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.McpTestTools] = LazyInstance.value
    }
    
    
    object McpTestTools_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.McpTestTools, BaboonBinCodec[Operation.McpTestTools]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.McpTestTools): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.McpTestTools] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.McpTestTools(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.McpTestTools.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.McpTestTools.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.McpTestTools.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.McpTestTools.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.McpTestTools.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.McpTestTools]] = Lazy(Operation.McpTestTools_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.McpTestTools]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.McpTestTools] = LazyInstance.value
    }
         
    
    final case class StartMcpTest(
      instanceId: UUID,
      runId: UUID,
      prompt: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.StartMcpTest.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.StartMcpTest.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.StartMcpTest.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.StartMcpTest.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.StartMcpTest.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.StartMcpTest.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.StartMcpTest.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.StartMcpTest.baboonAdtType
    }
    
    object StartMcpTest {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#StartMcpTest"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.StartMcpTest] = Operation.StartMcpTest_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.StartMcpTest] = Operation.StartMcpTest_UEBACodec.instance
    }
    
    object StartMcpTest_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.StartMcpTest, BaboonJsonCodec[Operation.StartMcpTest]] {
      def encode(ctx: BaboonCodecContext, value: Operation.StartMcpTest): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "instanceId" -> Json.fromString(value.instanceId.toString()),
          "runId" -> Json.fromString(value.runId.toString()),
          "prompt" -> Json.fromString(value.prompt)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.StartMcpTest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              instanceId <- getField(jsonObject, "instanceId").flatMap(v => decodeUUID(v.hcursor))
              runId <- getField(jsonObject, "runId").flatMap(v => decodeUUID(v.hcursor))
              prompt <- getField(jsonObject, "prompt").flatMap(v => decodeString(v.hcursor))
            } yield Operation.StartMcpTest(instanceId,runId,prompt)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to StartMcpTest: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.StartMcpTest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.StartMcpTest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.StartMcpTest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.StartMcpTest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.StartMcpTest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.StartMcpTest]] = Lazy(Operation.StartMcpTest_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.StartMcpTest]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.StartMcpTest] = LazyInstance.value
    }
    
    
    object StartMcpTest_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.StartMcpTest, BaboonBinCodec[Operation.StartMcpTest]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.StartMcpTest): Unit = {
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
                // instanceId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.instanceId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // runId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.runId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // prompt: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.prompt)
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
          BaboonBinTools.writeUid(writer, value.instanceId)
          BaboonBinTools.writeUid(writer, value.runId)
          BaboonBinTools.writeString(writer, value.prompt)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.StartMcpTest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.StartMcpTest(
              instanceId = BaboonBinTools.readUid(wire),
              runId = BaboonBinTools.readUid(wire),
              prompt = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // prompt: #str
        1
      }
    
      def baboonDomainVersion: String = Operation.StartMcpTest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.StartMcpTest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.StartMcpTest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.StartMcpTest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.StartMcpTest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.StartMcpTest]] = Lazy(Operation.StartMcpTest_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.StartMcpTest]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.StartMcpTest] = LazyInstance.value
    }
         
    
    final case class ReadMcpTest(
      instanceId: UUID,
      runId: UUID,
      afterSequence: Long,
      limit: Int
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ReadMcpTest.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ReadMcpTest.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ReadMcpTest.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ReadMcpTest.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ReadMcpTest.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ReadMcpTest.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ReadMcpTest.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReadMcpTest.baboonAdtType
    }
    
    object ReadMcpTest {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ReadMcpTest"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ReadMcpTest] = Operation.ReadMcpTest_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ReadMcpTest] = Operation.ReadMcpTest_UEBACodec.instance
    }
    
    object ReadMcpTest_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ReadMcpTest, BaboonJsonCodec[Operation.ReadMcpTest]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ReadMcpTest): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "instanceId" -> Json.fromString(value.instanceId.toString()),
          "runId" -> Json.fromString(value.runId.toString()),
          "afterSequence" -> Json.fromString(value.afterSequence.toString),
          "limit" -> Json.fromInt(value.limit)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ReadMcpTest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              instanceId <- getField(jsonObject, "instanceId").flatMap(v => decodeUUID(v.hcursor))
              runId <- getField(jsonObject, "runId").flatMap(v => decodeUUID(v.hcursor))
              afterSequence <- getField(jsonObject, "afterSequence").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
              limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Operation.ReadMcpTest(instanceId,runId,afterSequence,limit)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReadMcpTest: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ReadMcpTest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ReadMcpTest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ReadMcpTest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ReadMcpTest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReadMcpTest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ReadMcpTest]] = Lazy(Operation.ReadMcpTest_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ReadMcpTest]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ReadMcpTest] = LazyInstance.value
    }
    
    
    object ReadMcpTest_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ReadMcpTest, BaboonBinCodec[Operation.ReadMcpTest]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ReadMcpTest): Unit = {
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
                // instanceId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.instanceId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // runId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.runId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // afterSequence: #i64
                val before = writeMemoryStream.size()
                fakeWriter.writeLong(value.afterSequence)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 8, "Invalid UEBA field length: " + length)
              }
              {
                // limit: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.limit)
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
          BaboonBinTools.writeUid(writer, value.instanceId)
          BaboonBinTools.writeUid(writer, value.runId)
          writer.writeLong(value.afterSequence)
          writer.writeInt(value.limit)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ReadMcpTest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ReadMcpTest(
              instanceId = BaboonBinTools.readUid(wire),
              runId = BaboonBinTools.readUid(wire),
              afterSequence = wire.readLong(),
              limit = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.ReadMcpTest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ReadMcpTest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ReadMcpTest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ReadMcpTest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReadMcpTest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ReadMcpTest]] = Lazy(Operation.ReadMcpTest_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ReadMcpTest]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ReadMcpTest] = LazyInstance.value
    }
         
    
    final case class CancelMcpTest(
      instanceId: UUID,
      runId: UUID
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.CancelMcpTest.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.CancelMcpTest.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.CancelMcpTest.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.CancelMcpTest.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.CancelMcpTest.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.CancelMcpTest.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.CancelMcpTest.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.CancelMcpTest.baboonAdtType
    }
    
    object CancelMcpTest {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#CancelMcpTest"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.CancelMcpTest] = Operation.CancelMcpTest_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.CancelMcpTest] = Operation.CancelMcpTest_UEBACodec.instance
    }
    
    object CancelMcpTest_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.CancelMcpTest, BaboonJsonCodec[Operation.CancelMcpTest]] {
      def encode(ctx: BaboonCodecContext, value: Operation.CancelMcpTest): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "instanceId" -> Json.fromString(value.instanceId.toString()),
          "runId" -> Json.fromString(value.runId.toString())
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.CancelMcpTest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              instanceId <- getField(jsonObject, "instanceId").flatMap(v => decodeUUID(v.hcursor))
              runId <- getField(jsonObject, "runId").flatMap(v => decodeUUID(v.hcursor))
            } yield Operation.CancelMcpTest(instanceId,runId)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to CancelMcpTest: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.CancelMcpTest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.CancelMcpTest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.CancelMcpTest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.CancelMcpTest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.CancelMcpTest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.CancelMcpTest]] = Lazy(Operation.CancelMcpTest_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.CancelMcpTest]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.CancelMcpTest] = LazyInstance.value
    }
    
    
    object CancelMcpTest_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.CancelMcpTest, BaboonBinCodec[Operation.CancelMcpTest]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.CancelMcpTest): Unit = {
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
                // instanceId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.instanceId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // runId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.runId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeUid(writer, value.instanceId)
          BaboonBinTools.writeUid(writer, value.runId)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.CancelMcpTest] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.CancelMcpTest(
              instanceId = BaboonBinTools.readUid(wire),
              runId = BaboonBinTools.readUid(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.CancelMcpTest.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.CancelMcpTest.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.CancelMcpTest.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.CancelMcpTest.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.CancelMcpTest.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.CancelMcpTest]] = Lazy(Operation.CancelMcpTest_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.CancelMcpTest]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.CancelMcpTest] = LazyInstance.value
    }
         
    
    final case class ActivityClaimOrderSummary(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ActivityClaimOrderSummary.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ActivityClaimOrderSummary.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ActivityClaimOrderSummary.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ActivityClaimOrderSummary.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ActivityClaimOrderSummary.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ActivityClaimOrderSummary.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ActivityClaimOrderSummary.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityClaimOrderSummary.baboonAdtType
    }
    
    object ActivityClaimOrderSummary {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderSummary"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ActivityClaimOrderSummary] = Operation.ActivityClaimOrderSummary_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ActivityClaimOrderSummary] = Operation.ActivityClaimOrderSummary_UEBACodec.instance
    }
    
    object ActivityClaimOrderSummary_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ActivityClaimOrderSummary, BaboonJsonCodec[Operation.ActivityClaimOrderSummary]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ActivityClaimOrderSummary): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ActivityClaimOrderSummary] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.ActivityClaimOrderSummary())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityClaimOrderSummary: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ActivityClaimOrderSummary.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ActivityClaimOrderSummary.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ActivityClaimOrderSummary.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ActivityClaimOrderSummary.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityClaimOrderSummary.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ActivityClaimOrderSummary]] = Lazy(Operation.ActivityClaimOrderSummary_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ActivityClaimOrderSummary]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ActivityClaimOrderSummary] = LazyInstance.value
    }
    
    
    object ActivityClaimOrderSummary_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ActivityClaimOrderSummary, BaboonBinCodec[Operation.ActivityClaimOrderSummary]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ActivityClaimOrderSummary): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ActivityClaimOrderSummary] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ActivityClaimOrderSummary(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.ActivityClaimOrderSummary.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ActivityClaimOrderSummary.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ActivityClaimOrderSummary.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ActivityClaimOrderSummary.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityClaimOrderSummary.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ActivityClaimOrderSummary]] = Lazy(Operation.ActivityClaimOrderSummary_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ActivityClaimOrderSummary]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ActivityClaimOrderSummary] = LazyInstance.value
    }
         
    
    final case class ActivityClaimOrderJobs(
      query: ActivityClaimOrderJobsQuery
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ActivityClaimOrderJobs.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ActivityClaimOrderJobs.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ActivityClaimOrderJobs.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ActivityClaimOrderJobs.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ActivityClaimOrderJobs.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ActivityClaimOrderJobs.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ActivityClaimOrderJobs.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityClaimOrderJobs.baboonAdtType
    }
    
    object ActivityClaimOrderJobs {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderJobs"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ActivityClaimOrderJobs] = Operation.ActivityClaimOrderJobs_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ActivityClaimOrderJobs] = Operation.ActivityClaimOrderJobs_UEBACodec.instance
    }
    
    object ActivityClaimOrderJobs_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ActivityClaimOrderJobs, BaboonJsonCodec[Operation.ActivityClaimOrderJobs]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ActivityClaimOrderJobs): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> ActivityClaimOrderJobsQuery_JsonCodec.instance.encode(ctx, value.query)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ActivityClaimOrderJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => ActivityClaimOrderJobsQuery_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.ActivityClaimOrderJobs(query)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityClaimOrderJobs: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ActivityClaimOrderJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ActivityClaimOrderJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ActivityClaimOrderJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ActivityClaimOrderJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityClaimOrderJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ActivityClaimOrderJobs]] = Lazy(Operation.ActivityClaimOrderJobs_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ActivityClaimOrderJobs]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ActivityClaimOrderJobs] = LazyInstance.value
    }
    
    
    object ActivityClaimOrderJobs_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ActivityClaimOrderJobs, BaboonBinCodec[Operation.ActivityClaimOrderJobs]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ActivityClaimOrderJobs): Unit = {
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
                // query: chronicle.api/:#ActivityClaimOrderJobsQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ActivityClaimOrderJobsQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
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
          ActivityClaimOrderJobsQuery_UEBACodec.instance.encode(ctx, writer, value.query)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ActivityClaimOrderJobs] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ActivityClaimOrderJobs(
              query = ActivityClaimOrderJobsQuery_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#ActivityClaimOrderJobsQuery
        1
      }
    
      def baboonDomainVersion: String = Operation.ActivityClaimOrderJobs.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ActivityClaimOrderJobs.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ActivityClaimOrderJobs.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ActivityClaimOrderJobs.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ActivityClaimOrderJobs.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ActivityClaimOrderJobs]] = Lazy(Operation.ActivityClaimOrderJobs_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ActivityClaimOrderJobs]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ActivityClaimOrderJobs] = LazyInstance.value
    }
         
    
    final case class ScopedSearch(
      query: SearchQuery,
      scope: SearchScope
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ScopedSearch.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ScopedSearch.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ScopedSearch.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ScopedSearch.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ScopedSearch.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ScopedSearch.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ScopedSearch.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ScopedSearch.baboonAdtType
    }
    
    object ScopedSearch {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ScopedSearch"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ScopedSearch] = Operation.ScopedSearch_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ScopedSearch] = Operation.ScopedSearch_UEBACodec.instance
    }
    
    object ScopedSearch_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ScopedSearch, BaboonJsonCodec[Operation.ScopedSearch]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ScopedSearch): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "query" -> SearchQuery_JsonCodec.instance.encode(ctx, value.query),
          "scope" -> SearchScope_JsonCodec.instance.encode(ctx, value.scope)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ScopedSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              query <- getField(jsonObject, "query").flatMap(v => SearchQuery_JsonCodec.circeDecoder(v.hcursor))
              scope <- getField(jsonObject, "scope").flatMap(v => SearchScope_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.ScopedSearch(query,scope)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ScopedSearch: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ScopedSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ScopedSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ScopedSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ScopedSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ScopedSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ScopedSearch]] = Lazy(Operation.ScopedSearch_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ScopedSearch]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ScopedSearch] = LazyInstance.value
    }
    
    
    object ScopedSearch_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ScopedSearch, BaboonBinCodec[Operation.ScopedSearch]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ScopedSearch): Unit = {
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
                // query: chronicle.api/:#SearchQuery
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SearchQuery_UEBACodec.instance.encode(ctx, fakeWriter, value.query)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // scope: chronicle.api/:#SearchScope
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SearchScope_UEBACodec.instance.encode(ctx, fakeWriter, value.scope)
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
          SearchQuery_UEBACodec.instance.encode(ctx, writer, value.query)
          SearchScope_UEBACodec.instance.encode(ctx, writer, value.scope)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ScopedSearch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ScopedSearch(
              query = SearchQuery_UEBACodec.instance.decode(ctx, wire).toTry.get,
              scope = SearchScope_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // query: chronicle.api/:#SearchQuery
        // scope: chronicle.api/:#SearchScope
        2
      }
    
      def baboonDomainVersion: String = Operation.ScopedSearch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ScopedSearch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ScopedSearch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ScopedSearch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ScopedSearch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ScopedSearch]] = Lazy(Operation.ScopedSearch_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ScopedSearch]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ScopedSearch] = LazyInstance.value
    }
         
    
    final case class ScopedFacets(
      filter: SearchFilter,
      scope: SearchScope
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ScopedFacets.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ScopedFacets.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ScopedFacets.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ScopedFacets.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ScopedFacets.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ScopedFacets.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ScopedFacets.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ScopedFacets.baboonAdtType
    }
    
    object ScopedFacets {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ScopedFacets"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ScopedFacets] = Operation.ScopedFacets_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ScopedFacets] = Operation.ScopedFacets_UEBACodec.instance
    }
    
    object ScopedFacets_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ScopedFacets, BaboonJsonCodec[Operation.ScopedFacets]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ScopedFacets): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "filter" -> SearchFilter_JsonCodec.instance.encode(ctx, value.filter),
          "scope" -> SearchScope_JsonCodec.instance.encode(ctx, value.scope)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ScopedFacets] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              filter <- getField(jsonObject, "filter").flatMap(v => SearchFilter_JsonCodec.circeDecoder(v.hcursor))
              scope <- getField(jsonObject, "scope").flatMap(v => SearchScope_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.ScopedFacets(filter,scope)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ScopedFacets: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ScopedFacets.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ScopedFacets.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ScopedFacets.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ScopedFacets.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ScopedFacets.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ScopedFacets]] = Lazy(Operation.ScopedFacets_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ScopedFacets]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ScopedFacets] = LazyInstance.value
    }
    
    
    object ScopedFacets_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ScopedFacets, BaboonBinCodec[Operation.ScopedFacets]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ScopedFacets): Unit = {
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
                // filter: chronicle.api/:#SearchFilter
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SearchFilter_UEBACodec.instance.encode(ctx, fakeWriter, value.filter)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // scope: chronicle.api/:#SearchScope
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SearchScope_UEBACodec.instance.encode(ctx, fakeWriter, value.scope)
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
          SearchFilter_UEBACodec.instance.encode(ctx, writer, value.filter)
          SearchScope_UEBACodec.instance.encode(ctx, writer, value.scope)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ScopedFacets] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ScopedFacets(
              filter = SearchFilter_UEBACodec.instance.decode(ctx, wire).toTry.get,
              scope = SearchScope_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // filter: chronicle.api/:#SearchFilter
        // scope: chronicle.api/:#SearchScope
        2
      }
    
      def baboonDomainVersion: String = Operation.ScopedFacets.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ScopedFacets.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ScopedFacets.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ScopedFacets.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ScopedFacets.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ScopedFacets]] = Lazy(Operation.ScopedFacets_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ScopedFacets]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ScopedFacets] = LazyInstance.value
    }
         
    
    final case class PreviewMassRetry(
      
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.PreviewMassRetry.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.PreviewMassRetry.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.PreviewMassRetry.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.PreviewMassRetry.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.PreviewMassRetry.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.PreviewMassRetry.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.PreviewMassRetry.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewMassRetry.baboonAdtType
    }
    
    object PreviewMassRetry {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#PreviewMassRetry"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.PreviewMassRetry] = Operation.PreviewMassRetry_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.PreviewMassRetry] = Operation.PreviewMassRetry_UEBACodec.instance
    }
    
    object PreviewMassRetry_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.PreviewMassRetry, BaboonJsonCodec[Operation.PreviewMassRetry]] {
      def encode(ctx: BaboonCodecContext, value: Operation.PreviewMassRetry): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.PreviewMassRetry] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Operation.PreviewMassRetry())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to PreviewMassRetry: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.PreviewMassRetry.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.PreviewMassRetry.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.PreviewMassRetry.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.PreviewMassRetry.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewMassRetry.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.PreviewMassRetry]] = Lazy(Operation.PreviewMassRetry_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.PreviewMassRetry]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.PreviewMassRetry] = LazyInstance.value
    }
    
    
    object PreviewMassRetry_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.PreviewMassRetry, BaboonBinCodec[Operation.PreviewMassRetry]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.PreviewMassRetry): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.PreviewMassRetry] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.PreviewMassRetry(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Operation.PreviewMassRetry.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.PreviewMassRetry.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.PreviewMassRetry.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.PreviewMassRetry.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.PreviewMassRetry.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.PreviewMassRetry]] = Lazy(Operation.PreviewMassRetry_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.PreviewMassRetry]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.PreviewMassRetry] = LazyInstance.value
    }
         
    
    final case class ApplyMassRetry(
      targetProfile: String,
      selectionHash: String,
      confirm: Boolean
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ApplyMassRetry.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ApplyMassRetry.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ApplyMassRetry.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ApplyMassRetry.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ApplyMassRetry.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ApplyMassRetry.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ApplyMassRetry.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyMassRetry.baboonAdtType
    }
    
    object ApplyMassRetry {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#Operation]#ApplyMassRetry"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ApplyMassRetry] = Operation.ApplyMassRetry_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ApplyMassRetry] = Operation.ApplyMassRetry_UEBACodec.instance
    }
    
    object ApplyMassRetry_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ApplyMassRetry, BaboonJsonCodec[Operation.ApplyMassRetry]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ApplyMassRetry): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "targetProfile" -> Json.fromString(value.targetProfile),
          "selectionHash" -> Json.fromString(value.selectionHash),
          "confirm" -> Json.fromBoolean(value.confirm)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ApplyMassRetry] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
              selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
              confirm <- getField(jsonObject, "confirm").flatMap(v => decodeBoolean(v.hcursor))
            } yield Operation.ApplyMassRetry(targetProfile,selectionHash,confirm)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ApplyMassRetry: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ApplyMassRetry.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ApplyMassRetry.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ApplyMassRetry.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ApplyMassRetry.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyMassRetry.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ApplyMassRetry]] = Lazy(Operation.ApplyMassRetry_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ApplyMassRetry]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ApplyMassRetry] = LazyInstance.value
    }
    
    
    object ApplyMassRetry_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ApplyMassRetry, BaboonBinCodec[Operation.ApplyMassRetry]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ApplyMassRetry): Unit = {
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
                // targetProfile: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.targetProfile)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // selectionHash: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.selectionHash)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // confirm: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.confirm)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.targetProfile)
          BaboonBinTools.writeString(writer, value.selectionHash)
          writer.writeBoolean(value.confirm)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ApplyMassRetry] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ApplyMassRetry(
              targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
              selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
              confirm = _root_.ponygirls.wire.Ueba.flag(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // targetProfile: #str
        // selectionHash: #str
        2
      }
    
      def baboonDomainVersion: String = Operation.ApplyMassRetry.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ApplyMassRetry.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ApplyMassRetry.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ApplyMassRetry.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ApplyMassRetry.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ApplyMassRetry]] = Lazy(Operation.ApplyMassRetry_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ApplyMassRetry]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ApplyMassRetry] = LazyInstance.value
    }
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#Operation"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Operation] = Operation_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Operation] = Operation_UEBACodec.instance
  }
  
  object Operation_JsonCodec extends BaboonJsonCodec.BaseGenerated[Operation, BaboonJsonCodec[Operation]] {
    def encode(ctx: BaboonCodecContext, value: Operation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case hello: Operation.Hello => Json.obj("Hello" -> Operation.Hello_JsonCodec.instance.encode(ctx, hello))
        
        case ping: Operation.Ping => Json.obj("Ping" -> Operation.Ping_JsonCodec.instance.encode(ctx, ping))
        
        case pong: Operation.Pong => Json.obj("Pong" -> Operation.Pong_JsonCodec.instance.encode(ctx, pong))
        
        case whoami: Operation.Whoami => Json.obj("Whoami" -> Operation.Whoami_JsonCodec.instance.encode(ctx, whoami))
        
        case search: Operation.Search => Json.obj("Search" -> Operation.Search_JsonCodec.instance.encode(ctx, search))
        
        case getsession: Operation.GetSession => Json.obj("GetSession" -> Operation.GetSession_JsonCodec.instance.encode(ctx, getsession))
        
        case getchunks: Operation.GetChunks => Json.obj("GetChunks" -> Operation.GetChunks_JsonCodec.instance.encode(ctx, getchunks))
        
        case getmessages: Operation.GetMessages => Json.obj("GetMessages" -> Operation.GetMessages_JsonCodec.instance.encode(ctx, getmessages))
        
        case searchsessionmessages: Operation.SearchSessionMessages => Json.obj("SearchSessionMessages" -> Operation.SearchSessionMessages_JsonCodec.instance.encode(ctx, searchsessionmessages))
        
        case readmessagecontext: Operation.ReadMessageContext => Json.obj("ReadMessageContext" -> Operation.ReadMessageContext_JsonCodec.instance.encode(ctx, readmessagecontext))
        
        case getraw: Operation.GetRaw => Json.obj("GetRaw" -> Operation.GetRaw_JsonCodec.instance.encode(ctx, getraw))
        
        case related: Operation.Related => Json.obj("Related" -> Operation.Related_JsonCodec.instance.encode(ctx, related))
        
        case facets: Operation.Facets => Json.obj("Facets" -> Operation.Facets_JsonCodec.instance.encode(ctx, facets))
        
        case collectionstatus: Operation.CollectionStatus => Json.obj("CollectionStatus" -> Operation.CollectionStatus_JsonCodec.instance.encode(ctx, collectionstatus))
        
        case ingeststatus: Operation.IngestStatus => Json.obj("IngestStatus" -> Operation.IngestStatus_JsonCodec.instance.encode(ctx, ingeststatus))
        
        case retryjob: Operation.RetryJob => Json.obj("RetryJob" -> Operation.RetryJob_JsonCodec.instance.encode(ctx, retryjob))
        
        case listtokens: Operation.ListTokens => Json.obj("ListTokens" -> Operation.ListTokens_JsonCodec.instance.encode(ctx, listtokens))
        
        case minttoken: Operation.MintToken => Json.obj("MintToken" -> Operation.MintToken_JsonCodec.instance.encode(ctx, minttoken))
        
        case revoketoken: Operation.RevokeToken => Json.obj("RevokeToken" -> Operation.RevokeToken_JsonCodec.instance.encode(ctx, revoketoken))
        
        case listgroups: Operation.ListGroups => Json.obj("ListGroups" -> Operation.ListGroups_JsonCodec.instance.encode(ctx, listgroups))
        
        case creategroup: Operation.CreateGroup => Json.obj("CreateGroup" -> Operation.CreateGroup_JsonCodec.instance.encode(ctx, creategroup))
        
        case invite: Operation.Invite => Json.obj("Invite" -> Operation.Invite_JsonCodec.instance.encode(ctx, invite))
        
        case acceptinvite: Operation.AcceptInvite => Json.obj("AcceptInvite" -> Operation.AcceptInvite_JsonCodec.instance.encode(ctx, acceptinvite))
        
        case removemember: Operation.RemoveMember => Json.obj("RemoveMember" -> Operation.RemoveMember_JsonCodec.instance.encode(ctx, removemember))
        
        case leavegroup: Operation.LeaveGroup => Json.obj("LeaveGroup" -> Operation.LeaveGroup_JsonCodec.instance.encode(ctx, leavegroup))
        
        case deletegroup: Operation.DeleteGroup => Json.obj("DeleteGroup" -> Operation.DeleteGroup_JsonCodec.instance.encode(ctx, deletegroup))
        
        case receipt: Operation.Receipt => Json.obj("Receipt" -> Operation.Receipt_JsonCodec.instance.encode(ctx, receipt))
        
        case purge: Operation.Purge => Json.obj("Purge" -> Operation.Purge_JsonCodec.instance.encode(ctx, purge))
        
        case logout: Operation.Logout => Json.obj("Logout" -> Operation.Logout_JsonCodec.instance.encode(ctx, logout))
        
        case archive: Operation.Archive => Json.obj("Archive" -> Operation.Archive_JsonCodec.instance.encode(ctx, archive))
        
        case archivesearch: Operation.ArchiveSearch => Json.obj("ArchiveSearch" -> Operation.ArchiveSearch_JsonCodec.instance.encode(ctx, archivesearch))
        
        case activity: Operation.Activity => Json.obj("Activity" -> Operation.Activity_JsonCodec.instance.encode(ctx, activity))
        
        case activityjobs: Operation.ActivityJobs => Json.obj("ActivityJobs" -> Operation.ActivityJobs_JsonCodec.instance.encode(ctx, activityjobs))
        
        case locatemessage: Operation.LocateMessage => Json.obj("LocateMessage" -> Operation.LocateMessage_JsonCodec.instance.encode(ctx, locatemessage))
        
        case previewretryfailed: Operation.PreviewRetryFailed => Json.obj("PreviewRetryFailed" -> Operation.PreviewRetryFailed_JsonCodec.instance.encode(ctx, previewretryfailed))
        
        case applyretryfailed: Operation.ApplyRetryFailed => Json.obj("ApplyRetryFailed" -> Operation.ApplyRetryFailed_JsonCodec.instance.encode(ctx, applyretryfailed))
        
        case expressionhints: Operation.ExpressionHints => Json.obj("ExpressionHints" -> Operation.ExpressionHints_JsonCodec.instance.encode(ctx, expressionhints))
        
        case modelusage: Operation.ModelUsage => Json.obj("ModelUsage" -> Operation.ModelUsage_JsonCodec.instance.encode(ctx, modelusage))
        
        case getpassages: Operation.GetPassages => Json.obj("GetPassages" -> Operation.GetPassages_JsonCodec.instance.encode(ctx, getpassages))
        
        case getpassagespans: Operation.GetPassageSpans => Json.obj("GetPassageSpans" -> Operation.GetPassageSpans_JsonCodec.instance.encode(ctx, getpassagespans))
        
        case previewownerreindex: Operation.PreviewOwnerReindex => Json.obj("PreviewOwnerReindex" -> Operation.PreviewOwnerReindex_JsonCodec.instance.encode(ctx, previewownerreindex))
        
        case applyownerreindex: Operation.ApplyOwnerReindex => Json.obj("ApplyOwnerReindex" -> Operation.ApplyOwnerReindex_JsonCodec.instance.encode(ctx, applyownerreindex))
        
        case getreindexstatus: Operation.GetReindexStatus => Json.obj("GetReindexStatus" -> Operation.GetReindexStatus_JsonCodec.instance.encode(ctx, getreindexstatus))
        
        case mcptesttools: Operation.McpTestTools => Json.obj("McpTestTools" -> Operation.McpTestTools_JsonCodec.instance.encode(ctx, mcptesttools))
        
        case startmcptest: Operation.StartMcpTest => Json.obj("StartMcpTest" -> Operation.StartMcpTest_JsonCodec.instance.encode(ctx, startmcptest))
        
        case readmcptest: Operation.ReadMcpTest => Json.obj("ReadMcpTest" -> Operation.ReadMcpTest_JsonCodec.instance.encode(ctx, readmcptest))
        
        case cancelmcptest: Operation.CancelMcpTest => Json.obj("CancelMcpTest" -> Operation.CancelMcpTest_JsonCodec.instance.encode(ctx, cancelmcptest))
        
        case activityclaimordersummary: Operation.ActivityClaimOrderSummary => Json.obj("ActivityClaimOrderSummary" -> Operation.ActivityClaimOrderSummary_JsonCodec.instance.encode(ctx, activityclaimordersummary))
        
        case activityclaimorderjobs: Operation.ActivityClaimOrderJobs => Json.obj("ActivityClaimOrderJobs" -> Operation.ActivityClaimOrderJobs_JsonCodec.instance.encode(ctx, activityclaimorderjobs))
        
        case scopedsearch: Operation.ScopedSearch => Json.obj("ScopedSearch" -> Operation.ScopedSearch_JsonCodec.instance.encode(ctx, scopedsearch))
        
        case scopedfacets: Operation.ScopedFacets => Json.obj("ScopedFacets" -> Operation.ScopedFacets_JsonCodec.instance.encode(ctx, scopedfacets))
        
        case previewmassretry: Operation.PreviewMassRetry => Json.obj("PreviewMassRetry" -> Operation.PreviewMassRetry_JsonCodec.instance.encode(ctx, previewmassretry))
        
        case applymassretry: Operation.ApplyMassRetry => Json.obj("ApplyMassRetry" -> Operation.ApplyMassRetry_JsonCodec.instance.encode(ctx, applymassretry))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Hello" =>
                  Operation.Hello_JsonCodec.instance.decode(ctx, json)
                
                case "Ping" =>
                  Operation.Ping_JsonCodec.instance.decode(ctx, json)
                
                case "Pong" =>
                  Operation.Pong_JsonCodec.instance.decode(ctx, json)
                
                case "Whoami" =>
                  Operation.Whoami_JsonCodec.instance.decode(ctx, json)
                
                case "Search" =>
                  Operation.Search_JsonCodec.instance.decode(ctx, json)
                
                case "GetSession" =>
                  Operation.GetSession_JsonCodec.instance.decode(ctx, json)
                
                case "GetChunks" =>
                  Operation.GetChunks_JsonCodec.instance.decode(ctx, json)
                
                case "GetMessages" =>
                  Operation.GetMessages_JsonCodec.instance.decode(ctx, json)
                
                case "SearchSessionMessages" =>
                  Operation.SearchSessionMessages_JsonCodec.instance.decode(ctx, json)
                
                case "ReadMessageContext" =>
                  Operation.ReadMessageContext_JsonCodec.instance.decode(ctx, json)
                
                case "GetRaw" =>
                  Operation.GetRaw_JsonCodec.instance.decode(ctx, json)
                
                case "Related" =>
                  Operation.Related_JsonCodec.instance.decode(ctx, json)
                
                case "Facets" =>
                  Operation.Facets_JsonCodec.instance.decode(ctx, json)
                
                case "CollectionStatus" =>
                  Operation.CollectionStatus_JsonCodec.instance.decode(ctx, json)
                
                case "IngestStatus" =>
                  Operation.IngestStatus_JsonCodec.instance.decode(ctx, json)
                
                case "RetryJob" =>
                  Operation.RetryJob_JsonCodec.instance.decode(ctx, json)
                
                case "ListTokens" =>
                  Operation.ListTokens_JsonCodec.instance.decode(ctx, json)
                
                case "MintToken" =>
                  Operation.MintToken_JsonCodec.instance.decode(ctx, json)
                
                case "RevokeToken" =>
                  Operation.RevokeToken_JsonCodec.instance.decode(ctx, json)
                
                case "ListGroups" =>
                  Operation.ListGroups_JsonCodec.instance.decode(ctx, json)
                
                case "CreateGroup" =>
                  Operation.CreateGroup_JsonCodec.instance.decode(ctx, json)
                
                case "Invite" =>
                  Operation.Invite_JsonCodec.instance.decode(ctx, json)
                
                case "AcceptInvite" =>
                  Operation.AcceptInvite_JsonCodec.instance.decode(ctx, json)
                
                case "RemoveMember" =>
                  Operation.RemoveMember_JsonCodec.instance.decode(ctx, json)
                
                case "LeaveGroup" =>
                  Operation.LeaveGroup_JsonCodec.instance.decode(ctx, json)
                
                case "DeleteGroup" =>
                  Operation.DeleteGroup_JsonCodec.instance.decode(ctx, json)
                
                case "Receipt" =>
                  Operation.Receipt_JsonCodec.instance.decode(ctx, json)
                
                case "Purge" =>
                  Operation.Purge_JsonCodec.instance.decode(ctx, json)
                
                case "Logout" =>
                  Operation.Logout_JsonCodec.instance.decode(ctx, json)
                
                case "Archive" =>
                  Operation.Archive_JsonCodec.instance.decode(ctx, json)
                
                case "ArchiveSearch" =>
                  Operation.ArchiveSearch_JsonCodec.instance.decode(ctx, json)
                
                case "Activity" =>
                  Operation.Activity_JsonCodec.instance.decode(ctx, json)
                
                case "ActivityJobs" =>
                  Operation.ActivityJobs_JsonCodec.instance.decode(ctx, json)
                
                case "LocateMessage" =>
                  Operation.LocateMessage_JsonCodec.instance.decode(ctx, json)
                
                case "PreviewRetryFailed" =>
                  Operation.PreviewRetryFailed_JsonCodec.instance.decode(ctx, json)
                
                case "ApplyRetryFailed" =>
                  Operation.ApplyRetryFailed_JsonCodec.instance.decode(ctx, json)
                
                case "ExpressionHints" =>
                  Operation.ExpressionHints_JsonCodec.instance.decode(ctx, json)
                
                case "ModelUsage" =>
                  Operation.ModelUsage_JsonCodec.instance.decode(ctx, json)
                
                case "GetPassages" =>
                  Operation.GetPassages_JsonCodec.instance.decode(ctx, json)
                
                case "GetPassageSpans" =>
                  Operation.GetPassageSpans_JsonCodec.instance.decode(ctx, json)
                
                case "PreviewOwnerReindex" =>
                  Operation.PreviewOwnerReindex_JsonCodec.instance.decode(ctx, json)
                
                case "ApplyOwnerReindex" =>
                  Operation.ApplyOwnerReindex_JsonCodec.instance.decode(ctx, json)
                
                case "GetReindexStatus" =>
                  Operation.GetReindexStatus_JsonCodec.instance.decode(ctx, json)
                
                case "McpTestTools" =>
                  Operation.McpTestTools_JsonCodec.instance.decode(ctx, json)
                
                case "StartMcpTest" =>
                  Operation.StartMcpTest_JsonCodec.instance.decode(ctx, json)
                
                case "ReadMcpTest" =>
                  Operation.ReadMcpTest_JsonCodec.instance.decode(ctx, json)
                
                case "CancelMcpTest" =>
                  Operation.CancelMcpTest_JsonCodec.instance.decode(ctx, json)
                
                case "ActivityClaimOrderSummary" =>
                  Operation.ActivityClaimOrderSummary_JsonCodec.instance.decode(ctx, json)
                
                case "ActivityClaimOrderJobs" =>
                  Operation.ActivityClaimOrderJobs_JsonCodec.instance.decode(ctx, json)
                
                case "ScopedSearch" =>
                  Operation.ScopedSearch_JsonCodec.instance.decode(ctx, json)
                
                case "ScopedFacets" =>
                  Operation.ScopedFacets_JsonCodec.instance.decode(ctx, json)
                
                case "PreviewMassRetry" =>
                  Operation.PreviewMassRetry_JsonCodec.instance.decode(ctx, json)
                
                case "ApplyMassRetry" =>
                  Operation.ApplyMassRetry_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Operation: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Operation: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Operation: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Operation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Operation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Operation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation]] = Lazy(Operation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Operation] = LazyInstance.value
  }
  
  
  object Operation_UEBACodec extends BaboonBinCodec.BaseGenerated[Operation, BaboonBinCodec[Operation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case hello: Operation.Hello => writer.writeByte(0)
          Operation.Hello_UEBACodec.instance.encode(ctx, writer, hello)
        case ping: Operation.Ping => writer.writeByte(1)
          Operation.Ping_UEBACodec.instance.encode(ctx, writer, ping)
        case pong: Operation.Pong => writer.writeByte(2)
          Operation.Pong_UEBACodec.instance.encode(ctx, writer, pong)
        case whoami: Operation.Whoami => writer.writeByte(3)
          Operation.Whoami_UEBACodec.instance.encode(ctx, writer, whoami)
        case search: Operation.Search => writer.writeByte(4)
          Operation.Search_UEBACodec.instance.encode(ctx, writer, search)
        case getsession: Operation.GetSession => writer.writeByte(5)
          Operation.GetSession_UEBACodec.instance.encode(ctx, writer, getsession)
        case getchunks: Operation.GetChunks => writer.writeByte(6)
          Operation.GetChunks_UEBACodec.instance.encode(ctx, writer, getchunks)
        case getmessages: Operation.GetMessages => writer.writeByte(7)
          Operation.GetMessages_UEBACodec.instance.encode(ctx, writer, getmessages)
        case searchsessionmessages: Operation.SearchSessionMessages => writer.writeByte(8)
          Operation.SearchSessionMessages_UEBACodec.instance.encode(ctx, writer, searchsessionmessages)
        case readmessagecontext: Operation.ReadMessageContext => writer.writeByte(9)
          Operation.ReadMessageContext_UEBACodec.instance.encode(ctx, writer, readmessagecontext)
        case getraw: Operation.GetRaw => writer.writeByte(10)
          Operation.GetRaw_UEBACodec.instance.encode(ctx, writer, getraw)
        case related: Operation.Related => writer.writeByte(11)
          Operation.Related_UEBACodec.instance.encode(ctx, writer, related)
        case facets: Operation.Facets => writer.writeByte(12)
          Operation.Facets_UEBACodec.instance.encode(ctx, writer, facets)
        case collectionstatus: Operation.CollectionStatus => writer.writeByte(13)
          Operation.CollectionStatus_UEBACodec.instance.encode(ctx, writer, collectionstatus)
        case ingeststatus: Operation.IngestStatus => writer.writeByte(14)
          Operation.IngestStatus_UEBACodec.instance.encode(ctx, writer, ingeststatus)
        case retryjob: Operation.RetryJob => writer.writeByte(15)
          Operation.RetryJob_UEBACodec.instance.encode(ctx, writer, retryjob)
        case listtokens: Operation.ListTokens => writer.writeByte(16)
          Operation.ListTokens_UEBACodec.instance.encode(ctx, writer, listtokens)
        case minttoken: Operation.MintToken => writer.writeByte(17)
          Operation.MintToken_UEBACodec.instance.encode(ctx, writer, minttoken)
        case revoketoken: Operation.RevokeToken => writer.writeByte(18)
          Operation.RevokeToken_UEBACodec.instance.encode(ctx, writer, revoketoken)
        case listgroups: Operation.ListGroups => writer.writeByte(19)
          Operation.ListGroups_UEBACodec.instance.encode(ctx, writer, listgroups)
        case creategroup: Operation.CreateGroup => writer.writeByte(20)
          Operation.CreateGroup_UEBACodec.instance.encode(ctx, writer, creategroup)
        case invite: Operation.Invite => writer.writeByte(21)
          Operation.Invite_UEBACodec.instance.encode(ctx, writer, invite)
        case acceptinvite: Operation.AcceptInvite => writer.writeByte(22)
          Operation.AcceptInvite_UEBACodec.instance.encode(ctx, writer, acceptinvite)
        case removemember: Operation.RemoveMember => writer.writeByte(23)
          Operation.RemoveMember_UEBACodec.instance.encode(ctx, writer, removemember)
        case leavegroup: Operation.LeaveGroup => writer.writeByte(24)
          Operation.LeaveGroup_UEBACodec.instance.encode(ctx, writer, leavegroup)
        case deletegroup: Operation.DeleteGroup => writer.writeByte(25)
          Operation.DeleteGroup_UEBACodec.instance.encode(ctx, writer, deletegroup)
        case receipt: Operation.Receipt => writer.writeByte(26)
          Operation.Receipt_UEBACodec.instance.encode(ctx, writer, receipt)
        case purge: Operation.Purge => writer.writeByte(27)
          Operation.Purge_UEBACodec.instance.encode(ctx, writer, purge)
        case logout: Operation.Logout => writer.writeByte(28)
          Operation.Logout_UEBACodec.instance.encode(ctx, writer, logout)
        case archive: Operation.Archive => writer.writeByte(29)
          Operation.Archive_UEBACodec.instance.encode(ctx, writer, archive)
        case archivesearch: Operation.ArchiveSearch => writer.writeByte(30)
          Operation.ArchiveSearch_UEBACodec.instance.encode(ctx, writer, archivesearch)
        case activity: Operation.Activity => writer.writeByte(31)
          Operation.Activity_UEBACodec.instance.encode(ctx, writer, activity)
        case activityjobs: Operation.ActivityJobs => writer.writeByte(32)
          Operation.ActivityJobs_UEBACodec.instance.encode(ctx, writer, activityjobs)
        case locatemessage: Operation.LocateMessage => writer.writeByte(33)
          Operation.LocateMessage_UEBACodec.instance.encode(ctx, writer, locatemessage)
        case previewretryfailed: Operation.PreviewRetryFailed => writer.writeByte(34)
          Operation.PreviewRetryFailed_UEBACodec.instance.encode(ctx, writer, previewretryfailed)
        case applyretryfailed: Operation.ApplyRetryFailed => writer.writeByte(35)
          Operation.ApplyRetryFailed_UEBACodec.instance.encode(ctx, writer, applyretryfailed)
        case expressionhints: Operation.ExpressionHints => writer.writeByte(36)
          Operation.ExpressionHints_UEBACodec.instance.encode(ctx, writer, expressionhints)
        case modelusage: Operation.ModelUsage => writer.writeByte(37)
          Operation.ModelUsage_UEBACodec.instance.encode(ctx, writer, modelusage)
        case getpassages: Operation.GetPassages => writer.writeByte(38)
          Operation.GetPassages_UEBACodec.instance.encode(ctx, writer, getpassages)
        case getpassagespans: Operation.GetPassageSpans => writer.writeByte(39)
          Operation.GetPassageSpans_UEBACodec.instance.encode(ctx, writer, getpassagespans)
        case previewownerreindex: Operation.PreviewOwnerReindex => writer.writeByte(40)
          Operation.PreviewOwnerReindex_UEBACodec.instance.encode(ctx, writer, previewownerreindex)
        case applyownerreindex: Operation.ApplyOwnerReindex => writer.writeByte(41)
          Operation.ApplyOwnerReindex_UEBACodec.instance.encode(ctx, writer, applyownerreindex)
        case getreindexstatus: Operation.GetReindexStatus => writer.writeByte(42)
          Operation.GetReindexStatus_UEBACodec.instance.encode(ctx, writer, getreindexstatus)
        case mcptesttools: Operation.McpTestTools => writer.writeByte(43)
          Operation.McpTestTools_UEBACodec.instance.encode(ctx, writer, mcptesttools)
        case startmcptest: Operation.StartMcpTest => writer.writeByte(44)
          Operation.StartMcpTest_UEBACodec.instance.encode(ctx, writer, startmcptest)
        case readmcptest: Operation.ReadMcpTest => writer.writeByte(45)
          Operation.ReadMcpTest_UEBACodec.instance.encode(ctx, writer, readmcptest)
        case cancelmcptest: Operation.CancelMcpTest => writer.writeByte(46)
          Operation.CancelMcpTest_UEBACodec.instance.encode(ctx, writer, cancelmcptest)
        case activityclaimordersummary: Operation.ActivityClaimOrderSummary => writer.writeByte(47)
          Operation.ActivityClaimOrderSummary_UEBACodec.instance.encode(ctx, writer, activityclaimordersummary)
        case activityclaimorderjobs: Operation.ActivityClaimOrderJobs => writer.writeByte(48)
          Operation.ActivityClaimOrderJobs_UEBACodec.instance.encode(ctx, writer, activityclaimorderjobs)
        case scopedsearch: Operation.ScopedSearch => writer.writeByte(49)
          Operation.ScopedSearch_UEBACodec.instance.encode(ctx, writer, scopedsearch)
        case scopedfacets: Operation.ScopedFacets => writer.writeByte(50)
          Operation.ScopedFacets_UEBACodec.instance.encode(ctx, writer, scopedfacets)
        case previewmassretry: Operation.PreviewMassRetry => writer.writeByte(51)
          Operation.PreviewMassRetry_UEBACodec.instance.encode(ctx, writer, previewmassretry)
        case applymassretry: Operation.ApplyMassRetry => writer.writeByte(52)
          Operation.ApplyMassRetry_UEBACodec.instance.encode(ctx, writer, applymassretry)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Operation.Hello_UEBACodec.instance.decode(ctx, wire)
        case 1 => Operation.Ping_UEBACodec.instance.decode(ctx, wire)
        case 2 => Operation.Pong_UEBACodec.instance.decode(ctx, wire)
        case 3 => Operation.Whoami_UEBACodec.instance.decode(ctx, wire)
        case 4 => Operation.Search_UEBACodec.instance.decode(ctx, wire)
        case 5 => Operation.GetSession_UEBACodec.instance.decode(ctx, wire)
        case 6 => Operation.GetChunks_UEBACodec.instance.decode(ctx, wire)
        case 7 => Operation.GetMessages_UEBACodec.instance.decode(ctx, wire)
        case 8 => Operation.SearchSessionMessages_UEBACodec.instance.decode(ctx, wire)
        case 9 => Operation.ReadMessageContext_UEBACodec.instance.decode(ctx, wire)
        case 10 => Operation.GetRaw_UEBACodec.instance.decode(ctx, wire)
        case 11 => Operation.Related_UEBACodec.instance.decode(ctx, wire)
        case 12 => Operation.Facets_UEBACodec.instance.decode(ctx, wire)
        case 13 => Operation.CollectionStatus_UEBACodec.instance.decode(ctx, wire)
        case 14 => Operation.IngestStatus_UEBACodec.instance.decode(ctx, wire)
        case 15 => Operation.RetryJob_UEBACodec.instance.decode(ctx, wire)
        case 16 => Operation.ListTokens_UEBACodec.instance.decode(ctx, wire)
        case 17 => Operation.MintToken_UEBACodec.instance.decode(ctx, wire)
        case 18 => Operation.RevokeToken_UEBACodec.instance.decode(ctx, wire)
        case 19 => Operation.ListGroups_UEBACodec.instance.decode(ctx, wire)
        case 20 => Operation.CreateGroup_UEBACodec.instance.decode(ctx, wire)
        case 21 => Operation.Invite_UEBACodec.instance.decode(ctx, wire)
        case 22 => Operation.AcceptInvite_UEBACodec.instance.decode(ctx, wire)
        case 23 => Operation.RemoveMember_UEBACodec.instance.decode(ctx, wire)
        case 24 => Operation.LeaveGroup_UEBACodec.instance.decode(ctx, wire)
        case 25 => Operation.DeleteGroup_UEBACodec.instance.decode(ctx, wire)
        case 26 => Operation.Receipt_UEBACodec.instance.decode(ctx, wire)
        case 27 => Operation.Purge_UEBACodec.instance.decode(ctx, wire)
        case 28 => Operation.Logout_UEBACodec.instance.decode(ctx, wire)
        case 29 => Operation.Archive_UEBACodec.instance.decode(ctx, wire)
        case 30 => Operation.ArchiveSearch_UEBACodec.instance.decode(ctx, wire)
        case 31 => Operation.Activity_UEBACodec.instance.decode(ctx, wire)
        case 32 => Operation.ActivityJobs_UEBACodec.instance.decode(ctx, wire)
        case 33 => Operation.LocateMessage_UEBACodec.instance.decode(ctx, wire)
        case 34 => Operation.PreviewRetryFailed_UEBACodec.instance.decode(ctx, wire)
        case 35 => Operation.ApplyRetryFailed_UEBACodec.instance.decode(ctx, wire)
        case 36 => Operation.ExpressionHints_UEBACodec.instance.decode(ctx, wire)
        case 37 => Operation.ModelUsage_UEBACodec.instance.decode(ctx, wire)
        case 38 => Operation.GetPassages_UEBACodec.instance.decode(ctx, wire)
        case 39 => Operation.GetPassageSpans_UEBACodec.instance.decode(ctx, wire)
        case 40 => Operation.PreviewOwnerReindex_UEBACodec.instance.decode(ctx, wire)
        case 41 => Operation.ApplyOwnerReindex_UEBACodec.instance.decode(ctx, wire)
        case 42 => Operation.GetReindexStatus_UEBACodec.instance.decode(ctx, wire)
        case 43 => Operation.McpTestTools_UEBACodec.instance.decode(ctx, wire)
        case 44 => Operation.StartMcpTest_UEBACodec.instance.decode(ctx, wire)
        case 45 => Operation.ReadMcpTest_UEBACodec.instance.decode(ctx, wire)
        case 46 => Operation.CancelMcpTest_UEBACodec.instance.decode(ctx, wire)
        case 47 => Operation.ActivityClaimOrderSummary_UEBACodec.instance.decode(ctx, wire)
        case 48 => Operation.ActivityClaimOrderJobs_UEBACodec.instance.decode(ctx, wire)
        case 49 => Operation.ScopedSearch_UEBACodec.instance.decode(ctx, wire)
        case 50 => Operation.ScopedFacets_UEBACodec.instance.decode(ctx, wire)
        case 51 => Operation.PreviewMassRetry_UEBACodec.instance.decode(ctx, wire)
        case 52 => Operation.ApplyMassRetry_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Operation: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Operation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Operation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Operation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation]] = Lazy(Operation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Operation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Operation] = LazyInstance.value
  }
}