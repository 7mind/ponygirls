import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}

import java.io.ByteArrayOutputStream

package reins.api {
  sealed trait Result extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Result.baboonDomainVersion
    override def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Result.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Result.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Result.baboonMinReaderVersions
  }
  
  object Result {
    final case class Page(
      items: List[Summary],
      nextOffset: Option[Int]
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Page.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Page.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Page.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Page.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Page.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Page.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Page.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Page.baboonAdtType
    }
    
    object Page {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Page"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Page] = Result.Page_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Page] = Result.Page_UEBACodec.instance
    }
    
    object Page_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Page, BaboonJsonCodec[Result.Page]] {
      def encode(ctx: BaboonCodecContext, value: Result.Page): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "items" -> Json.fromValues(value.items.map(e => Summary_JsonCodec.instance.encode(ctx, e))),
          "nextOffset" -> value.nextOffset.map(v => Json.fromInt(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Page] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              items <- getField(jsonObject, "items").flatMap(v => decodeList(Summary_JsonCodec.circeDecoder)(v.hcursor))
              nextOffset <- getField(jsonObject, "nextOffset").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            } yield Result.Page(items,nextOffset)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Page: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Page.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Page.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Page.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Page.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Page.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Page]] = Lazy(Result.Page_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Page]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Page] = LazyInstance.value
    }
    
    
    object Page_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Page, BaboonBinCodec[Result.Page]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Page): Unit = {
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
                // items: #lst[reins.api/:#Summary]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.items.size)
                value.items.foreach {
                  i =>
                    Summary_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // nextOffset: #opt[#i32]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.nextOffset.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  fakeWriter.writeInt(value.nextOffset.get)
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
          writer.writeInt(value.items.size)
          value.items.foreach {
            i =>
              Summary_UEBACodec.instance.encode(ctx, writer, i)
          }
          if (value.nextOffset.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            writer.writeInt(value.nextOffset.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Page] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Page(
              items = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Summary_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              nextOffset = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // items: #lst[reins.api/:#Summary]
        // nextOffset: #opt[#i32]
        2
      }
    
      def baboonDomainVersion: String = Result.Page.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Page.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Page.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Page.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Page.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Page]] = Lazy(Result.Page_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Page]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Page] = LazyInstance.value
    }
         
    
    final case class Detail(
      item: Item
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Detail.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Detail.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Detail.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Detail.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Detail.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Detail.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Detail.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Detail.baboonAdtType
    }
    
    object Detail {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Detail"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Detail] = Result.Detail_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Detail] = Result.Detail_UEBACodec.instance
    }
    
    object Detail_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Detail, BaboonJsonCodec[Result.Detail]] {
      def encode(ctx: BaboonCodecContext, value: Result.Detail): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "item" -> Item_JsonCodec.instance.encode(ctx, value.item)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Detail] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              item <- getField(jsonObject, "item").flatMap(v => Item_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Detail(item)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Detail: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Detail.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Detail.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Detail.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Detail.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Detail.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Detail]] = Lazy(Result.Detail_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Detail]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Detail] = LazyInstance.value
    }
    
    
    object Detail_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Detail, BaboonBinCodec[Result.Detail]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Detail): Unit = {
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
                // item: reins.api/:#Item
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Item_UEBACodec.instance.encode(ctx, fakeWriter, value.item)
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
          Item_UEBACodec.instance.encode(ctx, writer, value.item)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Detail] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Detail(
              item = Item_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // item: reins.api/:#Item
        1
      }
    
      def baboonDomainVersion: String = Result.Detail.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Detail.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Detail.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Detail.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Detail.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Detail]] = Lazy(Result.Detail_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Detail]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Detail] = LazyInstance.value
    }
         
    
    final case class Saved(
      id: String,
      revision: Int
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Saved.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Saved.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Saved.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Saved.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Saved.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Saved.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Saved.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Saved.baboonAdtType
    }
    
    object Saved {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Saved"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Saved] = Result.Saved_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Saved] = Result.Saved_UEBACodec.instance
    }
    
    object Saved_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Saved, BaboonJsonCodec[Result.Saved]] {
      def encode(ctx: BaboonCodecContext, value: Result.Saved): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "id" -> Json.fromString(value.id),
          "revision" -> Json.fromInt(value.revision)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Saved] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
              revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Result.Saved(id,revision)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Saved: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Saved.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Saved.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Saved.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Saved.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Saved.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Saved]] = Lazy(Result.Saved_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Saved]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Saved] = LazyInstance.value
    }
    
    
    object Saved_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Saved, BaboonBinCodec[Result.Saved]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Saved): Unit = {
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
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Saved] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Saved(
              id = _root_.ponygirls.wire.Ueba.string(wire),
              revision = wire.readInt()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // id: #str
        1
      }
    
      def baboonDomainVersion: String = Result.Saved.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Saved.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Saved.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Saved.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Saved.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Saved]] = Lazy(Result.Saved_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Saved]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Saved] = LazyInstance.value
    }
         
    
    final case class Submitted(
      busy: Boolean
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Submitted.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Submitted.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Submitted.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Submitted.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Submitted.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Submitted.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Submitted.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Submitted.baboonAdtType
    }
    
    object Submitted {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Submitted"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Submitted] = Result.Submitted_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Submitted] = Result.Submitted_UEBACodec.instance
    }
    
    object Submitted_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Submitted, BaboonJsonCodec[Result.Submitted]] {
      def encode(ctx: BaboonCodecContext, value: Result.Submitted): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "busy" -> Json.fromBoolean(value.busy)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Submitted] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              busy <- getField(jsonObject, "busy").flatMap(v => decodeBoolean(v.hcursor))
            } yield Result.Submitted(busy)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Submitted: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Submitted.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Submitted.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Submitted.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Submitted.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Submitted.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Submitted]] = Lazy(Result.Submitted_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Submitted]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Submitted] = LazyInstance.value
    }
    
    
    object Submitted_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Submitted, BaboonBinCodec[Result.Submitted]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Submitted): Unit = {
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
                // busy: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.busy)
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
          writer.writeBoolean(value.busy)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Submitted] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Submitted(
              busy = _root_.ponygirls.wire.Ueba.flag(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Result.Submitted.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Submitted.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Submitted.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Submitted.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Submitted.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Submitted]] = Lazy(Result.Submitted_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Submitted]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Submitted] = LazyInstance.value
    }
         
    
    final case class Renamed(
      name: String
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Renamed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Renamed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Renamed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Renamed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Renamed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Renamed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Renamed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Renamed.baboonAdtType
    }
    
    object Renamed {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Renamed"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Renamed] = Result.Renamed_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Renamed] = Result.Renamed_UEBACodec.instance
    }
    
    object Renamed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Renamed, BaboonJsonCodec[Result.Renamed]] {
      def encode(ctx: BaboonCodecContext, value: Result.Renamed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "name" -> Json.fromString(value.name)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Renamed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            } yield Result.Renamed(name)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Renamed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Renamed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Renamed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Renamed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Renamed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Renamed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Renamed]] = Lazy(Result.Renamed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Renamed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Renamed] = LazyInstance.value
    }
    
    
    object Renamed_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Renamed, BaboonBinCodec[Result.Renamed]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Renamed): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Renamed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Renamed(
              name = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // name: #str
        1
      }
    
      def baboonDomainVersion: String = Result.Renamed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Renamed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Renamed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Renamed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Renamed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Renamed]] = Lazy(Result.Renamed_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Renamed]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Renamed] = LazyInstance.value
    }
         
    
    final case class Refused(
      code: Failure
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Refused.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Refused.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Refused.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Refused.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Refused.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Refused.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Refused.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Refused.baboonAdtType
    }
    
    object Refused {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Refused"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Refused] = Result.Refused_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Result.Refused] = Result.Refused_UEBACodec.instance
    }
    
    object Refused_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Refused, BaboonJsonCodec[Result.Refused]] {
      def encode(ctx: BaboonCodecContext, value: Result.Refused): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "code" -> Failure_JsonCodec.instance.encode(ctx, value.code)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Refused] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              code <- getField(jsonObject, "code").flatMap(v => Failure_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Refused(code)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Refused: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Refused.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Refused.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Refused.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Refused.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Refused.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Refused]] = Lazy(Result.Refused_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Refused]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Refused] = LazyInstance.value
    }
    
    
    object Refused_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Result.Refused, BaboonBinCodec[Result.Refused]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result.Refused): Unit = {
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
                // code: reins.api/:#Failure
                val before = writeMemoryStream.size()
                Failure_UEBACodec.instance.encode(ctx, fakeWriter, value.code)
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
          Failure_UEBACodec.instance.encode(ctx, writer, value.code)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result.Refused] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Result.Refused(
              code = Failure_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = Result.Refused.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Refused.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Refused.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Refused.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Refused.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result.Refused]] = Lazy(Result.Refused_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Result.Refused]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Result.Refused] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Result"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Result] = Result_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Result] = Result_UEBACodec.instance
  }
  
  object Result_JsonCodec extends BaboonJsonCodec.BaseGenerated[Result, BaboonJsonCodec[Result]] {
    def encode(ctx: BaboonCodecContext, value: Result): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case page: Result.Page => Json.obj("Page" -> Result.Page_JsonCodec.instance.encode(ctx, page))
        
        case detail: Result.Detail => Json.obj("Detail" -> Result.Detail_JsonCodec.instance.encode(ctx, detail))
        
        case saved: Result.Saved => Json.obj("Saved" -> Result.Saved_JsonCodec.instance.encode(ctx, saved))
        
        case submitted: Result.Submitted => Json.obj("Submitted" -> Result.Submitted_JsonCodec.instance.encode(ctx, submitted))
        
        case renamed: Result.Renamed => Json.obj("Renamed" -> Result.Renamed_JsonCodec.instance.encode(ctx, renamed))
        
        case refused: Result.Refused => Json.obj("Refused" -> Result.Refused_JsonCodec.instance.encode(ctx, refused))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Page" =>
                  Result.Page_JsonCodec.instance.decode(ctx, json)
                
                case "Detail" =>
                  Result.Detail_JsonCodec.instance.decode(ctx, json)
                
                case "Saved" =>
                  Result.Saved_JsonCodec.instance.decode(ctx, json)
                
                case "Submitted" =>
                  Result.Submitted_JsonCodec.instance.decode(ctx, json)
                
                case "Renamed" =>
                  Result.Renamed_JsonCodec.instance.decode(ctx, json)
                
                case "Refused" =>
                  Result.Refused_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Result.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result]] = Lazy(Result_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Result]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Result] = LazyInstance.value
  }
  
  
  object Result_UEBACodec extends BaboonBinCodec.BaseGenerated[Result, BaboonBinCodec[Result]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Result): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case page: Result.Page => writer.writeByte(0)
          Result.Page_UEBACodec.instance.encode(ctx, writer, page)
        case detail: Result.Detail => writer.writeByte(1)
          Result.Detail_UEBACodec.instance.encode(ctx, writer, detail)
        case saved: Result.Saved => writer.writeByte(2)
          Result.Saved_UEBACodec.instance.encode(ctx, writer, saved)
        case submitted: Result.Submitted => writer.writeByte(3)
          Result.Submitted_UEBACodec.instance.encode(ctx, writer, submitted)
        case renamed: Result.Renamed => writer.writeByte(4)
          Result.Renamed_UEBACodec.instance.encode(ctx, writer, renamed)
        case refused: Result.Refused => writer.writeByte(5)
          Result.Refused_UEBACodec.instance.encode(ctx, writer, refused)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Result] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Result.Page_UEBACodec.instance.decode(ctx, wire)
        case 1 => Result.Detail_UEBACodec.instance.decode(ctx, wire)
        case 2 => Result.Saved_UEBACodec.instance.decode(ctx, wire)
        case 3 => Result.Submitted_UEBACodec.instance.decode(ctx, wire)
        case 4 => Result.Renamed_UEBACodec.instance.decode(ctx, wire)
        case 5 => Result.Refused_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Result: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Result.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Result]] = Lazy(Result_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Result]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Result] = LazyInstance.value
  }
}