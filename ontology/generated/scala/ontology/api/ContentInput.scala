import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package ontology.api {
  sealed trait ContentInput extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ContentInput.baboonDomainVersion
    override def baboonDomainIdentifier: String = ContentInput.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ContentInput.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ContentInput.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ContentInput.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ContentInput.baboonMinReaderVersions
  }
  
  object ContentInput {
    final case class Outcome(
      text: String,
      acceptance: AcceptanceInput,
      force: Force
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Outcome.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Outcome.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Outcome.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Outcome.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Outcome.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Outcome.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Outcome.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Outcome.baboonAdtType
    }
    
    object Outcome {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Outcome"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Outcome] = ContentInput.Outcome_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Outcome] = ContentInput.Outcome_UEBACodec.instance
    }
    
    object Outcome_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Outcome, BaboonJsonCodec[ContentInput.Outcome]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Outcome): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "acceptance" -> AcceptanceInput_JsonCodec.instance.encode(ctx, value.acceptance),
          "force" -> Force_JsonCodec.instance.encode(ctx, value.force)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Outcome] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              acceptance <- getField(jsonObject, "acceptance").flatMap(v => AcceptanceInput_JsonCodec.circeDecoder(v.hcursor))
              force <- getField(jsonObject, "force").flatMap(v => Force_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentInput.Outcome(text,acceptance,force)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Outcome: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Outcome.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Outcome.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Outcome.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Outcome.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Outcome.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Outcome]] = Lazy(ContentInput.Outcome_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Outcome]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Outcome] = LazyInstance.value
    }
    
    
    object Outcome_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Outcome, BaboonBinCodec[ContentInput.Outcome]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Outcome): Unit = {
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
              {
                // acceptance: ontology.api/:#AcceptanceInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                AcceptanceInput_UEBACodec.instance.encode(ctx, fakeWriter, value.acceptance)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // force: ontology.api/:#Force
                val before = writeMemoryStream.size()
                Force_UEBACodec.instance.encode(ctx, fakeWriter, value.force)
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
          BaboonBinTools.writeString(writer, value.text)
          AcceptanceInput_UEBACodec.instance.encode(ctx, writer, value.acceptance)
          Force_UEBACodec.instance.encode(ctx, writer, value.force)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Outcome] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Outcome(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              acceptance = AcceptanceInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              force = Force_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // acceptance: ontology.api/:#AcceptanceInput
        2
      }
    
      def baboonDomainVersion: String = ContentInput.Outcome.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Outcome.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Outcome.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Outcome.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Outcome.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Outcome]] = Lazy(ContentInput.Outcome_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Outcome]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Outcome] = LazyInstance.value
    }
         
    
    final case class Constraint(
      text: String,
      polarity: Polarity,
      force: Force
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Constraint.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Constraint.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Constraint.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Constraint.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Constraint.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Constraint.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Constraint.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Constraint.baboonAdtType
    }
    
    object Constraint {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Constraint"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Constraint] = ContentInput.Constraint_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Constraint] = ContentInput.Constraint_UEBACodec.instance
    }
    
    object Constraint_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Constraint, BaboonJsonCodec[ContentInput.Constraint]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Constraint): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "polarity" -> Polarity_JsonCodec.instance.encode(ctx, value.polarity),
          "force" -> Force_JsonCodec.instance.encode(ctx, value.force)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Constraint] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              polarity <- getField(jsonObject, "polarity").flatMap(v => Polarity_JsonCodec.circeDecoder(v.hcursor))
              force <- getField(jsonObject, "force").flatMap(v => Force_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentInput.Constraint(text,polarity,force)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Constraint: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Constraint.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Constraint.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Constraint.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Constraint.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Constraint.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Constraint]] = Lazy(ContentInput.Constraint_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Constraint]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Constraint] = LazyInstance.value
    }
    
    
    object Constraint_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Constraint, BaboonBinCodec[ContentInput.Constraint]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Constraint): Unit = {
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
              {
                // polarity: ontology.api/:#Polarity
                val before = writeMemoryStream.size()
                Polarity_UEBACodec.instance.encode(ctx, fakeWriter, value.polarity)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
              }
              {
                // force: ontology.api/:#Force
                val before = writeMemoryStream.size()
                Force_UEBACodec.instance.encode(ctx, fakeWriter, value.force)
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
          BaboonBinTools.writeString(writer, value.text)
          Polarity_UEBACodec.instance.encode(ctx, writer, value.polarity)
          Force_UEBACodec.instance.encode(ctx, writer, value.force)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Constraint] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Constraint(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              polarity = Polarity_UEBACodec.instance.decode(ctx, wire).toTry.get,
              force = Force_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        1
      }
    
      def baboonDomainVersion: String = ContentInput.Constraint.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Constraint.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Constraint.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Constraint.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Constraint.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Constraint]] = Lazy(ContentInput.Constraint_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Constraint]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Constraint] = LazyInstance.value
    }
         
    
    final case class Task(
      text: String,
      acceptance: AcceptanceInput,
      execution: Execution
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Task.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Task.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Task.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Task.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Task.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Task.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Task.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Task.baboonAdtType
    }
    
    object Task {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Task"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Task] = ContentInput.Task_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Task] = ContentInput.Task_UEBACodec.instance
    }
    
    object Task_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Task, BaboonJsonCodec[ContentInput.Task]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Task): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "acceptance" -> AcceptanceInput_JsonCodec.instance.encode(ctx, value.acceptance),
          "execution" -> Execution_JsonCodec.instance.encode(ctx, value.execution)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Task] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              acceptance <- getField(jsonObject, "acceptance").flatMap(v => AcceptanceInput_JsonCodec.circeDecoder(v.hcursor))
              execution <- getField(jsonObject, "execution").flatMap(v => Execution_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentInput.Task(text,acceptance,execution)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Task: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Task.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Task.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Task.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Task.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Task.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Task]] = Lazy(ContentInput.Task_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Task]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Task] = LazyInstance.value
    }
    
    
    object Task_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Task, BaboonBinCodec[ContentInput.Task]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Task): Unit = {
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
              {
                // acceptance: ontology.api/:#AcceptanceInput
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                AcceptanceInput_UEBACodec.instance.encode(ctx, fakeWriter, value.acceptance)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // execution: ontology.api/:#Execution
                val before = writeMemoryStream.size()
                Execution_UEBACodec.instance.encode(ctx, fakeWriter, value.execution)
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
          BaboonBinTools.writeString(writer, value.text)
          AcceptanceInput_UEBACodec.instance.encode(ctx, writer, value.acceptance)
          Execution_UEBACodec.instance.encode(ctx, writer, value.execution)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Task] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Task(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              acceptance = AcceptanceInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
              execution = Execution_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // acceptance: ontology.api/:#AcceptanceInput
        2
      }
    
      def baboonDomainVersion: String = ContentInput.Task.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Task.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Task.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Task.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Task.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Task]] = Lazy(ContentInput.Task_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Task]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Task] = LazyInstance.value
    }
         
    
    final case class Statement(
      text: String,
      modality: Modality
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Statement.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Statement.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Statement.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Statement.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Statement.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Statement.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Statement.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Statement.baboonAdtType
    }
    
    object Statement {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Statement"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Statement] = ContentInput.Statement_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Statement] = ContentInput.Statement_UEBACodec.instance
    }
    
    object Statement_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Statement, BaboonJsonCodec[ContentInput.Statement]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Statement): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "modality" -> Modality_JsonCodec.instance.encode(ctx, value.modality)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Statement] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              modality <- getField(jsonObject, "modality").flatMap(v => Modality_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentInput.Statement(text,modality)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Statement: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Statement.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Statement.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Statement.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Statement.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Statement.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Statement]] = Lazy(ContentInput.Statement_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Statement]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Statement] = LazyInstance.value
    }
    
    
    object Statement_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Statement, BaboonBinCodec[ContentInput.Statement]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Statement): Unit = {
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
              {
                // modality: ontology.api/:#Modality
                val before = writeMemoryStream.size()
                Modality_UEBACodec.instance.encode(ctx, fakeWriter, value.modality)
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
          BaboonBinTools.writeString(writer, value.text)
          Modality_UEBACodec.instance.encode(ctx, writer, value.modality)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Statement] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Statement(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              modality = Modality_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        1
      }
    
      def baboonDomainVersion: String = ContentInput.Statement.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Statement.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Statement.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Statement.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Statement.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Statement]] = Lazy(ContentInput.Statement_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Statement]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Statement] = LazyInstance.value
    }
         
    
    final case class Hypothesis(
      text: String,
      prediction: String
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Hypothesis.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Hypothesis.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Hypothesis.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Hypothesis.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Hypothesis.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Hypothesis.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Hypothesis.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Hypothesis.baboonAdtType
    }
    
    object Hypothesis {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Hypothesis"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Hypothesis] = ContentInput.Hypothesis_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Hypothesis] = ContentInput.Hypothesis_UEBACodec.instance
    }
    
    object Hypothesis_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Hypothesis, BaboonJsonCodec[ContentInput.Hypothesis]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Hypothesis): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "prediction" -> Json.fromString(value.prediction)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Hypothesis] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              prediction <- getField(jsonObject, "prediction").flatMap(v => decodeString(v.hcursor))
            } yield ContentInput.Hypothesis(text,prediction)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Hypothesis: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Hypothesis.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Hypothesis.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Hypothesis.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Hypothesis.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Hypothesis.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Hypothesis]] = Lazy(ContentInput.Hypothesis_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Hypothesis]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Hypothesis] = LazyInstance.value
    }
    
    
    object Hypothesis_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Hypothesis, BaboonBinCodec[ContentInput.Hypothesis]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Hypothesis): Unit = {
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
              {
                // prediction: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.prediction)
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
          BaboonBinTools.writeString(writer, value.prediction)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Hypothesis] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Hypothesis(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              prediction = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // prediction: #str
        2
      }
    
      def baboonDomainVersion: String = ContentInput.Hypothesis.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Hypothesis.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Hypothesis.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Hypothesis.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Hypothesis.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Hypothesis]] = Lazy(ContentInput.Hypothesis_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Hypothesis]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Hypothesis] = LazyInstance.value
    }
         
    
    final case class Defect(
      text: String,
      observed: String,
      expected: String,
      reproduction: String,
      affected: List[Target],
      correction: Correction
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Defect.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Defect.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Defect.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Defect.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Defect.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Defect.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Defect.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Defect.baboonAdtType
    }
    
    object Defect {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Defect"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Defect] = ContentInput.Defect_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Defect] = ContentInput.Defect_UEBACodec.instance
    }
    
    object Defect_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Defect, BaboonJsonCodec[ContentInput.Defect]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Defect): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "observed" -> Json.fromString(value.observed),
          "expected" -> Json.fromString(value.expected),
          "reproduction" -> Json.fromString(value.reproduction),
          "affected" -> Json.fromValues(value.affected.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "correction" -> Correction_JsonCodec.instance.encode(ctx, value.correction)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Defect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              observed <- getField(jsonObject, "observed").flatMap(v => decodeString(v.hcursor))
              expected <- getField(jsonObject, "expected").flatMap(v => decodeString(v.hcursor))
              reproduction <- getField(jsonObject, "reproduction").flatMap(v => decodeString(v.hcursor))
              affected <- getField(jsonObject, "affected").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              correction <- getField(jsonObject, "correction").flatMap(v => Correction_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentInput.Defect(text,observed,expected,reproduction,affected,correction)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Defect: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Defect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Defect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Defect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Defect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Defect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Defect]] = Lazy(ContentInput.Defect_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Defect]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Defect] = LazyInstance.value
    }
    
    
    object Defect_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Defect, BaboonBinCodec[ContentInput.Defect]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Defect): Unit = {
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
              {
                // observed: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.observed)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // expected: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.expected)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // reproduction: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.reproduction)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // affected: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.affected.size)
                value.affected.foreach {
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
                // correction: ontology.api/:#Correction
                val before = writeMemoryStream.size()
                Correction_UEBACodec.instance.encode(ctx, fakeWriter, value.correction)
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
          BaboonBinTools.writeString(writer, value.text)
          BaboonBinTools.writeString(writer, value.observed)
          BaboonBinTools.writeString(writer, value.expected)
          BaboonBinTools.writeString(writer, value.reproduction)
          writer.writeInt(value.affected.size)
          value.affected.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          Correction_UEBACodec.instance.encode(ctx, writer, value.correction)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Defect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Defect(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              observed = _root_.ponygirls.wire.Ueba.string(wire),
              expected = _root_.ponygirls.wire.Ueba.string(wire),
              reproduction = _root_.ponygirls.wire.Ueba.string(wire),
              affected = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              correction = Correction_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // observed: #str
        // expected: #str
        // reproduction: #str
        // affected: #lst[ontology.api/:#Target]
        5
      }
    
      def baboonDomainVersion: String = ContentInput.Defect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Defect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Defect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Defect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Defect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Defect]] = Lazy(ContentInput.Defect_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Defect]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Defect] = LazyInstance.value
    }
         
    
    final case class Question(
      text: String,
      alternatives: List[String],
      answer: Option[String],
      escalation: Escalation
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Question.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Question.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Question.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Question.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Question.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Question.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Question.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Question.baboonAdtType
    }
    
    object Question {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Question"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Question] = ContentInput.Question_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Question] = ContentInput.Question_UEBACodec.instance
    }
    
    object Question_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Question, BaboonJsonCodec[ContentInput.Question]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Question): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "alternatives" -> Json.fromValues(value.alternatives.map(e => Json.fromString(e))),
          "answer" -> value.answer.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "escalation" -> Escalation_JsonCodec.instance.encode(ctx, value.escalation)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Question] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              alternatives <- getField(jsonObject, "alternatives").flatMap(v => decodeList(decodeString)(v.hcursor))
              answer <- getField(jsonObject, "answer").flatMap(v => decodeOption(decodeString)(v.hcursor))
              escalation <- getField(jsonObject, "escalation").flatMap(v => Escalation_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentInput.Question(text,alternatives,answer,escalation)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Question: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Question.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Question.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Question.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Question.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Question.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Question]] = Lazy(ContentInput.Question_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Question]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Question] = LazyInstance.value
    }
    
    
    object Question_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Question, BaboonBinCodec[ContentInput.Question]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Question): Unit = {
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
              {
                // alternatives: #lst[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.alternatives.size)
                value.alternatives.foreach {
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
                // answer: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.answer.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.answer.get)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // escalation: ontology.api/:#Escalation
                val before = writeMemoryStream.size()
                Escalation_UEBACodec.instance.encode(ctx, fakeWriter, value.escalation)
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
          BaboonBinTools.writeString(writer, value.text)
          writer.writeInt(value.alternatives.size)
          value.alternatives.foreach {
            i =>
              BaboonBinTools.writeString(writer, i)
          }
          if (value.answer.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.answer.get)
          }
          Escalation_UEBACodec.instance.encode(ctx, writer, value.escalation)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Question] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Question(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              alternatives = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
              answer = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              escalation = Escalation_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // alternatives: #lst[#str]
        // answer: #opt[#str]
        3
      }
    
      def baboonDomainVersion: String = ContentInput.Question.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Question.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Question.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Question.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Question.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Question]] = Lazy(ContentInput.Question_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Question]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Question] = LazyInstance.value
    }
         
    
    final case class Decision(
      text: String,
      alternatives: List[String],
      rationale: String
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Decision.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Decision.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Decision.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Decision.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Decision.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Decision.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Decision.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Decision.baboonAdtType
    }
    
    object Decision {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Decision"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Decision] = ContentInput.Decision_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Decision] = ContentInput.Decision_UEBACodec.instance
    }
    
    object Decision_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Decision, BaboonJsonCodec[ContentInput.Decision]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Decision): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "alternatives" -> Json.fromValues(value.alternatives.map(e => Json.fromString(e))),
          "rationale" -> Json.fromString(value.rationale)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Decision] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              alternatives <- getField(jsonObject, "alternatives").flatMap(v => decodeList(decodeString)(v.hcursor))
              rationale <- getField(jsonObject, "rationale").flatMap(v => decodeString(v.hcursor))
            } yield ContentInput.Decision(text,alternatives,rationale)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Decision: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Decision.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Decision.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Decision.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Decision.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Decision.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Decision]] = Lazy(ContentInput.Decision_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Decision]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Decision] = LazyInstance.value
    }
    
    
    object Decision_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Decision, BaboonBinCodec[ContentInput.Decision]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Decision): Unit = {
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
              {
                // alternatives: #lst[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.alternatives.size)
                value.alternatives.foreach {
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
                // rationale: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.rationale)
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
          writer.writeInt(value.alternatives.size)
          value.alternatives.foreach {
            i =>
              BaboonBinTools.writeString(writer, i)
          }
          BaboonBinTools.writeString(writer, value.rationale)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Decision] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Decision(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              alternatives = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
              rationale = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // alternatives: #lst[#str]
        // rationale: #str
        3
      }
    
      def baboonDomainVersion: String = ContentInput.Decision.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Decision.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Decision.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Decision.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Decision.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Decision]] = Lazy(ContentInput.Decision_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Decision]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Decision] = LazyInstance.value
    }
         
    
    final case class Review(
      text: String,
      findings: List[String],
      subjects: List[Target],
      basis: List[Target],
      uncertainty: String,
      assessment: Assessment
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Review.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Review.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Review.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Review.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Review.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Review.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Review.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Review.baboonAdtType
    }
    
    object Review {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Review"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Review] = ContentInput.Review_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Review] = ContentInput.Review_UEBACodec.instance
    }
    
    object Review_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Review, BaboonJsonCodec[ContentInput.Review]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Review): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "findings" -> Json.fromValues(value.findings.map(e => Json.fromString(e))),
          "subjects" -> Json.fromValues(value.subjects.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "basis" -> Json.fromValues(value.basis.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "uncertainty" -> Json.fromString(value.uncertainty),
          "assessment" -> Assessment_JsonCodec.instance.encode(ctx, value.assessment)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Review] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              findings <- getField(jsonObject, "findings").flatMap(v => decodeList(decodeString)(v.hcursor))
              subjects <- getField(jsonObject, "subjects").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              uncertainty <- getField(jsonObject, "uncertainty").flatMap(v => decodeString(v.hcursor))
              assessment <- getField(jsonObject, "assessment").flatMap(v => Assessment_JsonCodec.circeDecoder(v.hcursor))
            } yield ContentInput.Review(text,findings,subjects,basis,uncertainty,assessment)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Review: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Review.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Review.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Review.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Review.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Review.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Review]] = Lazy(ContentInput.Review_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Review]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Review] = LazyInstance.value
    }
    
    
    object Review_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Review, BaboonBinCodec[ContentInput.Review]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Review): Unit = {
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
              {
                // findings: #lst[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.findings.size)
                value.findings.foreach {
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
                // subjects: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.subjects.size)
                value.subjects.foreach {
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
              {
                // assessment: ontology.api/:#Assessment
                val before = writeMemoryStream.size()
                Assessment_UEBACodec.instance.encode(ctx, fakeWriter, value.assessment)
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
          BaboonBinTools.writeString(writer, value.text)
          writer.writeInt(value.findings.size)
          value.findings.foreach {
            i =>
              BaboonBinTools.writeString(writer, i)
          }
          writer.writeInt(value.subjects.size)
          value.subjects.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          writer.writeInt(value.basis.size)
          value.basis.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          BaboonBinTools.writeString(writer, value.uncertainty)
          Assessment_UEBACodec.instance.encode(ctx, writer, value.assessment)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Review] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Review(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              findings = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
              subjects = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              uncertainty = _root_.ponygirls.wire.Ueba.string(wire),
              assessment = Assessment_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // findings: #lst[#str]
        // subjects: #lst[ontology.api/:#Target]
        // basis: #lst[ontology.api/:#Target]
        // uncertainty: #str
        5
      }
    
      def baboonDomainVersion: String = ContentInput.Review.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Review.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Review.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Review.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Review.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Review]] = Lazy(ContentInput.Review_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Review]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Review] = LazyInstance.value
    }
         
    
    final case class Conflict(
      text: String,
      subjects: List[Target],
      status: ConflictState,
      resolution: Option[String],
      uncertainty: String
    ) extends ContentInput with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ContentInput.Conflict.baboonDomainVersion
      override def baboonDomainIdentifier: String = ContentInput.Conflict.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ContentInput.Conflict.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ContentInput.Conflict.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ContentInput.Conflict.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ContentInput.Conflict.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ContentInput.Conflict.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Conflict.baboonAdtType
    }
    
    object Conflict {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#ContentInput]#Conflict"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#ContentInput"
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.getClass
      def codecJson: BaboonJsonCodec[ContentInput.Conflict] = ContentInput.Conflict_JsonCodec.instance
      def codecUeba: BaboonBinCodec[ContentInput.Conflict] = ContentInput.Conflict_UEBACodec.instance
    }
    
    object Conflict_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ContentInput.Conflict, BaboonJsonCodec[ContentInput.Conflict]] {
      def encode(ctx: BaboonCodecContext, value: ContentInput.Conflict): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "subjects" -> Json.fromValues(value.subjects.map(e => Target_JsonCodec.instance.encode(ctx, e))),
          "status" -> ConflictState_JsonCodec.instance.encode(ctx, value.status),
          "resolution" -> value.resolution.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "uncertainty" -> Json.fromString(value.uncertainty)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput.Conflict] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              subjects <- getField(jsonObject, "subjects").flatMap(v => decodeList(Target_JsonCodec.circeDecoder)(v.hcursor))
              status <- getField(jsonObject, "status").flatMap(v => ConflictState_JsonCodec.circeDecoder(v.hcursor))
              resolution <- getField(jsonObject, "resolution").flatMap(v => decodeOption(decodeString)(v.hcursor))
              uncertainty <- getField(jsonObject, "uncertainty").flatMap(v => decodeString(v.hcursor))
            } yield ContentInput.Conflict(text,subjects,status,resolution,uncertainty)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Conflict: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ContentInput.Conflict.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Conflict.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Conflict.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Conflict.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Conflict.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput.Conflict]] = Lazy(ContentInput.Conflict_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput.Conflict]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ContentInput.Conflict] = LazyInstance.value
    }
    
    
    object Conflict_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[ContentInput.Conflict, BaboonBinCodec[ContentInput.Conflict]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput.Conflict): Unit = {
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
              {
                // subjects: #lst[ontology.api/:#Target]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.subjects.size)
                value.subjects.foreach {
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
                // status: ontology.api/:#ConflictState
                val before = writeMemoryStream.size()
                ConflictState_UEBACodec.instance.encode(ctx, fakeWriter, value.status)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 1, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.text)
          writer.writeInt(value.subjects.size)
          value.subjects.foreach {
            i =>
              Target_UEBACodec.instance.encode(ctx, writer, i)
          }
          ConflictState_UEBACodec.instance.encode(ctx, writer, value.status)
          if (value.resolution.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.resolution.get)
          }
          BaboonBinTools.writeString(writer, value.uncertainty)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput.Conflict] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            ContentInput.Conflict(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              subjects = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Target_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              status = ConflictState_UEBACodec.instance.decode(ctx, wire).toTry.get,
              resolution = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              uncertainty = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // subjects: #lst[ontology.api/:#Target]
        // resolution: #opt[#str]
        // uncertainty: #str
        4
      }
    
      def baboonDomainVersion: String = ContentInput.Conflict.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ContentInput.Conflict.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ContentInput.Conflict.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ContentInput.Conflict.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ContentInput.Conflict.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput.Conflict]] = Lazy(ContentInput.Conflict_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput.Conflict]] = cachedLazyInstance
      override def instance: BaboonBinCodec[ContentInput.Conflict] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ContentInput"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ContentInput] = ContentInput_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ContentInput] = ContentInput_UEBACodec.instance
  }
  
  object ContentInput_JsonCodec extends BaboonJsonCodec.BaseGenerated[ContentInput, BaboonJsonCodec[ContentInput]] {
    def encode(ctx: BaboonCodecContext, value: ContentInput): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case outcome: ContentInput.Outcome => Json.obj("Outcome" -> ContentInput.Outcome_JsonCodec.instance.encode(ctx, outcome))
        
        case constraint: ContentInput.Constraint => Json.obj("Constraint" -> ContentInput.Constraint_JsonCodec.instance.encode(ctx, constraint))
        
        case task: ContentInput.Task => Json.obj("Task" -> ContentInput.Task_JsonCodec.instance.encode(ctx, task))
        
        case statement: ContentInput.Statement => Json.obj("Statement" -> ContentInput.Statement_JsonCodec.instance.encode(ctx, statement))
        
        case hypothesis: ContentInput.Hypothesis => Json.obj("Hypothesis" -> ContentInput.Hypothesis_JsonCodec.instance.encode(ctx, hypothesis))
        
        case defect: ContentInput.Defect => Json.obj("Defect" -> ContentInput.Defect_JsonCodec.instance.encode(ctx, defect))
        
        case question: ContentInput.Question => Json.obj("Question" -> ContentInput.Question_JsonCodec.instance.encode(ctx, question))
        
        case decision: ContentInput.Decision => Json.obj("Decision" -> ContentInput.Decision_JsonCodec.instance.encode(ctx, decision))
        
        case review: ContentInput.Review => Json.obj("Review" -> ContentInput.Review_JsonCodec.instance.encode(ctx, review))
        
        case conflict: ContentInput.Conflict => Json.obj("Conflict" -> ContentInput.Conflict_JsonCodec.instance.encode(ctx, conflict))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Outcome" =>
                  ContentInput.Outcome_JsonCodec.instance.decode(ctx, json)
                
                case "Constraint" =>
                  ContentInput.Constraint_JsonCodec.instance.decode(ctx, json)
                
                case "Task" =>
                  ContentInput.Task_JsonCodec.instance.decode(ctx, json)
                
                case "Statement" =>
                  ContentInput.Statement_JsonCodec.instance.decode(ctx, json)
                
                case "Hypothesis" =>
                  ContentInput.Hypothesis_JsonCodec.instance.decode(ctx, json)
                
                case "Defect" =>
                  ContentInput.Defect_JsonCodec.instance.decode(ctx, json)
                
                case "Question" =>
                  ContentInput.Question_JsonCodec.instance.decode(ctx, json)
                
                case "Decision" =>
                  ContentInput.Decision_JsonCodec.instance.decode(ctx, json)
                
                case "Review" =>
                  ContentInput.Review_JsonCodec.instance.decode(ctx, json)
                
                case "Conflict" =>
                  ContentInput.Conflict_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentInput: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentInput: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentInput: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ContentInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentInput]] = Lazy(ContentInput_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentInput]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ContentInput] = LazyInstance.value
  }
  
  
  object ContentInput_UEBACodec extends BaboonBinCodec.BaseGenerated[ContentInput, BaboonBinCodec[ContentInput]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentInput): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case outcome: ContentInput.Outcome => writer.writeByte(0)
          ContentInput.Outcome_UEBACodec.instance.encode(ctx, writer, outcome)
        case constraint: ContentInput.Constraint => writer.writeByte(1)
          ContentInput.Constraint_UEBACodec.instance.encode(ctx, writer, constraint)
        case task: ContentInput.Task => writer.writeByte(2)
          ContentInput.Task_UEBACodec.instance.encode(ctx, writer, task)
        case statement: ContentInput.Statement => writer.writeByte(3)
          ContentInput.Statement_UEBACodec.instance.encode(ctx, writer, statement)
        case hypothesis: ContentInput.Hypothesis => writer.writeByte(4)
          ContentInput.Hypothesis_UEBACodec.instance.encode(ctx, writer, hypothesis)
        case defect: ContentInput.Defect => writer.writeByte(5)
          ContentInput.Defect_UEBACodec.instance.encode(ctx, writer, defect)
        case question: ContentInput.Question => writer.writeByte(6)
          ContentInput.Question_UEBACodec.instance.encode(ctx, writer, question)
        case decision: ContentInput.Decision => writer.writeByte(7)
          ContentInput.Decision_UEBACodec.instance.encode(ctx, writer, decision)
        case review: ContentInput.Review => writer.writeByte(8)
          ContentInput.Review_UEBACodec.instance.encode(ctx, writer, review)
        case conflict: ContentInput.Conflict => writer.writeByte(9)
          ContentInput.Conflict_UEBACodec.instance.encode(ctx, writer, conflict)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => ContentInput.Outcome_UEBACodec.instance.decode(ctx, wire)
        case 1 => ContentInput.Constraint_UEBACodec.instance.decode(ctx, wire)
        case 2 => ContentInput.Task_UEBACodec.instance.decode(ctx, wire)
        case 3 => ContentInput.Statement_UEBACodec.instance.decode(ctx, wire)
        case 4 => ContentInput.Hypothesis_UEBACodec.instance.decode(ctx, wire)
        case 5 => ContentInput.Defect_UEBACodec.instance.decode(ctx, wire)
        case 6 => ContentInput.Question_UEBACodec.instance.decode(ctx, wire)
        case 7 => ContentInput.Decision_UEBACodec.instance.decode(ctx, wire)
        case 8 => ContentInput.Review_UEBACodec.instance.decode(ctx, wire)
        case 9 => ContentInput.Conflict_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ContentInput: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = ContentInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentInput]] = Lazy(ContentInput_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ContentInput]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ContentInput] = LazyInstance.value
  }
}