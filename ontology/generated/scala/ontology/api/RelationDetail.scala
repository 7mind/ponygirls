import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString, decodeUUID}
import io.circe.Json

import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  sealed trait RelationDetail extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RelationDetail.baboonDomainVersion
    override def baboonDomainIdentifier: String = RelationDetail.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RelationDetail.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RelationDetail.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RelationDetail.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RelationDetail.baboonMinReaderVersions
  }
  
  object RelationDetail {
    final case class Empty(
      
    ) extends RelationDetail with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = RelationDetail.Empty.baboonDomainVersion
      override def baboonDomainIdentifier: String = RelationDetail.Empty.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = RelationDetail.Empty.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = RelationDetail.Empty.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = RelationDetail.Empty.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = RelationDetail.Empty.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = RelationDetail.Empty.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Empty.baboonAdtType
    }
    
    object Empty {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#RelationDetail]#Empty"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#RelationDetail"
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.getClass
      def codecJson: BaboonJsonCodec[RelationDetail.Empty] = RelationDetail.Empty_JsonCodec.instance
      def codecUeba: BaboonBinCodec[RelationDetail.Empty] = RelationDetail.Empty_UEBACodec.instance
    }
    
    object Empty_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[RelationDetail.Empty, BaboonJsonCodec[RelationDetail.Empty]] {
      def encode(ctx: BaboonCodecContext, value: RelationDetail.Empty): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail.Empty] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(RelationDetail.Empty())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Empty: object expected"))
        }
      }
    
      def baboonDomainVersion: String = RelationDetail.Empty.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Empty.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Empty.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Empty.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Empty.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Empty]] = Lazy(RelationDetail.Empty_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Empty]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[RelationDetail.Empty] = LazyInstance.value
    }
    
    
    object Empty_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[RelationDetail.Empty, BaboonBinCodec[RelationDetail.Empty]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail.Empty): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail.Empty] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            RelationDetail.Empty(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = RelationDetail.Empty.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Empty.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Empty.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Empty.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Empty.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail.Empty]] = Lazy(RelationDetail.Empty_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail.Empty]] = cachedLazyInstance
      override def instance: BaboonBinCodec[RelationDetail.Empty] = LazyInstance.value
    }
         
    
    final case class Dependency(
      gate: Gate,
      consumption: Consumption,
      event: Option[Ref],
      applicability: String
    ) extends RelationDetail with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = RelationDetail.Dependency.baboonDomainVersion
      override def baboonDomainIdentifier: String = RelationDetail.Dependency.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = RelationDetail.Dependency.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = RelationDetail.Dependency.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = RelationDetail.Dependency.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = RelationDetail.Dependency.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = RelationDetail.Dependency.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Dependency.baboonAdtType
    }
    
    object Dependency {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#RelationDetail]#Dependency"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#RelationDetail"
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.getClass
      def codecJson: BaboonJsonCodec[RelationDetail.Dependency] = RelationDetail.Dependency_JsonCodec.instance
      def codecUeba: BaboonBinCodec[RelationDetail.Dependency] = RelationDetail.Dependency_UEBACodec.instance
    }
    
    object Dependency_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[RelationDetail.Dependency, BaboonJsonCodec[RelationDetail.Dependency]] {
      def encode(ctx: BaboonCodecContext, value: RelationDetail.Dependency): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "gate" -> Gate_JsonCodec.instance.encode(ctx, value.gate),
          "consumption" -> Consumption_JsonCodec.instance.encode(ctx, value.consumption),
          "event" -> value.event.map(v => Ref_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "applicability" -> Json.fromString(value.applicability)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail.Dependency] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              gate <- getField(jsonObject, "gate").flatMap(v => Gate_JsonCodec.circeDecoder(v.hcursor))
              consumption <- getField(jsonObject, "consumption").flatMap(v => Consumption_JsonCodec.circeDecoder(v.hcursor))
              event <- getField(jsonObject, "event").flatMap(v => decodeOption(Ref_JsonCodec.circeDecoder)(v.hcursor))
              applicability <- getField(jsonObject, "applicability").flatMap(v => decodeString(v.hcursor))
            } yield RelationDetail.Dependency(gate,consumption,event,applicability)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Dependency: object expected"))
        }
      }
    
      def baboonDomainVersion: String = RelationDetail.Dependency.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Dependency.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Dependency.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Dependency.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Dependency.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Dependency]] = Lazy(RelationDetail.Dependency_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Dependency]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[RelationDetail.Dependency] = LazyInstance.value
    }
    
    
    object Dependency_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[RelationDetail.Dependency, BaboonBinCodec[RelationDetail.Dependency]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail.Dependency): Unit = {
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
                // gate: ontology.api/:#Gate
                val before = writeMemoryStream.size()
                Gate_UEBACodec.instance.encode(ctx, fakeWriter, value.gate)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // consumption: ontology.api/:#Consumption
                val before = writeMemoryStream.size()
                Consumption_UEBACodec.instance.encode(ctx, fakeWriter, value.consumption)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // event: #opt[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.event.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.event.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(22, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // applicability: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.applicability)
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
          Gate_UEBACodec.instance.encode(ctx, writer, value.gate)
          Consumption_UEBACodec.instance.encode(ctx, writer, value.consumption)
          if (value.event.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Ref_UEBACodec.instance.encode(ctx, writer, value.event.get)
          }
          BaboonBinTools.writeString(writer, value.applicability)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail.Dependency] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            RelationDetail.Dependency(
              gate = Gate_UEBACodec.instance.decode(ctx, wire).toTry.get,
              consumption = Consumption_UEBACodec.instance.decode(ctx, wire).toTry.get,
              event = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Ref_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              applicability = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // event: #opt[ontology.api/:#Ref]
        // applicability: #str
        2
      }
    
      def baboonDomainVersion: String = RelationDetail.Dependency.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Dependency.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Dependency.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Dependency.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Dependency.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail.Dependency]] = Lazy(RelationDetail.Dependency_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail.Dependency]] = cachedLazyInstance
      override def instance: BaboonBinCodec[RelationDetail.Dependency] = LazyInstance.value
    }
         
    
    final case class PlanRequirement(
      workContext: String
    ) extends RelationDetail with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = RelationDetail.PlanRequirement.baboonDomainVersion
      override def baboonDomainIdentifier: String = RelationDetail.PlanRequirement.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = RelationDetail.PlanRequirement.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = RelationDetail.PlanRequirement.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = RelationDetail.PlanRequirement.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = RelationDetail.PlanRequirement.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = RelationDetail.PlanRequirement.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.PlanRequirement.baboonAdtType
    }
    
    object PlanRequirement {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#RelationDetail]#PlanRequirement"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#RelationDetail"
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.getClass
      def codecJson: BaboonJsonCodec[RelationDetail.PlanRequirement] = RelationDetail.PlanRequirement_JsonCodec.instance
      def codecUeba: BaboonBinCodec[RelationDetail.PlanRequirement] = RelationDetail.PlanRequirement_UEBACodec.instance
    }
    
    object PlanRequirement_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[RelationDetail.PlanRequirement, BaboonJsonCodec[RelationDetail.PlanRequirement]] {
      def encode(ctx: BaboonCodecContext, value: RelationDetail.PlanRequirement): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "workContext" -> Json.fromString(value.workContext)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail.PlanRequirement] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              workContext <- getField(jsonObject, "workContext").flatMap(v => decodeString(v.hcursor))
            } yield RelationDetail.PlanRequirement(workContext)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to PlanRequirement: object expected"))
        }
      }
    
      def baboonDomainVersion: String = RelationDetail.PlanRequirement.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.PlanRequirement.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.PlanRequirement.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.PlanRequirement.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.PlanRequirement.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail.PlanRequirement]] = Lazy(RelationDetail.PlanRequirement_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail.PlanRequirement]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[RelationDetail.PlanRequirement] = LazyInstance.value
    }
    
    
    object PlanRequirement_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[RelationDetail.PlanRequirement, BaboonBinCodec[RelationDetail.PlanRequirement]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail.PlanRequirement): Unit = {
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
                // workContext: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.workContext)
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
          BaboonBinTools.writeString(writer, value.workContext)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail.PlanRequirement] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            RelationDetail.PlanRequirement(
              workContext = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // workContext: #str
        1
      }
    
      def baboonDomainVersion: String = RelationDetail.PlanRequirement.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.PlanRequirement.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.PlanRequirement.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.PlanRequirement.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.PlanRequirement.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail.PlanRequirement]] = Lazy(RelationDetail.PlanRequirement_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail.PlanRequirement]] = cachedLazyInstance
      override def instance: BaboonBinCodec[RelationDetail.PlanRequirement] = LazyInstance.value
    }
         
    
    final case class Decomposition(
      grouping: Grouping
    ) extends RelationDetail with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = RelationDetail.Decomposition.baboonDomainVersion
      override def baboonDomainIdentifier: String = RelationDetail.Decomposition.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = RelationDetail.Decomposition.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = RelationDetail.Decomposition.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = RelationDetail.Decomposition.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = RelationDetail.Decomposition.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = RelationDetail.Decomposition.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Decomposition.baboonAdtType
    }
    
    object Decomposition {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#RelationDetail]#Decomposition"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#RelationDetail"
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.getClass
      def codecJson: BaboonJsonCodec[RelationDetail.Decomposition] = RelationDetail.Decomposition_JsonCodec.instance
      def codecUeba: BaboonBinCodec[RelationDetail.Decomposition] = RelationDetail.Decomposition_UEBACodec.instance
    }
    
    object Decomposition_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[RelationDetail.Decomposition, BaboonJsonCodec[RelationDetail.Decomposition]] {
      def encode(ctx: BaboonCodecContext, value: RelationDetail.Decomposition): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "grouping" -> Grouping_JsonCodec.instance.encode(ctx, value.grouping)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail.Decomposition] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              grouping <- getField(jsonObject, "grouping").flatMap(v => Grouping_JsonCodec.circeDecoder(v.hcursor))
            } yield RelationDetail.Decomposition(grouping)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Decomposition: object expected"))
        }
      }
    
      def baboonDomainVersion: String = RelationDetail.Decomposition.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Decomposition.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Decomposition.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Decomposition.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Decomposition.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Decomposition]] = Lazy(RelationDetail.Decomposition_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Decomposition]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[RelationDetail.Decomposition] = LazyInstance.value
    }
    
    
    object Decomposition_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[RelationDetail.Decomposition, BaboonBinCodec[RelationDetail.Decomposition]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail.Decomposition): Unit = {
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
                // grouping: ontology.api/:#Grouping
                val before = writeMemoryStream.size()
                Grouping_UEBACodec.instance.encode(ctx, fakeWriter, value.grouping)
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
          Grouping_UEBACodec.instance.encode(ctx, writer, value.grouping)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail.Decomposition] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            RelationDetail.Decomposition(
              grouping = Grouping_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = RelationDetail.Decomposition.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Decomposition.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Decomposition.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Decomposition.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Decomposition.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail.Decomposition]] = Lazy(RelationDetail.Decomposition_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail.Decomposition]] = cachedLazyInstance
      override def instance: BaboonBinCodec[RelationDetail.Decomposition] = LazyInstance.value
    }
         
    
    final case class Delegation(
      actors: List[String],
      operations: List[String],
      outcomes: List[Ref]
    ) extends RelationDetail with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = RelationDetail.Delegation.baboonDomainVersion
      override def baboonDomainIdentifier: String = RelationDetail.Delegation.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = RelationDetail.Delegation.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = RelationDetail.Delegation.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = RelationDetail.Delegation.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = RelationDetail.Delegation.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = RelationDetail.Delegation.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Delegation.baboonAdtType
    }
    
    object Delegation {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#RelationDetail]#Delegation"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#RelationDetail"
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.getClass
      def codecJson: BaboonJsonCodec[RelationDetail.Delegation] = RelationDetail.Delegation_JsonCodec.instance
      def codecUeba: BaboonBinCodec[RelationDetail.Delegation] = RelationDetail.Delegation_UEBACodec.instance
    }
    
    object Delegation_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[RelationDetail.Delegation, BaboonJsonCodec[RelationDetail.Delegation]] {
      def encode(ctx: BaboonCodecContext, value: RelationDetail.Delegation): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "actors" -> Json.fromValues(value.actors.map(e => Json.fromString(e))),
          "operations" -> Json.fromValues(value.operations.map(e => Json.fromString(e))),
          "outcomes" -> Json.fromValues(value.outcomes.map(e => Ref_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail.Delegation] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              actors <- getField(jsonObject, "actors").flatMap(v => decodeList(decodeString)(v.hcursor))
              operations <- getField(jsonObject, "operations").flatMap(v => decodeList(decodeString)(v.hcursor))
              outcomes <- getField(jsonObject, "outcomes").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            } yield RelationDetail.Delegation(actors,operations,outcomes)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Delegation: object expected"))
        }
      }
    
      def baboonDomainVersion: String = RelationDetail.Delegation.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Delegation.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Delegation.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Delegation.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Delegation.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Delegation]] = Lazy(RelationDetail.Delegation_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Delegation]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[RelationDetail.Delegation] = LazyInstance.value
    }
    
    
    object Delegation_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[RelationDetail.Delegation, BaboonBinCodec[RelationDetail.Delegation]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail.Delegation): Unit = {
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
                // actors: #lst[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.actors.size)
                value.actors.foreach {
                  i =>
                    BaboonBinTools.writeString(fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // operations: #lst[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.operations.size)
                value.operations.foreach {
                  i =>
                    BaboonBinTools.writeString(fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // outcomes: #lst[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.outcomes.size)
                value.outcomes.foreach {
                  i =>
                    Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          writer.writeInt(value.actors.size)
          value.actors.foreach {
            i =>
              BaboonBinTools.writeString(writer, i)
          }
          writer.writeInt(value.operations.size)
          value.operations.foreach {
            i =>
              BaboonBinTools.writeString(writer, i)
          }
          writer.writeInt(value.outcomes.size)
          value.outcomes.foreach {
            i =>
              Ref_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail.Delegation] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            RelationDetail.Delegation(
              actors = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
              operations = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
              outcomes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // actors: #lst[#str]
        // operations: #lst[#str]
        // outcomes: #lst[ontology.api/:#Ref]
        3
      }
    
      def baboonDomainVersion: String = RelationDetail.Delegation.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Delegation.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Delegation.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Delegation.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Delegation.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail.Delegation]] = Lazy(RelationDetail.Delegation_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail.Delegation]] = cachedLazyInstance
      override def instance: BaboonBinCodec[RelationDetail.Delegation] = LazyInstance.value
    }
         
    
    final case class Adoption(
      presentationId: UUID,
      origin: AdoptionOrigin,
      response: Ref,
      selection: PresentedSelection
    ) extends RelationDetail with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = RelationDetail.Adoption.baboonDomainVersion
      override def baboonDomainIdentifier: String = RelationDetail.Adoption.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = RelationDetail.Adoption.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = RelationDetail.Adoption.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = RelationDetail.Adoption.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = RelationDetail.Adoption.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = RelationDetail.Adoption.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Adoption.baboonAdtType
    }
    
    object Adoption {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#RelationDetail]#Adoption"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#RelationDetail"
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.getClass
      def codecJson: BaboonJsonCodec[RelationDetail.Adoption] = RelationDetail.Adoption_JsonCodec.instance
      def codecUeba: BaboonBinCodec[RelationDetail.Adoption] = RelationDetail.Adoption_UEBACodec.instance
    }
    
    object Adoption_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[RelationDetail.Adoption, BaboonJsonCodec[RelationDetail.Adoption]] {
      def encode(ctx: BaboonCodecContext, value: RelationDetail.Adoption): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "presentationId" -> Json.fromString(value.presentationId.toString()),
          "origin" -> AdoptionOrigin_JsonCodec.instance.encode(ctx, value.origin),
          "response" -> Ref_JsonCodec.instance.encode(ctx, value.response),
          "selection" -> PresentedSelection_JsonCodec.instance.encode(ctx, value.selection)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail.Adoption] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              presentationId <- getField(jsonObject, "presentationId").flatMap(v => decodeUUID(v.hcursor))
              origin <- getField(jsonObject, "origin").flatMap(v => AdoptionOrigin_JsonCodec.circeDecoder(v.hcursor))
              response <- getField(jsonObject, "response").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
              selection <- getField(jsonObject, "selection").flatMap(v => PresentedSelection_JsonCodec.circeDecoder(v.hcursor))
            } yield RelationDetail.Adoption(presentationId,origin,response,selection)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Adoption: object expected"))
        }
      }
    
      def baboonDomainVersion: String = RelationDetail.Adoption.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Adoption.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Adoption.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Adoption.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Adoption.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Adoption]] = Lazy(RelationDetail.Adoption_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail.Adoption]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[RelationDetail.Adoption] = LazyInstance.value
    }
    
    
    object Adoption_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[RelationDetail.Adoption, BaboonBinCodec[RelationDetail.Adoption]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail.Adoption): Unit = {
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
                // presentationId: #uid
                val before = writeMemoryStream.size()
                BaboonBinTools.writeUid(fakeWriter, value.presentationId)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 16, "Invalid UEBA field length: " + length)
              }
              {
                // origin: ontology.api/:#AdoptionOrigin
                val before = writeMemoryStream.size()
                AdoptionOrigin_UEBACodec.instance.encode(ctx, fakeWriter, value.origin)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // response: ontology.api/:#Ref
                val before = writeMemoryStream.size()
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.response)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 21, "Invalid UEBA field length: " + length)
              }
              {
                // selection: ontology.api/:#PresentedSelection
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                PresentedSelection_UEBACodec.instance.encode(ctx, fakeWriter, value.selection)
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
          BaboonBinTools.writeUid(writer, value.presentationId)
          AdoptionOrigin_UEBACodec.instance.encode(ctx, writer, value.origin)
          Ref_UEBACodec.instance.encode(ctx, writer, value.response)
          PresentedSelection_UEBACodec.instance.encode(ctx, writer, value.selection)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail.Adoption] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            RelationDetail.Adoption(
              presentationId = BaboonBinTools.readUid(wire),
              origin = AdoptionOrigin_UEBACodec.instance.decode(ctx, wire).toTry.get,
              response = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
              selection = PresentedSelection_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // selection: ontology.api/:#PresentedSelection
        1
      }
    
      def baboonDomainVersion: String = RelationDetail.Adoption.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.Adoption.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.Adoption.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.Adoption.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.Adoption.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail.Adoption]] = Lazy(RelationDetail.Adoption_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail.Adoption]] = cachedLazyInstance
      override def instance: BaboonBinCodec[RelationDetail.Adoption] = LazyInstance.value
    }
         
    
    final case class AssessmentUse(
      requirement: Ref,
      disposition: AssessmentUseDisposition,
      basis: List[Ref]
    ) extends RelationDetail with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = RelationDetail.AssessmentUse.baboonDomainVersion
      override def baboonDomainIdentifier: String = RelationDetail.AssessmentUse.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = RelationDetail.AssessmentUse.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = RelationDetail.AssessmentUse.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = RelationDetail.AssessmentUse.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = RelationDetail.AssessmentUse.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = RelationDetail.AssessmentUse.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.AssessmentUse.baboonAdtType
    }
    
    object AssessmentUse {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#RelationDetail]#AssessmentUse"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#RelationDetail"
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.getClass
      def codecJson: BaboonJsonCodec[RelationDetail.AssessmentUse] = RelationDetail.AssessmentUse_JsonCodec.instance
      def codecUeba: BaboonBinCodec[RelationDetail.AssessmentUse] = RelationDetail.AssessmentUse_UEBACodec.instance
    }
    
    object AssessmentUse_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[RelationDetail.AssessmentUse, BaboonJsonCodec[RelationDetail.AssessmentUse]] {
      def encode(ctx: BaboonCodecContext, value: RelationDetail.AssessmentUse): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "requirement" -> Ref_JsonCodec.instance.encode(ctx, value.requirement),
          "disposition" -> AssessmentUseDisposition_JsonCodec.instance.encode(ctx, value.disposition),
          "basis" -> Json.fromValues(value.basis.map(e => Ref_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail.AssessmentUse] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              requirement <- getField(jsonObject, "requirement").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
              disposition <- getField(jsonObject, "disposition").flatMap(v => AssessmentUseDisposition_JsonCodec.circeDecoder(v.hcursor))
              basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            } yield RelationDetail.AssessmentUse(requirement,disposition,basis)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to AssessmentUse: object expected"))
        }
      }
    
      def baboonDomainVersion: String = RelationDetail.AssessmentUse.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.AssessmentUse.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.AssessmentUse.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.AssessmentUse.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.AssessmentUse.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail.AssessmentUse]] = Lazy(RelationDetail.AssessmentUse_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail.AssessmentUse]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[RelationDetail.AssessmentUse] = LazyInstance.value
    }
    
    
    object AssessmentUse_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[RelationDetail.AssessmentUse, BaboonBinCodec[RelationDetail.AssessmentUse]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail.AssessmentUse): Unit = {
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
                // requirement: ontology.api/:#Ref
                val before = writeMemoryStream.size()
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.requirement)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 21, "Invalid UEBA field length: " + length)
              }
              {
                // disposition: ontology.api/:#AssessmentUseDisposition
                val before = writeMemoryStream.size()
                AssessmentUseDisposition_UEBACodec.instance.encode(ctx, fakeWriter, value.disposition)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // basis: #lst[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.basis.size)
                value.basis.foreach {
                  i =>
                    Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          Ref_UEBACodec.instance.encode(ctx, writer, value.requirement)
          AssessmentUseDisposition_UEBACodec.instance.encode(ctx, writer, value.disposition)
          writer.writeInt(value.basis.size)
          value.basis.foreach {
            i =>
              Ref_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail.AssessmentUse] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            RelationDetail.AssessmentUse(
              requirement = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
              disposition = AssessmentUseDisposition_UEBACodec.instance.decode(ctx, wire).toTry.get,
              basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // basis: #lst[ontology.api/:#Ref]
        1
      }
    
      def baboonDomainVersion: String = RelationDetail.AssessmentUse.baboonDomainVersion
      
      def baboonDomainIdentifier: String = RelationDetail.AssessmentUse.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = RelationDetail.AssessmentUse.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = RelationDetail.AssessmentUse.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = RelationDetail.AssessmentUse.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail.AssessmentUse]] = Lazy(RelationDetail.AssessmentUse_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail.AssessmentUse]] = cachedLazyInstance
      override def instance: BaboonBinCodec[RelationDetail.AssessmentUse] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#RelationDetail"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RelationDetail] = RelationDetail_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RelationDetail] = RelationDetail_UEBACodec.instance
  }
  
  object RelationDetail_JsonCodec extends BaboonJsonCodec.BaseGenerated[RelationDetail, BaboonJsonCodec[RelationDetail]] {
    def encode(ctx: BaboonCodecContext, value: RelationDetail): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case empty: RelationDetail.Empty => Json.obj("Empty" -> RelationDetail.Empty_JsonCodec.instance.encode(ctx, empty))
        
        case dependency: RelationDetail.Dependency => Json.obj("Dependency" -> RelationDetail.Dependency_JsonCodec.instance.encode(ctx, dependency))
        
        case planrequirement: RelationDetail.PlanRequirement => Json.obj("PlanRequirement" -> RelationDetail.PlanRequirement_JsonCodec.instance.encode(ctx, planrequirement))
        
        case decomposition: RelationDetail.Decomposition => Json.obj("Decomposition" -> RelationDetail.Decomposition_JsonCodec.instance.encode(ctx, decomposition))
        
        case delegation: RelationDetail.Delegation => Json.obj("Delegation" -> RelationDetail.Delegation_JsonCodec.instance.encode(ctx, delegation))
        
        case adoption: RelationDetail.Adoption => Json.obj("Adoption" -> RelationDetail.Adoption_JsonCodec.instance.encode(ctx, adoption))
        
        case assessmentuse: RelationDetail.AssessmentUse => Json.obj("AssessmentUse" -> RelationDetail.AssessmentUse_JsonCodec.instance.encode(ctx, assessmentuse))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationDetail] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Empty" =>
                  RelationDetail.Empty_JsonCodec.instance.decode(ctx, json)
                
                case "Dependency" =>
                  RelationDetail.Dependency_JsonCodec.instance.decode(ctx, json)
                
                case "PlanRequirement" =>
                  RelationDetail.PlanRequirement_JsonCodec.instance.decode(ctx, json)
                
                case "Decomposition" =>
                  RelationDetail.Decomposition_JsonCodec.instance.decode(ctx, json)
                
                case "Delegation" =>
                  RelationDetail.Delegation_JsonCodec.instance.decode(ctx, json)
                
                case "Adoption" =>
                  RelationDetail.Adoption_JsonCodec.instance.decode(ctx, json)
                
                case "AssessmentUse" =>
                  RelationDetail.AssessmentUse_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to RelationDetail: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to RelationDetail: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to RelationDetail: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RelationDetail.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RelationDetail.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RelationDetail.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationDetail]] = Lazy(RelationDetail_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationDetail]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RelationDetail] = LazyInstance.value
  }
  
  
  object RelationDetail_UEBACodec extends BaboonBinCodec.BaseGenerated[RelationDetail, BaboonBinCodec[RelationDetail]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationDetail): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case empty: RelationDetail.Empty => writer.writeByte(0)
          RelationDetail.Empty_UEBACodec.instance.encode(ctx, writer, empty)
        case dependency: RelationDetail.Dependency => writer.writeByte(1)
          RelationDetail.Dependency_UEBACodec.instance.encode(ctx, writer, dependency)
        case planrequirement: RelationDetail.PlanRequirement => writer.writeByte(2)
          RelationDetail.PlanRequirement_UEBACodec.instance.encode(ctx, writer, planrequirement)
        case decomposition: RelationDetail.Decomposition => writer.writeByte(3)
          RelationDetail.Decomposition_UEBACodec.instance.encode(ctx, writer, decomposition)
        case delegation: RelationDetail.Delegation => writer.writeByte(4)
          RelationDetail.Delegation_UEBACodec.instance.encode(ctx, writer, delegation)
        case adoption: RelationDetail.Adoption => writer.writeByte(5)
          RelationDetail.Adoption_UEBACodec.instance.encode(ctx, writer, adoption)
        case assessmentuse: RelationDetail.AssessmentUse => writer.writeByte(6)
          RelationDetail.AssessmentUse_UEBACodec.instance.encode(ctx, writer, assessmentuse)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationDetail] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => RelationDetail.Empty_UEBACodec.instance.decode(ctx, wire)
        case 1 => RelationDetail.Dependency_UEBACodec.instance.decode(ctx, wire)
        case 2 => RelationDetail.PlanRequirement_UEBACodec.instance.decode(ctx, wire)
        case 3 => RelationDetail.Decomposition_UEBACodec.instance.decode(ctx, wire)
        case 4 => RelationDetail.Delegation_UEBACodec.instance.decode(ctx, wire)
        case 5 => RelationDetail.Adoption_UEBACodec.instance.decode(ctx, wire)
        case 6 => RelationDetail.AssessmentUse_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to RelationDetail: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = RelationDetail.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RelationDetail.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RelationDetail.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationDetail]] = Lazy(RelationDetail_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RelationDetail]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RelationDetail] = LazyInstance.value
  }
}