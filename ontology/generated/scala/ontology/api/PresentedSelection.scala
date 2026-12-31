import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package ontology.api {
  sealed trait PresentedSelection extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PresentedSelection.baboonDomainVersion
    override def baboonDomainIdentifier: String = PresentedSelection.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PresentedSelection.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PresentedSelection.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PresentedSelection.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PresentedSelection.baboonMinReaderVersions
  }
  
  object PresentedSelection {
    final case class Whole(
      target: Ref
    ) extends PresentedSelection with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = PresentedSelection.Whole.baboonDomainVersion
      override def baboonDomainIdentifier: String = PresentedSelection.Whole.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = PresentedSelection.Whole.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = PresentedSelection.Whole.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = PresentedSelection.Whole.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = PresentedSelection.Whole.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = PresentedSelection.Whole.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.Whole.baboonAdtType
    }
    
    object Whole {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#PresentedSelection]#Whole"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#PresentedSelection"
      def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.getClass
      def codecJson: BaboonJsonCodec[PresentedSelection.Whole] = PresentedSelection.Whole_JsonCodec.instance
      def codecUeba: BaboonBinCodec[PresentedSelection.Whole] = PresentedSelection.Whole_UEBACodec.instance
    }
    
    object Whole_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[PresentedSelection.Whole, BaboonJsonCodec[PresentedSelection.Whole]] {
      def encode(ctx: BaboonCodecContext, value: PresentedSelection.Whole): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "target" -> Ref_JsonCodec.instance.encode(ctx, value.target)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PresentedSelection.Whole] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              target <- getField(jsonObject, "target").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            } yield PresentedSelection.Whole(target)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Whole: object expected"))
        }
      }
    
      def baboonDomainVersion: String = PresentedSelection.Whole.baboonDomainVersion
      
      def baboonDomainIdentifier: String = PresentedSelection.Whole.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = PresentedSelection.Whole.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = PresentedSelection.Whole.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.Whole.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PresentedSelection.Whole]] = Lazy(PresentedSelection.Whole_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[PresentedSelection.Whole]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[PresentedSelection.Whole] = LazyInstance.value
    }
    
    
    object Whole_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[PresentedSelection.Whole, BaboonBinCodec[PresentedSelection.Whole]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PresentedSelection.Whole): Unit = {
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
                // target: ontology.api/:#Ref
                val before = writeMemoryStream.size()
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.target)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 21, "Invalid UEBA field length: " + length)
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
          Ref_UEBACodec.instance.encode(ctx, writer, value.target)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PresentedSelection.Whole] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            PresentedSelection.Whole(
              target = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = PresentedSelection.Whole.baboonDomainVersion
      
      def baboonDomainIdentifier: String = PresentedSelection.Whole.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = PresentedSelection.Whole.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = PresentedSelection.Whole.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.Whole.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PresentedSelection.Whole]] = Lazy(PresentedSelection.Whole_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[PresentedSelection.Whole]] = cachedLazyInstance
      override def instance: BaboonBinCodec[PresentedSelection.Whole] = LazyInstance.value
    }
         
    
    final case class Alternative(
      target: Ref,
      definition: Ref,
      index: Int,
      label: String
    ) extends PresentedSelection with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = PresentedSelection.Alternative.baboonDomainVersion
      override def baboonDomainIdentifier: String = PresentedSelection.Alternative.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = PresentedSelection.Alternative.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = PresentedSelection.Alternative.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = PresentedSelection.Alternative.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = PresentedSelection.Alternative.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = PresentedSelection.Alternative.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.Alternative.baboonAdtType
    }
    
    object Alternative {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#PresentedSelection]#Alternative"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#PresentedSelection"
      def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.getClass
      def codecJson: BaboonJsonCodec[PresentedSelection.Alternative] = PresentedSelection.Alternative_JsonCodec.instance
      def codecUeba: BaboonBinCodec[PresentedSelection.Alternative] = PresentedSelection.Alternative_UEBACodec.instance
    }
    
    object Alternative_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[PresentedSelection.Alternative, BaboonJsonCodec[PresentedSelection.Alternative]] {
      def encode(ctx: BaboonCodecContext, value: PresentedSelection.Alternative): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "target" -> Ref_JsonCodec.instance.encode(ctx, value.target),
          "definition" -> Ref_JsonCodec.instance.encode(ctx, value.definition),
          "index" -> Json.fromInt(value.index),
          "label" -> Json.fromString(value.label)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PresentedSelection.Alternative] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              target <- getField(jsonObject, "target").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
              definition <- getField(jsonObject, "definition").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
              index <- getField(jsonObject, "index").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            } yield PresentedSelection.Alternative(target,definition,index,label)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Alternative: object expected"))
        }
      }
    
      def baboonDomainVersion: String = PresentedSelection.Alternative.baboonDomainVersion
      
      def baboonDomainIdentifier: String = PresentedSelection.Alternative.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = PresentedSelection.Alternative.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = PresentedSelection.Alternative.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.Alternative.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PresentedSelection.Alternative]] = Lazy(PresentedSelection.Alternative_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[PresentedSelection.Alternative]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[PresentedSelection.Alternative] = LazyInstance.value
    }
    
    
    object Alternative_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[PresentedSelection.Alternative, BaboonBinCodec[PresentedSelection.Alternative]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PresentedSelection.Alternative): Unit = {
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
                // target: ontology.api/:#Ref
                val before = writeMemoryStream.size()
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.target)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 21, "Invalid UEBA field length: " + length)
              }
              {
                // definition: ontology.api/:#Ref
                val before = writeMemoryStream.size()
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.definition)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 21, "Invalid UEBA field length: " + length)
              }
              {
                // index: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.index)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // label: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.label)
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
          Ref_UEBACodec.instance.encode(ctx, writer, value.target)
          Ref_UEBACodec.instance.encode(ctx, writer, value.definition)
          writer.writeInt(value.index)
          BaboonBinTools.writeString(writer, value.label)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PresentedSelection.Alternative] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            PresentedSelection.Alternative(
              target = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
              definition = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
              index = wire.readInt(),
              label = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // label: #str
        1
      }
    
      def baboonDomainVersion: String = PresentedSelection.Alternative.baboonDomainVersion
      
      def baboonDomainIdentifier: String = PresentedSelection.Alternative.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = PresentedSelection.Alternative.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = PresentedSelection.Alternative.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = PresentedSelection.Alternative.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PresentedSelection.Alternative]] = Lazy(PresentedSelection.Alternative_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[PresentedSelection.Alternative]] = cachedLazyInstance
      override def instance: BaboonBinCodec[PresentedSelection.Alternative] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#PresentedSelection"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PresentedSelection] = PresentedSelection_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PresentedSelection] = PresentedSelection_UEBACodec.instance
  }
  
  object PresentedSelection_JsonCodec extends BaboonJsonCodec.BaseGenerated[PresentedSelection, BaboonJsonCodec[PresentedSelection]] {
    def encode(ctx: BaboonCodecContext, value: PresentedSelection): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case whole: PresentedSelection.Whole => Json.obj("Whole" -> PresentedSelection.Whole_JsonCodec.instance.encode(ctx, whole))
        
        case alternative: PresentedSelection.Alternative => Json.obj("Alternative" -> PresentedSelection.Alternative_JsonCodec.instance.encode(ctx, alternative))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PresentedSelection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Whole" =>
                  PresentedSelection.Whole_JsonCodec.instance.decode(ctx, json)
                
                case "Alternative" =>
                  PresentedSelection.Alternative_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to PresentedSelection: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to PresentedSelection: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to PresentedSelection: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PresentedSelection.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentedSelection.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentedSelection.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PresentedSelection]] = Lazy(PresentedSelection_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PresentedSelection]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PresentedSelection] = LazyInstance.value
  }
  
  
  object PresentedSelection_UEBACodec extends BaboonBinCodec.BaseGenerated[PresentedSelection, BaboonBinCodec[PresentedSelection]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PresentedSelection): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case whole: PresentedSelection.Whole => writer.writeByte(0)
          PresentedSelection.Whole_UEBACodec.instance.encode(ctx, writer, whole)
        case alternative: PresentedSelection.Alternative => writer.writeByte(1)
          PresentedSelection.Alternative_UEBACodec.instance.encode(ctx, writer, alternative)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PresentedSelection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => PresentedSelection.Whole_UEBACodec.instance.decode(ctx, wire)
        case 1 => PresentedSelection.Alternative_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to PresentedSelection: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = PresentedSelection.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentedSelection.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentedSelection.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PresentedSelection]] = Lazy(PresentedSelection_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PresentedSelection]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PresentedSelection] = LazyInstance.value
  }
}