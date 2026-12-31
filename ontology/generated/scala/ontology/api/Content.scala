import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}

import java.io.ByteArrayOutputStream

package ontology.api {
  sealed trait Content extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Content.baboonDomainVersion
    override def baboonDomainIdentifier: String = Content.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Content.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Content.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Content.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Content.baboonMinReaderVersions
  }
  
  object Content {
    final case class Outcome(
      text: String,
      acceptance: Acceptance,
      force: Force
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Outcome.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Outcome.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Outcome.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Outcome.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Outcome.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Outcome.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Outcome.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Outcome.baboonAdtType
    }
    
    object Outcome {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Outcome"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Outcome] = Content.Outcome_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Outcome] = Content.Outcome_UEBACodec.instance
    }
    
    object Outcome_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Outcome, BaboonJsonCodec[Content.Outcome]] {
      def encode(ctx: BaboonCodecContext, value: Content.Outcome): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "acceptance" -> Acceptance_JsonCodec.instance.encode(ctx, value.acceptance),
          "force" -> Force_JsonCodec.instance.encode(ctx, value.force)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Outcome] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              acceptance <- getField(jsonObject, "acceptance").flatMap(v => Acceptance_JsonCodec.circeDecoder(v.hcursor))
              force <- getField(jsonObject, "force").flatMap(v => Force_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Outcome(text,acceptance,force)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Outcome: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Outcome.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Outcome.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Outcome.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Outcome.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Outcome.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Outcome]] = Lazy(Content.Outcome_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Outcome]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Outcome] = LazyInstance.value
    }
    
    
    object Outcome_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Outcome, BaboonBinCodec[Content.Outcome]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Outcome): Unit = {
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
                // acceptance: ontology.api/:#Acceptance
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Acceptance_UEBACodec.instance.encode(ctx, fakeWriter, value.acceptance)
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
          Acceptance_UEBACodec.instance.encode(ctx, writer, value.acceptance)
          Force_UEBACodec.instance.encode(ctx, writer, value.force)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Outcome] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Outcome(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              acceptance = Acceptance_UEBACodec.instance.decode(ctx, wire).toTry.get,
              force = Force_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // acceptance: ontology.api/:#Acceptance
        2
      }
    
      def baboonDomainVersion: String = Content.Outcome.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Outcome.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Outcome.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Outcome.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Outcome.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Outcome]] = Lazy(Content.Outcome_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Outcome]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Outcome] = LazyInstance.value
    }
         
    
    final case class Constraint(
      text: String,
      polarity: Polarity,
      force: Force
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Constraint.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Constraint.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Constraint.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Constraint.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Constraint.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Constraint.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Constraint.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Constraint.baboonAdtType
    }
    
    object Constraint {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Constraint"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Constraint] = Content.Constraint_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Constraint] = Content.Constraint_UEBACodec.instance
    }
    
    object Constraint_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Constraint, BaboonJsonCodec[Content.Constraint]] {
      def encode(ctx: BaboonCodecContext, value: Content.Constraint): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "polarity" -> Polarity_JsonCodec.instance.encode(ctx, value.polarity),
          "force" -> Force_JsonCodec.instance.encode(ctx, value.force)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Constraint] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              polarity <- getField(jsonObject, "polarity").flatMap(v => Polarity_JsonCodec.circeDecoder(v.hcursor))
              force <- getField(jsonObject, "force").flatMap(v => Force_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Constraint(text,polarity,force)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Constraint: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Constraint.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Constraint.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Constraint.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Constraint.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Constraint.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Constraint]] = Lazy(Content.Constraint_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Constraint]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Constraint] = LazyInstance.value
    }
    
    
    object Constraint_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Constraint, BaboonBinCodec[Content.Constraint]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Constraint): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Constraint] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Constraint(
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
    
      def baboonDomainVersion: String = Content.Constraint.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Constraint.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Constraint.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Constraint.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Constraint.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Constraint]] = Lazy(Content.Constraint_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Constraint]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Constraint] = LazyInstance.value
    }
         
    
    final case class Task(
      text: String,
      acceptance: Acceptance,
      execution: Execution
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Task.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Task.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Task.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Task.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Task.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Task.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Task.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Task.baboonAdtType
    }
    
    object Task {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Task"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Task] = Content.Task_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Task] = Content.Task_UEBACodec.instance
    }
    
    object Task_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Task, BaboonJsonCodec[Content.Task]] {
      def encode(ctx: BaboonCodecContext, value: Content.Task): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "acceptance" -> Acceptance_JsonCodec.instance.encode(ctx, value.acceptance),
          "execution" -> Execution_JsonCodec.instance.encode(ctx, value.execution)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Task] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              acceptance <- getField(jsonObject, "acceptance").flatMap(v => Acceptance_JsonCodec.circeDecoder(v.hcursor))
              execution <- getField(jsonObject, "execution").flatMap(v => Execution_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Task(text,acceptance,execution)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Task: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Task.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Task.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Task.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Task.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Task.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Task]] = Lazy(Content.Task_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Task]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Task] = LazyInstance.value
    }
    
    
    object Task_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Task, BaboonBinCodec[Content.Task]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Task): Unit = {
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
                // acceptance: ontology.api/:#Acceptance
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                Acceptance_UEBACodec.instance.encode(ctx, fakeWriter, value.acceptance)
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
          Acceptance_UEBACodec.instance.encode(ctx, writer, value.acceptance)
          Execution_UEBACodec.instance.encode(ctx, writer, value.execution)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Task] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Task(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              acceptance = Acceptance_UEBACodec.instance.decode(ctx, wire).toTry.get,
              execution = Execution_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // acceptance: ontology.api/:#Acceptance
        2
      }
    
      def baboonDomainVersion: String = Content.Task.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Task.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Task.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Task.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Task.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Task]] = Lazy(Content.Task_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Task]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Task] = LazyInstance.value
    }
         
    
    final case class Statement(
      text: String,
      modality: Modality
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Statement.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Statement.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Statement.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Statement.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Statement.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Statement.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Statement.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Statement.baboonAdtType
    }
    
    object Statement {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Statement"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Statement] = Content.Statement_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Statement] = Content.Statement_UEBACodec.instance
    }
    
    object Statement_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Statement, BaboonJsonCodec[Content.Statement]] {
      def encode(ctx: BaboonCodecContext, value: Content.Statement): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "modality" -> Modality_JsonCodec.instance.encode(ctx, value.modality)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Statement] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              modality <- getField(jsonObject, "modality").flatMap(v => Modality_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Statement(text,modality)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Statement: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Statement.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Statement.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Statement.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Statement.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Statement.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Statement]] = Lazy(Content.Statement_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Statement]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Statement] = LazyInstance.value
    }
    
    
    object Statement_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Statement, BaboonBinCodec[Content.Statement]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Statement): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Statement] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Statement(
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
    
      def baboonDomainVersion: String = Content.Statement.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Statement.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Statement.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Statement.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Statement.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Statement]] = Lazy(Content.Statement_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Statement]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Statement] = LazyInstance.value
    }
         
    
    final case class Hypothesis(
      text: String,
      prediction: String
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Hypothesis.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Hypothesis.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Hypothesis.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Hypothesis.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Hypothesis.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Hypothesis.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Hypothesis.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Hypothesis.baboonAdtType
    }
    
    object Hypothesis {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Hypothesis"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Hypothesis] = Content.Hypothesis_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Hypothesis] = Content.Hypothesis_UEBACodec.instance
    }
    
    object Hypothesis_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Hypothesis, BaboonJsonCodec[Content.Hypothesis]] {
      def encode(ctx: BaboonCodecContext, value: Content.Hypothesis): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "prediction" -> Json.fromString(value.prediction)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Hypothesis] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              prediction <- getField(jsonObject, "prediction").flatMap(v => decodeString(v.hcursor))
            } yield Content.Hypothesis(text,prediction)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Hypothesis: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Hypothesis.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Hypothesis.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Hypothesis.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Hypothesis.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Hypothesis.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Hypothesis]] = Lazy(Content.Hypothesis_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Hypothesis]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Hypothesis] = LazyInstance.value
    }
    
    
    object Hypothesis_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Hypothesis, BaboonBinCodec[Content.Hypothesis]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Hypothesis): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Hypothesis] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Hypothesis(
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
    
      def baboonDomainVersion: String = Content.Hypothesis.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Hypothesis.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Hypothesis.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Hypothesis.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Hypothesis.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Hypothesis]] = Lazy(Content.Hypothesis_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Hypothesis]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Hypothesis] = LazyInstance.value
    }
         
    
    final case class Defect(
      text: String,
      observed: String,
      expected: String,
      reproduction: String,
      affected: List[Ref],
      correction: Correction
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Defect.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Defect.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Defect.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Defect.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Defect.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Defect.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Defect.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Defect.baboonAdtType
    }
    
    object Defect {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Defect"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Defect] = Content.Defect_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Defect] = Content.Defect_UEBACodec.instance
    }
    
    object Defect_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Defect, BaboonJsonCodec[Content.Defect]] {
      def encode(ctx: BaboonCodecContext, value: Content.Defect): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "observed" -> Json.fromString(value.observed),
          "expected" -> Json.fromString(value.expected),
          "reproduction" -> Json.fromString(value.reproduction),
          "affected" -> Json.fromValues(value.affected.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
          "correction" -> Correction_JsonCodec.instance.encode(ctx, value.correction)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Defect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              observed <- getField(jsonObject, "observed").flatMap(v => decodeString(v.hcursor))
              expected <- getField(jsonObject, "expected").flatMap(v => decodeString(v.hcursor))
              reproduction <- getField(jsonObject, "reproduction").flatMap(v => decodeString(v.hcursor))
              affected <- getField(jsonObject, "affected").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
              correction <- getField(jsonObject, "correction").flatMap(v => Correction_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Defect(text,observed,expected,reproduction,affected,correction)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Defect: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Defect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Defect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Defect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Defect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Defect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Defect]] = Lazy(Content.Defect_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Defect]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Defect] = LazyInstance.value
    }
    
    
    object Defect_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Defect, BaboonBinCodec[Content.Defect]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Defect): Unit = {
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
                // affected: #lst[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.affected.size)
                value.affected.foreach {
                  i =>
                    Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
              Ref_UEBACodec.instance.encode(ctx, writer, i)
          }
          Correction_UEBACodec.instance.encode(ctx, writer, value.correction)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Defect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Defect(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              observed = _root_.ponygirls.wire.Ueba.string(wire),
              expected = _root_.ponygirls.wire.Ueba.string(wire),
              reproduction = _root_.ponygirls.wire.Ueba.string(wire),
              affected = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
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
        // affected: #lst[ontology.api/:#Ref]
        5
      }
    
      def baboonDomainVersion: String = Content.Defect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Defect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Defect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Defect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Defect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Defect]] = Lazy(Content.Defect_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Defect]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Defect] = LazyInstance.value
    }
         
    
    final case class Question(
      text: String,
      alternatives: List[String],
      answer: Option[String],
      escalation: Escalation
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Question.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Question.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Question.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Question.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Question.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Question.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Question.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Question.baboonAdtType
    }
    
    object Question {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Question"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Question] = Content.Question_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Question] = Content.Question_UEBACodec.instance
    }
    
    object Question_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Question, BaboonJsonCodec[Content.Question]] {
      def encode(ctx: BaboonCodecContext, value: Content.Question): Json = {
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
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Question] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              alternatives <- getField(jsonObject, "alternatives").flatMap(v => decodeList(decodeString)(v.hcursor))
              answer <- getField(jsonObject, "answer").flatMap(v => decodeOption(decodeString)(v.hcursor))
              escalation <- getField(jsonObject, "escalation").flatMap(v => Escalation_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Question(text,alternatives,answer,escalation)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Question: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Question.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Question.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Question.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Question.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Question.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Question]] = Lazy(Content.Question_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Question]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Question] = LazyInstance.value
    }
    
    
    object Question_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Question, BaboonBinCodec[Content.Question]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Question): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Question] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Question(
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
    
      def baboonDomainVersion: String = Content.Question.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Question.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Question.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Question.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Question.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Question]] = Lazy(Content.Question_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Question]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Question] = LazyInstance.value
    }
         
    
    final case class Decision(
      text: String,
      alternatives: List[String],
      rationale: String
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Decision.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Decision.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Decision.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Decision.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Decision.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Decision.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Decision.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Decision.baboonAdtType
    }
    
    object Decision {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Decision"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Decision] = Content.Decision_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Decision] = Content.Decision_UEBACodec.instance
    }
    
    object Decision_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Decision, BaboonJsonCodec[Content.Decision]] {
      def encode(ctx: BaboonCodecContext, value: Content.Decision): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "alternatives" -> Json.fromValues(value.alternatives.map(e => Json.fromString(e))),
          "rationale" -> Json.fromString(value.rationale)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Decision] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              alternatives <- getField(jsonObject, "alternatives").flatMap(v => decodeList(decodeString)(v.hcursor))
              rationale <- getField(jsonObject, "rationale").flatMap(v => decodeString(v.hcursor))
            } yield Content.Decision(text,alternatives,rationale)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Decision: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Decision.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Decision.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Decision.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Decision.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Decision.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Decision]] = Lazy(Content.Decision_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Decision]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Decision] = LazyInstance.value
    }
    
    
    object Decision_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Decision, BaboonBinCodec[Content.Decision]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Decision): Unit = {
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Decision] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Decision(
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
    
      def baboonDomainVersion: String = Content.Decision.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Decision.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Decision.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Decision.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Decision.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Decision]] = Lazy(Content.Decision_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Decision]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Decision] = LazyInstance.value
    }
         
    
    final case class Review(
      text: String,
      findings: List[String],
      subjects: List[Ref],
      basis: List[Ref],
      uncertainty: String,
      assessment: Assessment
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Review.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Review.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Review.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Review.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Review.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Review.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Review.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Review.baboonAdtType
    }
    
    object Review {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Review"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Review] = Content.Review_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Review] = Content.Review_UEBACodec.instance
    }
    
    object Review_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Review, BaboonJsonCodec[Content.Review]] {
      def encode(ctx: BaboonCodecContext, value: Content.Review): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "findings" -> Json.fromValues(value.findings.map(e => Json.fromString(e))),
          "subjects" -> Json.fromValues(value.subjects.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
          "basis" -> Json.fromValues(value.basis.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
          "uncertainty" -> Json.fromString(value.uncertainty),
          "assessment" -> Assessment_JsonCodec.instance.encode(ctx, value.assessment)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Review] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              findings <- getField(jsonObject, "findings").flatMap(v => decodeList(decodeString)(v.hcursor))
              subjects <- getField(jsonObject, "subjects").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
              basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
              uncertainty <- getField(jsonObject, "uncertainty").flatMap(v => decodeString(v.hcursor))
              assessment <- getField(jsonObject, "assessment").flatMap(v => Assessment_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Review(text,findings,subjects,basis,uncertainty,assessment)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Review: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Review.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Review.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Review.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Review.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Review.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Review]] = Lazy(Content.Review_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Review]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Review] = LazyInstance.value
    }
    
    
    object Review_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Review, BaboonBinCodec[Content.Review]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Review): Unit = {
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
                // subjects: #lst[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.subjects.size)
                value.subjects.foreach {
                  i =>
                    Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
              Ref_UEBACodec.instance.encode(ctx, writer, i)
          }
          writer.writeInt(value.basis.size)
          value.basis.foreach {
            i =>
              Ref_UEBACodec.instance.encode(ctx, writer, i)
          }
          BaboonBinTools.writeString(writer, value.uncertainty)
          Assessment_UEBACodec.instance.encode(ctx, writer, value.assessment)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Review] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Review(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              findings = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
              subjects = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              uncertainty = _root_.ponygirls.wire.Ueba.string(wire),
              assessment = Assessment_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // findings: #lst[#str]
        // subjects: #lst[ontology.api/:#Ref]
        // basis: #lst[ontology.api/:#Ref]
        // uncertainty: #str
        5
      }
    
      def baboonDomainVersion: String = Content.Review.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Review.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Review.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Review.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Review.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Review]] = Lazy(Content.Review_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Review]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Review] = LazyInstance.value
    }
         
    
    final case class Source(
      text: String,
      context: List[Ref],
      rawDigest: String,
      descriptor: SourceDescriptor
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Source.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Source.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Source.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Source.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Source.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Source.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Source.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Source.baboonAdtType
    }
    
    object Source {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Source"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Source] = Content.Source_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Source] = Content.Source_UEBACodec.instance
    }
    
    object Source_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Source, BaboonJsonCodec[Content.Source]] {
      def encode(ctx: BaboonCodecContext, value: Content.Source): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "context" -> Json.fromValues(value.context.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
          "rawDigest" -> Json.fromString(value.rawDigest),
          "descriptor" -> SourceDescriptor_JsonCodec.instance.encode(ctx, value.descriptor)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Source] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              context <- getField(jsonObject, "context").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
              rawDigest <- getField(jsonObject, "rawDigest").flatMap(v => decodeString(v.hcursor))
              descriptor <- getField(jsonObject, "descriptor").flatMap(v => SourceDescriptor_JsonCodec.circeDecoder(v.hcursor))
            } yield Content.Source(text,context,rawDigest,descriptor)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Source: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Source.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Source.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Source.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Source.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Source.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Source]] = Lazy(Content.Source_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Source]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Source] = LazyInstance.value
    }
    
    
    object Source_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Source, BaboonBinCodec[Content.Source]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Source): Unit = {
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
                // context: #lst[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.context.size)
                value.context.foreach {
                  i =>
                    Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // rawDigest: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.rawDigest)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // descriptor: ontology.api/:#SourceDescriptor
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                SourceDescriptor_UEBACodec.instance.encode(ctx, fakeWriter, value.descriptor)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 2, "Invalid UEBA field length: " + length)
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
          writer.writeInt(value.context.size)
          value.context.foreach {
            i =>
              Ref_UEBACodec.instance.encode(ctx, writer, i)
          }
          BaboonBinTools.writeString(writer, value.rawDigest)
          SourceDescriptor_UEBACodec.instance.encode(ctx, writer, value.descriptor)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Source] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Source(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              context = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              rawDigest = _root_.ponygirls.wire.Ueba.string(wire),
              descriptor = SourceDescriptor_UEBACodec.instance.decode(ctx, wire).toTry.get
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // context: #lst[ontology.api/:#Ref]
        // rawDigest: #str
        // descriptor: ontology.api/:#SourceDescriptor
        4
      }
    
      def baboonDomainVersion: String = Content.Source.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Source.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Source.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Source.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Source.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Source]] = Lazy(Content.Source_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Source]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Source] = LazyInstance.value
    }
         
    
    final case class Artifact(
      text: String,
      digest: String,
      mediaType: String,
      locator: String,
      generation: Long
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Artifact.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Artifact.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Artifact.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Artifact.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Artifact.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Artifact.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Artifact.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Artifact.baboonAdtType
    }
    
    object Artifact {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Artifact"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Artifact] = Content.Artifact_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Artifact] = Content.Artifact_UEBACodec.instance
    }
    
    object Artifact_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Artifact, BaboonJsonCodec[Content.Artifact]] {
      def encode(ctx: BaboonCodecContext, value: Content.Artifact): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "digest" -> Json.fromString(value.digest),
          "mediaType" -> Json.fromString(value.mediaType),
          "locator" -> Json.fromString(value.locator),
          "generation" -> Json.fromString(value.generation.toString)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Artifact] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
              mediaType <- getField(jsonObject, "mediaType").flatMap(v => decodeString(v.hcursor))
              locator <- getField(jsonObject, "locator").flatMap(v => decodeString(v.hcursor))
              generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            } yield Content.Artifact(text,digest,mediaType,locator,generation)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Artifact: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Artifact.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Artifact.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Artifact.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Artifact.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Artifact.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Artifact]] = Lazy(Content.Artifact_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Artifact]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Artifact] = LazyInstance.value
    }
    
    
    object Artifact_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Artifact, BaboonBinCodec[Content.Artifact]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Artifact): Unit = {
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
                // digest: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.digest)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // mediaType: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.mediaType)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // locator: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.locator)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // generation: #i64
                val before = writeMemoryStream.size()
                fakeWriter.writeLong(value.generation)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 8, "Invalid UEBA field length: " + length)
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
          BaboonBinTools.writeString(writer, value.digest)
          BaboonBinTools.writeString(writer, value.mediaType)
          BaboonBinTools.writeString(writer, value.locator)
          writer.writeLong(value.generation)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Artifact] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Artifact(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              digest = _root_.ponygirls.wire.Ueba.string(wire),
              mediaType = _root_.ponygirls.wire.Ueba.string(wire),
              locator = _root_.ponygirls.wire.Ueba.string(wire),
              generation = wire.readLong()
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // digest: #str
        // mediaType: #str
        // locator: #str
        4
      }
    
      def baboonDomainVersion: String = Content.Artifact.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Artifact.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Artifact.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Artifact.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Artifact.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Artifact]] = Lazy(Content.Artifact_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Artifact]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Artifact] = LazyInstance.value
    }
         
    
    final case class Conflict(
      text: String,
      subjects: List[Ref],
      status: ConflictState,
      resolution: Option[String],
      uncertainty: String
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Conflict.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Conflict.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Conflict.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Conflict.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Conflict.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Conflict.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Conflict.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Conflict.baboonAdtType
    }
    
    object Conflict {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "ontology.api"
      def baboonTypeIdentifier: String = "ontology.api/[ontology.api/:#Content]#Conflict"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "ontology.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Conflict] = Content.Conflict_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Conflict] = Content.Conflict_UEBACodec.instance
    }
    
    object Conflict_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Conflict, BaboonJsonCodec[Content.Conflict]] {
      def encode(ctx: BaboonCodecContext, value: Content.Conflict): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text),
          "subjects" -> Json.fromValues(value.subjects.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
          "status" -> ConflictState_JsonCodec.instance.encode(ctx, value.status),
          "resolution" -> value.resolution.map(v => Json.fromString(v)).getOrElse(Json.Null),
          "uncertainty" -> Json.fromString(value.uncertainty)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Conflict] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
              subjects <- getField(jsonObject, "subjects").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
              status <- getField(jsonObject, "status").flatMap(v => ConflictState_JsonCodec.circeDecoder(v.hcursor))
              resolution <- getField(jsonObject, "resolution").flatMap(v => decodeOption(decodeString)(v.hcursor))
              uncertainty <- getField(jsonObject, "uncertainty").flatMap(v => decodeString(v.hcursor))
            } yield Content.Conflict(text,subjects,status,resolution,uncertainty)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Conflict: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Conflict.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Conflict.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Conflict.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Conflict.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Conflict.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Conflict]] = Lazy(Content.Conflict_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Conflict]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Conflict] = LazyInstance.value
    }
    
    
    object Conflict_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Conflict, BaboonBinCodec[Content.Conflict]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Conflict): Unit = {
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
                // subjects: #lst[ontology.api/:#Ref]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.subjects.size)
                value.subjects.foreach {
                  i =>
                    Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
              Ref_UEBACodec.instance.encode(ctx, writer, i)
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
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Conflict] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Conflict(
              text = _root_.ponygirls.wire.Ueba.string(wire),
              subjects = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
              status = ConflictState_UEBACodec.instance.decode(ctx, wire).toTry.get,
              resolution = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
              uncertainty = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #str
        // subjects: #lst[ontology.api/:#Ref]
        // resolution: #opt[#str]
        // uncertainty: #str
        4
      }
    
      def baboonDomainVersion: String = Content.Conflict.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Conflict.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Conflict.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Conflict.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Conflict.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Conflict]] = Lazy(Content.Conflict_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Conflict]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Conflict] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Content"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Content] = Content_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Content] = Content_UEBACodec.instance
  }
  
  object Content_JsonCodec extends BaboonJsonCodec.BaseGenerated[Content, BaboonJsonCodec[Content]] {
    def encode(ctx: BaboonCodecContext, value: Content): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case outcome: Content.Outcome => Json.obj("Outcome" -> Content.Outcome_JsonCodec.instance.encode(ctx, outcome))
        
        case constraint: Content.Constraint => Json.obj("Constraint" -> Content.Constraint_JsonCodec.instance.encode(ctx, constraint))
        
        case task: Content.Task => Json.obj("Task" -> Content.Task_JsonCodec.instance.encode(ctx, task))
        
        case statement: Content.Statement => Json.obj("Statement" -> Content.Statement_JsonCodec.instance.encode(ctx, statement))
        
        case hypothesis: Content.Hypothesis => Json.obj("Hypothesis" -> Content.Hypothesis_JsonCodec.instance.encode(ctx, hypothesis))
        
        case defect: Content.Defect => Json.obj("Defect" -> Content.Defect_JsonCodec.instance.encode(ctx, defect))
        
        case question: Content.Question => Json.obj("Question" -> Content.Question_JsonCodec.instance.encode(ctx, question))
        
        case decision: Content.Decision => Json.obj("Decision" -> Content.Decision_JsonCodec.instance.encode(ctx, decision))
        
        case review: Content.Review => Json.obj("Review" -> Content.Review_JsonCodec.instance.encode(ctx, review))
        
        case source: Content.Source => Json.obj("Source" -> Content.Source_JsonCodec.instance.encode(ctx, source))
        
        case artifact: Content.Artifact => Json.obj("Artifact" -> Content.Artifact_JsonCodec.instance.encode(ctx, artifact))
        
        case conflict: Content.Conflict => Json.obj("Conflict" -> Content.Conflict_JsonCodec.instance.encode(ctx, conflict))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Outcome" =>
                  Content.Outcome_JsonCodec.instance.decode(ctx, json)
                
                case "Constraint" =>
                  Content.Constraint_JsonCodec.instance.decode(ctx, json)
                
                case "Task" =>
                  Content.Task_JsonCodec.instance.decode(ctx, json)
                
                case "Statement" =>
                  Content.Statement_JsonCodec.instance.decode(ctx, json)
                
                case "Hypothesis" =>
                  Content.Hypothesis_JsonCodec.instance.decode(ctx, json)
                
                case "Defect" =>
                  Content.Defect_JsonCodec.instance.decode(ctx, json)
                
                case "Question" =>
                  Content.Question_JsonCodec.instance.decode(ctx, json)
                
                case "Decision" =>
                  Content.Decision_JsonCodec.instance.decode(ctx, json)
                
                case "Review" =>
                  Content.Review_JsonCodec.instance.decode(ctx, json)
                
                case "Source" =>
                  Content.Source_JsonCodec.instance.decode(ctx, json)
                
                case "Artifact" =>
                  Content.Artifact_JsonCodec.instance.decode(ctx, json)
                
                case "Conflict" =>
                  Content.Conflict_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Content: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Content: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Content: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Content.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Content.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Content.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content]] = Lazy(Content_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Content]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Content] = LazyInstance.value
  }
  
  
  object Content_UEBACodec extends BaboonBinCodec.BaseGenerated[Content, BaboonBinCodec[Content]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case outcome: Content.Outcome => writer.writeByte(0)
          Content.Outcome_UEBACodec.instance.encode(ctx, writer, outcome)
        case constraint: Content.Constraint => writer.writeByte(1)
          Content.Constraint_UEBACodec.instance.encode(ctx, writer, constraint)
        case task: Content.Task => writer.writeByte(2)
          Content.Task_UEBACodec.instance.encode(ctx, writer, task)
        case statement: Content.Statement => writer.writeByte(3)
          Content.Statement_UEBACodec.instance.encode(ctx, writer, statement)
        case hypothesis: Content.Hypothesis => writer.writeByte(4)
          Content.Hypothesis_UEBACodec.instance.encode(ctx, writer, hypothesis)
        case defect: Content.Defect => writer.writeByte(5)
          Content.Defect_UEBACodec.instance.encode(ctx, writer, defect)
        case question: Content.Question => writer.writeByte(6)
          Content.Question_UEBACodec.instance.encode(ctx, writer, question)
        case decision: Content.Decision => writer.writeByte(7)
          Content.Decision_UEBACodec.instance.encode(ctx, writer, decision)
        case review: Content.Review => writer.writeByte(8)
          Content.Review_UEBACodec.instance.encode(ctx, writer, review)
        case source: Content.Source => writer.writeByte(9)
          Content.Source_UEBACodec.instance.encode(ctx, writer, source)
        case artifact: Content.Artifact => writer.writeByte(10)
          Content.Artifact_UEBACodec.instance.encode(ctx, writer, artifact)
        case conflict: Content.Conflict => writer.writeByte(11)
          Content.Conflict_UEBACodec.instance.encode(ctx, writer, conflict)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Content.Outcome_UEBACodec.instance.decode(ctx, wire)
        case 1 => Content.Constraint_UEBACodec.instance.decode(ctx, wire)
        case 2 => Content.Task_UEBACodec.instance.decode(ctx, wire)
        case 3 => Content.Statement_UEBACodec.instance.decode(ctx, wire)
        case 4 => Content.Hypothesis_UEBACodec.instance.decode(ctx, wire)
        case 5 => Content.Defect_UEBACodec.instance.decode(ctx, wire)
        case 6 => Content.Question_UEBACodec.instance.decode(ctx, wire)
        case 7 => Content.Decision_UEBACodec.instance.decode(ctx, wire)
        case 8 => Content.Review_UEBACodec.instance.decode(ctx, wire)
        case 9 => Content.Source_UEBACodec.instance.decode(ctx, wire)
        case 10 => Content.Artifact_UEBACodec.instance.decode(ctx, wire)
        case 11 => Content.Conflict_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Content: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Content.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Content.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Content.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content]] = Lazy(Content_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Content]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Content] = LazyInstance.value
  }
}