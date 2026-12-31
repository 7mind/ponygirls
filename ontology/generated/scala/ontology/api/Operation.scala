import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package ontology.api {
  sealed trait Operation extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Operation.baboonDomainVersion
    override def baboonDomainIdentifier: String = Operation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Operation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Operation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Operation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Operation.baboonMinReaderVersions
  }
  
  object Operation {
    final case class Create(
      alias: String,
      applicability: ApplicabilityInput,
      content: ContentInput,
      basis: List[Target]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Create.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Create.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Create.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Create.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Create.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Create.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Create.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Create.baboonAdtType
    }
    
    object Create {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Operation]#Create"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Create] = Operation.Create_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Create] = Operation.Create_UEBACodec.instance
    }
    
    object Create_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Create, BaboonJsonCodec[Operation.Create]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Create): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "alias" -> Json.fromString(value.alias),
          "applicability" -> ApplicabilityInput_JsonCodec.instance.encode(ctx, value.applicability),
          "content" -> ContentInput_JsonCodec.instance.encode(ctx, value.content),
          "basis" -> Json.fromValues(value.basis.map(e => Target_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Create] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
              applicability <- getField(jsonObject, "applicability").flatMap(v => ApplicabilityInput_JsonCodec.circeDecoder(v.hcursor))
              content <- getField(jsonObject, "content").flatMap(v => ContentInput_JsonCodec.circeDecoder(v.hcursor))
              basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
            } yield Operation.Create(alias,applicability,content,basis)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Create: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Create.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Create.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Create.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Create.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Create.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Create]] = Lazy(Operation.Create_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Create]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Create] = LazyInstance.value
    }
    
    
    object Create_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Create, BaboonBinCodec[Operation.Create]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Create): Unit = {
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
                // alias: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.alias)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // applicability: ontology.api/:#ApplicabilityInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ApplicabilityInput_UEBACodec.instance.encode(ctx, fakeWriter, value.applicability)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // content: ontology.api/:#ContentInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ContentInput_UEBACodec.instance.encode(ctx, fakeWriter, value.content)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // basis: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.basis.size)
                value.basis.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          BaboonBinTools.writeString(writer, value.alias)
          ApplicabilityInput_UEBACodec.instance.encode(ctx, writer, value.applicability)
          ContentInput_UEBACodec.instance.encode(ctx, writer, value.content)
          writer.writeInt(value.basis.size)
          value.basis.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Create] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Create(
              alias = _root_.ponygirls.wire.Ueba.string(wire),
              applicability = ApplicabilityInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              content = ContentInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // alias: #str
        // applicability: ontology.api/:#ApplicabilityInput
        // content: ontology.api/:#ContentInput
        // basis: #lst[ontology.api/:#Target]
        4
      }
    
      def baboonDomainVersion: String = Operation.Create.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Create.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Create.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Create.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Create.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Create]] = Lazy(Operation.Create_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Create]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Create] = LazyInstance.value
    }
         
    
    final case class Revise(
      alias: String,
      ref: Ref,
      applicability: ApplicabilityInput,
      content: ContentInput,
      standing: Standing,
      basis: List[Target],
      reason: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Revise.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Revise.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Revise.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Revise.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Revise.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Revise.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Revise.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Revise.baboonAdtType
    }
    
    object Revise {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Operation]#Revise"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Revise] = Operation.Revise_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Revise] = Operation.Revise_UEBACodec.instance
    }
    
    object Revise_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Revise, BaboonJsonCodec[Operation.Revise]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Revise): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "alias" -> Json.fromString(value.alias),
          "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
          "applicability" -> ApplicabilityInput_JsonCodec.instance.encode(ctx, value.applicability),
          "content" -> ContentInput_JsonCodec.instance.encode(ctx, value.content),
          "standing" -> Standing_JsonCodec.instance.encode(ctx, value.standing),
          "basis" -> Json.fromValues(value.basis.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "reason" -> Json.fromString(value.reason)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Revise] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
              ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
              applicability <- getField(jsonObject, "applicability").flatMap(v => ApplicabilityInput_JsonCodec.circeDecoder(v.hcursor))
              content <- getField(jsonObject, "content").flatMap(v => ContentInput_JsonCodec.circeDecoder(v.hcursor))
              standing <- getField(jsonObject, "standing").flatMap(v => Standing_JsonCodec.circeDecoder(v.hcursor))
              basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              reason <- getField(jsonObject, "reason").flatMap(v => decodeString(v.hcursor))
            } yield Operation.Revise(alias,ref,applicability,content,standing,basis,reason)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Revise: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Revise.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Revise.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Revise.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Revise.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Revise.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Revise]] = Lazy(Operation.Revise_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Revise]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Revise] = LazyInstance.value
    }
    
    
    object Revise_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Revise, BaboonBinCodec[Operation.Revise]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Revise): Unit = {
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
                // alias: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.alias)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // ref: ontology.api/:#Ref
                val before = writeMemoryStream.size()
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.ref)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 21, "Invalid UEBA field length: " + length)
              }
              {
                // applicability: ontology.api/:#ApplicabilityInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ApplicabilityInput_UEBACodec.instance.encode(ctx, fakeWriter, value.applicability)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // content: ontology.api/:#ContentInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ContentInput_UEBACodec.instance.encode(ctx, fakeWriter, value.content)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // standing: ontology.api/:#Standing
                val before = writeMemoryStream.size()
                Standing_UEBACodec.instance.encode(ctx, fakeWriter, value.standing)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // basis: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.basis.size)
                value.basis.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // reason: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.reason)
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
          BaboonBinTools.writeString(writer, value.alias)
          Ref_UEBACodec.instance.encode(ctx, writer, value.ref)
          ApplicabilityInput_UEBACodec.instance.encode(ctx, writer, value.applicability)
          ContentInput_UEBACodec.instance.encode(ctx, writer, value.content)
          Standing_UEBACodec.instance.encode(ctx, writer, value.standing)
          writer.writeInt(value.basis.size)
          value.basis.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          BaboonBinTools.writeString(writer, value.reason)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Revise] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Revise(
              alias = _root_.ponygirls.wire.Ueba.string(wire),
              ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
              applicability = ApplicabilityInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              content = ContentInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              standing = Standing_UEBACodec.instance.decode(ctx, wire).toTry.get,
              basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              reason = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // alias: #str
        // applicability: ontology.api/:#ApplicabilityInput
        // content: ontology.api/:#ContentInput
        // basis: #lst[ontology.api/:#Target]
        // reason: #str
        5
      }
    
      def baboonDomainVersion: String = Operation.Revise.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Revise.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Revise.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Revise.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Revise.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Revise]] = Lazy(Operation.Revise_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Revise]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Revise] = LazyInstance.value
    }
         
    
    final case class Relate(
      alias: String,
      applicability: ApplicabilityInput,
      kind: RelationKind,
      sources: List[Target],
      targets: List[Target],
      detail: RelationDetailInput,
      why: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Relate.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Relate.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Relate.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Relate.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Relate.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Relate.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Relate.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Relate.baboonAdtType
    }
    
    object Relate {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Operation]#Relate"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Relate] = Operation.Relate_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Relate] = Operation.Relate_UEBACodec.instance
    }
    
    object Relate_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Relate, BaboonJsonCodec[Operation.Relate]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Relate): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "alias" -> Json.fromString(value.alias),
          "applicability" -> ApplicabilityInput_JsonCodec.instance.encode(ctx, value.applicability),
          "kind" -> RelationKind_JsonCodec.instance.encode(ctx, value.kind),
          "sources" -> Json.fromValues(value.sources.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "targets" -> Json.fromValues(value.targets.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "detail" -> RelationDetailInput_JsonCodec.instance.encode(ctx, value.detail),
          "why" -> Json.fromString(value.why)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Relate] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
              applicability <- getField(jsonObject, "applicability").flatMap(v => ApplicabilityInput_JsonCodec.circeDecoder(v.hcursor))
              kind <- getField(jsonObject, "kind").flatMap(v => RelationKind_JsonCodec.circeDecoder(v.hcursor))
              sources <- getField(jsonObject, "sources").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              targets <- getField(jsonObject, "targets").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              detail <- getField(jsonObject, "detail").flatMap(v => RelationDetailInput_JsonCodec.circeDecoder(v.hcursor))
              why <- getField(jsonObject, "why").flatMap(v => decodeString(v.hcursor))
            } yield Operation.Relate(alias,applicability,kind,sources,targets,detail,why)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Relate: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Relate.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Relate.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Relate.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Relate.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Relate.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Relate]] = Lazy(Operation.Relate_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Relate]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Relate] = LazyInstance.value
    }
    
    
    object Relate_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Relate, BaboonBinCodec[Operation.Relate]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Relate): Unit = {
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
                // alias: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.alias)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // applicability: ontology.api/:#ApplicabilityInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ApplicabilityInput_UEBACodec.instance.encode(ctx, fakeWriter, value.applicability)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // kind: ontology.api/:#RelationKind
                val before = writeMemoryStream.size()
                RelationKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // sources: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.sources.size)
                value.sources.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // targets: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.targets.size)
                value.targets.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // detail: ontology.api/:#RelationDetailInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                RelationDetailInput_UEBACodec.instance.encode(ctx, fakeWriter, value.detail)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // why: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.why)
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
          BaboonBinTools.writeString(writer, value.alias)
          ApplicabilityInput_UEBACodec.instance.encode(ctx, writer, value.applicability)
          RelationKind_UEBACodec.instance.encode(ctx, writer, value.kind)
          writer.writeInt(value.sources.size)
          value.sources.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          writer.writeInt(value.targets.size)
          value.targets.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          RelationDetailInput_UEBACodec.instance.encode(ctx, writer, value.detail)
          BaboonBinTools.writeString(writer, value.why)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Relate] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Relate(
              alias = _root_.ponygirls.wire.Ueba.string(wire),
              applicability = ApplicabilityInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              kind = RelationKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
              sources = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              targets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              detail = RelationDetailInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              why = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // alias: #str
        // applicability: ontology.api/:#ApplicabilityInput
        // sources: #lst[ontology.api/:#Target]
        // targets: #lst[ontology.api/:#Target]
        // detail: ontology.api/:#RelationDetailInput
        // why: #str
        6
      }
    
      def baboonDomainVersion: String = Operation.Relate.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Relate.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Relate.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Relate.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Relate.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Relate]] = Lazy(Operation.Relate_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Relate]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Relate] = LazyInstance.value
    }
         
    
    final case class ReviseRelation(
      alias: String,
      ref: Ref,
      applicability: ApplicabilityInput,
      sources: List[Target],
      targets: List[Target],
      detail: RelationDetailInput,
      why: String,
      standing: Standing
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.ReviseRelation.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.ReviseRelation.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.ReviseRelation.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.ReviseRelation.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.ReviseRelation.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.ReviseRelation.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.ReviseRelation.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReviseRelation.baboonAdtType
    }
    
    object ReviseRelation {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Operation]#ReviseRelation"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.ReviseRelation] = Operation.ReviseRelation_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.ReviseRelation] = Operation.ReviseRelation_UEBACodec.instance
    }
    
    object ReviseRelation_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.ReviseRelation, BaboonJsonCodec[Operation.ReviseRelation]] {
      def encode(ctx: BaboonCodecContext, value: Operation.ReviseRelation): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "alias" -> Json.fromString(value.alias),
          "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
          "applicability" -> ApplicabilityInput_JsonCodec.instance.encode(ctx, value.applicability),
          "sources" -> Json.fromValues(value.sources.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "targets" -> Json.fromValues(value.targets.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "detail" -> RelationDetailInput_JsonCodec.instance.encode(ctx, value.detail),
          "why" -> Json.fromString(value.why),
          "standing" -> Standing_JsonCodec.instance.encode(ctx, value.standing)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.ReviseRelation] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
              ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
              applicability <- getField(jsonObject, "applicability").flatMap(v => ApplicabilityInput_JsonCodec.circeDecoder(v.hcursor))
              sources <- getField(jsonObject, "sources").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              targets <- getField(jsonObject, "targets").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              detail <- getField(jsonObject, "detail").flatMap(v => RelationDetailInput_JsonCodec.circeDecoder(v.hcursor))
              why <- getField(jsonObject, "why").flatMap(v => decodeString(v.hcursor))
              standing <- getField(jsonObject, "standing").flatMap(v => Standing_JsonCodec.circeDecoder(v.hcursor))
            } yield Operation.ReviseRelation(alias,ref,applicability,sources,targets,detail,why,standing)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReviseRelation: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.ReviseRelation.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ReviseRelation.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ReviseRelation.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ReviseRelation.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReviseRelation.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.ReviseRelation]] = Lazy(Operation.ReviseRelation_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.ReviseRelation]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.ReviseRelation] = LazyInstance.value
    }
    
    
    object ReviseRelation_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.ReviseRelation, BaboonBinCodec[Operation.ReviseRelation]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.ReviseRelation): Unit = {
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
                // alias: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.alias)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // ref: ontology.api/:#Ref
                val before = writeMemoryStream.size()
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.ref)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 21, "Invalid UEBA field length: " + length)
              }
              {
                // applicability: ontology.api/:#ApplicabilityInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                ApplicabilityInput_UEBACodec.instance.encode(ctx, fakeWriter, value.applicability)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // sources: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.sources.size)
                value.sources.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // targets: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.targets.size)
                value.targets.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // detail: ontology.api/:#RelationDetailInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                RelationDetailInput_UEBACodec.instance.encode(ctx, fakeWriter, value.detail)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // why: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.why)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // standing: ontology.api/:#Standing
                val before = writeMemoryStream.size()
                Standing_UEBACodec.instance.encode(ctx, fakeWriter, value.standing)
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
          BaboonBinTools.writeString(writer, value.alias)
          Ref_UEBACodec.instance.encode(ctx, writer, value.ref)
          ApplicabilityInput_UEBACodec.instance.encode(ctx, writer, value.applicability)
          writer.writeInt(value.sources.size)
          value.sources.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          writer.writeInt(value.targets.size)
          value.targets.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          RelationDetailInput_UEBACodec.instance.encode(ctx, writer, value.detail)
          BaboonBinTools.writeString(writer, value.why)
          Standing_UEBACodec.instance.encode(ctx, writer, value.standing)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.ReviseRelation] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.ReviseRelation(
              alias = _root_.ponygirls.wire.Ueba.string(wire),
              ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
              applicability = ApplicabilityInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              sources = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              targets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              detail = RelationDetailInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              why = _root_.ponygirls.wire.Ueba.string(wire),
              standing = Standing_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // alias: #str
        // applicability: ontology.api/:#ApplicabilityInput
        // sources: #lst[ontology.api/:#Target]
        // targets: #lst[ontology.api/:#Target]
        // detail: ontology.api/:#RelationDetailInput
        // why: #str
        6
      }
    
      def baboonDomainVersion: String = Operation.ReviseRelation.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.ReviseRelation.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.ReviseRelation.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.ReviseRelation.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.ReviseRelation.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.ReviseRelation]] = Lazy(Operation.ReviseRelation_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.ReviseRelation]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.ReviseRelation] = LazyInstance.value
    }
         
    
    final case class Bind(
      alias: String,
      definition: Target,
      context: List[Target],
      workContext: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.Bind.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.Bind.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.Bind.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.Bind.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.Bind.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.Bind.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.Bind.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.Bind.baboonAdtType
    }
    
    object Bind {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Operation]#Bind"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.Bind] = Operation.Bind_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.Bind] = Operation.Bind_UEBACodec.instance
    }
    
    object Bind_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.Bind, BaboonJsonCodec[Operation.Bind]] {
      def encode(ctx: BaboonCodecContext, value: Operation.Bind): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "alias" -> Json.fromString(value.alias),
          "definition" -> Target_JsonCodec.instance.encode(ctx, value.definition),
          "context" -> Json.fromValues(value.context.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "workContext" -> Json.fromString(value.workContext)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.Bind] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
              definition <- getField(jsonObject, "definition").flatMap(v => Target_JsonCodec.circeDecoder(v.hcursor))
              context <- getField(jsonObject, "context").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              workContext <- getField(jsonObject, "workContext").flatMap(v => decodeString(v.hcursor))
            } yield Operation.Bind(alias,definition,context,workContext)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Bind: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.Bind.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Bind.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Bind.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Bind.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Bind.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.Bind]] = Lazy(Operation.Bind_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.Bind]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.Bind] = LazyInstance.value
    }
    
    
    object Bind_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.Bind, BaboonBinCodec[Operation.Bind]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.Bind): Unit = {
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
                // alias: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.alias)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // definition: ontology.api/:#Target
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Target_UEBACodec.instance.encode(ctx, fakeWriter, value.definition)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // context: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.context.size)
                value.context.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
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
          BaboonBinTools.writeString(writer, value.alias)
          Target_UEBACodec.instance.encode(ctx, writer, value.definition)
          writer.writeInt(value.context.size)
          value.context.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          BaboonBinTools.writeString(writer, value.workContext)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.Bind] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.Bind(
              alias = _root_.ponygirls.wire.Ueba.string(wire),
              definition = Target_UEBACodec.instance.decode(ctx, wire).toTry.get,
              context = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              workContext = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // alias: #str
        // definition: ontology.api/:#Target
        // context: #lst[ontology.api/:#Target]
        // workContext: #str
        4
      }
    
      def baboonDomainVersion: String = Operation.Bind.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.Bind.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.Bind.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.Bind.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.Bind.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.Bind]] = Lazy(Operation.Bind_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.Bind]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.Bind] = LazyInstance.value
    }
         
    
    final case class SelectBinding(
      alias: String,
      binding: Target,
      selected: Boolean,
      reason: String,
      basis: List[Target]
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.SelectBinding.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.SelectBinding.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.SelectBinding.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.SelectBinding.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.SelectBinding.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.SelectBinding.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.SelectBinding.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.SelectBinding.baboonAdtType
    }
    
    object SelectBinding {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Operation]#SelectBinding"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.SelectBinding] = Operation.SelectBinding_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.SelectBinding] = Operation.SelectBinding_UEBACodec.instance
    }
    
    object SelectBinding_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.SelectBinding, BaboonJsonCodec[Operation.SelectBinding]] {
      def encode(ctx: BaboonCodecContext, value: Operation.SelectBinding): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "alias" -> Json.fromString(value.alias),
          "binding" -> Target_JsonCodec.instance.encode(ctx, value.binding),
          "selected" -> Json.fromBoolean(value.selected),
          "reason" -> Json.fromString(value.reason),
          "basis" -> Json.fromValues(value.basis.map(e => Target_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.SelectBinding] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
              binding <- getField(jsonObject, "binding").flatMap(v => Target_JsonCodec.circeDecoder(v.hcursor))
              selected <- getField(jsonObject, "selected").flatMap(v => decodeBoolean(v.hcursor))
              reason <- getField(jsonObject, "reason").flatMap(v => decodeString(v.hcursor))
              basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
            } yield Operation.SelectBinding(alias,binding,selected,reason,basis)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to SelectBinding: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.SelectBinding.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.SelectBinding.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.SelectBinding.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.SelectBinding.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.SelectBinding.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.SelectBinding]] = Lazy(Operation.SelectBinding_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.SelectBinding]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.SelectBinding] = LazyInstance.value
    }
    
    
    object SelectBinding_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.SelectBinding, BaboonBinCodec[Operation.SelectBinding]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.SelectBinding): Unit = {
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
                // alias: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.alias)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // binding: ontology.api/:#Target
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Target_UEBACodec.instance.encode(ctx, fakeWriter, value.binding)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // selected: #bit
                val before = writeMemoryStream.size()
                fakeWriter.writeBoolean(value.selected)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // reason: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.reason)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // basis: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.basis.size)
                value.basis.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
          BaboonBinTools.writeString(writer, value.alias)
          Target_UEBACodec.instance.encode(ctx, writer, value.binding)
          writer.writeBoolean(value.selected)
          BaboonBinTools.writeString(writer, value.reason)
          writer.writeInt(value.basis.size)
          value.basis.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.SelectBinding] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.SelectBinding(
              alias = _root_.ponygirls.wire.Ueba.string(wire),
              binding = Target_UEBACodec.instance.decode(ctx, wire).toTry.get,
              selected = _root_.ponygirls.wire.Ueba.flag(wire),
              reason = _root_.ponygirls.wire.Ueba.string(wire),
              basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // alias: #str
        // binding: ontology.api/:#Target
        // reason: #str
        // basis: #lst[ontology.api/:#Target]
        4
      }
    
      def baboonDomainVersion: String = Operation.SelectBinding.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.SelectBinding.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.SelectBinding.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.SelectBinding.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.SelectBinding.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.SelectBinding]] = Lazy(Operation.SelectBinding_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.SelectBinding]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.SelectBinding] = LazyInstance.value
    }
         
    
    final case class State(
      alias: String,
      subject: Target,
      previous: Option[Ref],
      phase: Phase,
      result: Option[Resolution],
      resolution: Option[String],
      evidence: List[Target],
      uncertainty: String
    ) extends Operation with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Operation.State.baboonDomainVersion
      override def baboonDomainIdentifier: String = Operation.State.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Operation.State.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Operation.State.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Operation.State.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Operation.State.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Operation.State.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Operation.State.baboonAdtType
    }
    
    object State {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Operation]#State"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Operation"
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.getClass
      def codecJson: BaboonJsonCodec[Operation.State] = Operation.State_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Operation.State] = Operation.State_UEBACodec.instance
    }
    
    object State_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Operation.State, BaboonJsonCodec[Operation.State]] {
      def encode(ctx: BaboonCodecContext, value: Operation.State): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "alias" -> Json.fromString(value.alias),
          "subject" -> Target_JsonCodec.instance.encode(ctx, value.subject),
          "previous" -> value.previous.map(v => Ref_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "phase" -> Phase_JsonCodec.instance.encode(ctx, value.phase),
          "result" -> value.result.map(v => Resolution_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
          "resolution" -> value.resolution.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "evidence" -> Json.fromValues(value.evidence.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "uncertainty" -> Json.fromString(value.uncertainty)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Operation.State] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
              subject <- getField(jsonObject, "subject").flatMap(v => Target_JsonCodec.circeDecoder(v.hcursor))
              previous <- getField(jsonObject, "previous").flatMap(v => decodeOption(Ref_JsonCodec.circeDecoder)(v.hcursor))
              phase <- getField(jsonObject, "phase").flatMap(v => Phase_JsonCodec.circeDecoder(v.hcursor))
              result <- getField(jsonObject, "result").flatMap(v => decodeOption(Resolution_JsonCodec.circeDecoder)(v.hcursor))
              resolution <- getField(jsonObject, "resolution").flatMap(v => decodeOption(decodeString)(v.hcursor))
              evidence <- getField(jsonObject, "evidence").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              uncertainty <- getField(jsonObject, "uncertainty").flatMap(v => decodeString(v.hcursor))
            } yield Operation.State(alias,subject,previous,phase,result,resolution,evidence,uncertainty)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to State: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Operation.State.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.State.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.State.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.State.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.State.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Operation.State]] = Lazy(Operation.State_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Operation.State]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Operation.State] = LazyInstance.value
    }
    
    
    object State_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Operation.State, BaboonBinCodec[Operation.State]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Operation.State): Unit = {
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
                // alias: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.alias)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // subject: ontology.api/:#Target
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Target_UEBACodec.instance.encode(ctx, fakeWriter, value.subject)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // previous: #opt[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.previous.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.previous.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(22, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // phase: ontology.api/:#Phase
                val before = writeMemoryStream.size()
                Phase_UEBACodec.instance.encode(ctx, fakeWriter, value.phase)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // result: #opt[ontology.api/:#Resolution]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.result.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  Resolution_UEBACodec.instance.encode(ctx, fakeWriter, value.result.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
              }
              {
                // resolution: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.resolution.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.resolution.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // evidence: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.evidence.size)
                value.evidence.foreach {
                  i =>
                    Target_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // uncertainty: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.uncertainty)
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
          BaboonBinTools.writeString(writer, value.alias)
          Target_UEBACodec.instance.encode(ctx, writer, value.subject)
          if (value.previous.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Ref_UEBACodec.instance.encode(ctx, writer, value.previous.get)
          }
          Phase_UEBACodec.instance.encode(ctx, writer, value.phase)
          if (value.result.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            Resolution_UEBACodec.instance.encode(ctx, writer, value.result.get)
          }
          if (value.resolution.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.resolution.get)
          }
          writer.writeInt(value.evidence.size)
          value.evidence.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          BaboonBinTools.writeString(writer, value.uncertainty)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation.State] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Operation.State(
              alias = _root_.ponygirls.wire.Ueba.string(wire),
              subject = Target_UEBACodec.instance.decode(ctx, wire).toTry.get,
              previous = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Ref_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              phase = Phase_UEBACodec.instance.decode(ctx, wire).toTry.get,
              result = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Resolution_UEBACodec.instance.decode(ctx, wire).toTry.get)),
              resolution = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              evidence = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              uncertainty = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // alias: #str
        // subject: ontology.api/:#Target
        // previous: #opt[ontology.api/:#Ref]
        // result: #opt[ontology.api/:#Resolution]
        // resolution: #opt[#str]
        // evidence: #lst[ontology.api/:#Target]
        // uncertainty: #str
        7
      }
    
      def baboonDomainVersion: String = Operation.State.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Operation.State.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Operation.State.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Operation.State.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Operation.State.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Operation.State]] = Lazy(Operation.State_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Operation.State]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Operation.State] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Operation"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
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
        case create: Operation.Create => Json.obj("Create" -> Operation.Create_JsonCodec.instance.encode(ctx, create))
        
        case revise: Operation.Revise => Json.obj("Revise" -> Operation.Revise_JsonCodec.instance.encode(ctx, revise))
        
        case relate: Operation.Relate => Json.obj("Relate" -> Operation.Relate_JsonCodec.instance.encode(ctx, relate))
        
        case reviserelation: Operation.ReviseRelation => Json.obj("ReviseRelation" -> Operation.ReviseRelation_JsonCodec.instance.encode(ctx, reviserelation))
        
        case bind: Operation.Bind => Json.obj("Bind" -> Operation.Bind_JsonCodec.instance.encode(ctx, bind))
        
        case selectbinding: Operation.SelectBinding => Json.obj("SelectBinding" -> Operation.SelectBinding_JsonCodec.instance.encode(ctx, selectbinding))
        
        case state: Operation.State => Json.obj("State" -> Operation.State_JsonCodec.instance.encode(ctx, state))
      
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
                case "Create" =>
                  Operation.Create_JsonCodec.instance.decode(ctx, json)
                
                case "Revise" =>
                  Operation.Revise_JsonCodec.instance.decode(ctx, json)
                
                case "Relate" =>
                  Operation.Relate_JsonCodec.instance.decode(ctx, json)
                
                case "ReviseRelation" =>
                  Operation.ReviseRelation_JsonCodec.instance.decode(ctx, json)
                
                case "Bind" =>
                  Operation.Bind_JsonCodec.instance.decode(ctx, json)
                
                case "SelectBinding" =>
                  Operation.SelectBinding_JsonCodec.instance.decode(ctx, json)
                
                case "State" =>
                  Operation.State_JsonCodec.instance.decode(ctx, json)
      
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
        case create: Operation.Create => writer.writeByte(0)
          Operation.Create_UEBACodec.instance.encode(ctx, writer, create)
        case revise: Operation.Revise => writer.writeByte(1)
          Operation.Revise_UEBACodec.instance.encode(ctx, writer, revise)
        case relate: Operation.Relate => writer.writeByte(2)
          Operation.Relate_UEBACodec.instance.encode(ctx, writer, relate)
        case reviserelation: Operation.ReviseRelation => writer.writeByte(3)
          Operation.ReviseRelation_UEBACodec.instance.encode(ctx, writer, reviserelation)
        case bind: Operation.Bind => writer.writeByte(4)
          Operation.Bind_UEBACodec.instance.encode(ctx, writer, bind)
        case selectbinding: Operation.SelectBinding => writer.writeByte(5)
          Operation.SelectBinding_UEBACodec.instance.encode(ctx, writer, selectbinding)
        case state: Operation.State => writer.writeByte(6)
          Operation.State_UEBACodec.instance.encode(ctx, writer, state)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Operation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Operation.Create_UEBACodec.instance.decode(ctx, wire)
        case 1 => Operation.Revise_UEBACodec.instance.decode(ctx, wire)
        case 2 => Operation.Relate_UEBACodec.instance.decode(ctx, wire)
        case 3 => Operation.ReviseRelation_UEBACodec.instance.decode(ctx, wire)
        case 4 => Operation.Bind_UEBACodec.instance.decode(ctx, wire)
        case 5 => Operation.SelectBinding_UEBACodec.instance.decode(ctx, wire)
        case 6 => Operation.State_UEBACodec.instance.decode(ctx, wire)
      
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