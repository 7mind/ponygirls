import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package reins.api {
  sealed trait Content extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Content.baboonDomainVersion
    override def baboonDomainIdentifier: String = Content.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Content.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Content.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Content.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Content.baboonMinReaderVersions
  }
  
  object Content {
    final case class Question(
      options: List[String],
      recommended: List[Int],
      recommendation: String,
      answer: Option[String]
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
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Content]#Question"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Content"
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
          "options" -> Json.fromValues(value.options.map(e => Json.fromString(e))),
          "recommended" -> Json.fromValues(value.recommended.map(e => Json.fromInt(e))),
          "recommendation" -> Json.fromString(value.recommendation),
          "answer" -> value.answer.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Question] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              options <- getField(jsonObject, "options").flatMap(v => decodeList(decodeString)(v.hcursor))
              recommended <- getField(jsonObject, "recommended").flatMap(v => decodeList(BaboonJsonCodec.decodeInt)(v.hcursor))
              recommendation <- getField(jsonObject, "recommendation").flatMap(v => decodeString(v.hcursor))
              answer <- getField(jsonObject, "answer").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Content.Question(options,recommended,recommendation,answer)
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
                // options: #lst[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.options.size)
                value.options.foreach {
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
                // recommended: #lst[#i32]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                fakeWriter.writeInt(value.recommended.size)
                value.recommended.foreach {
                  i =>
                    fakeWriter.writeInt(i)
                }
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // recommendation: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.recommendation)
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
          writer.writeInt(value.options.size)
          value.options.foreach {
            i =>
              BaboonBinTools.writeString(writer, i)
          }
          writer.writeInt(value.recommended.size)
          value.recommended.foreach {
            i =>
              writer.writeInt(i)
          }
          BaboonBinTools.writeString(writer, value.recommendation)
          if (value.answer.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.answer.get)
          }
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
              options = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
              recommended = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => wire.readInt()).toList,
              recommendation = _root_.ponygirls.wire.Ueba.string(wire),
              answer = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // options: #lst[#str]
        // recommended: #lst[#i32]
        // recommendation: #str
        // answer: #opt[#str]
        4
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
         
    
    final case class OperatorAction(
      instructions: String,
      note: Option[String]
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.OperatorAction.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.OperatorAction.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.OperatorAction.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.OperatorAction.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.OperatorAction.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.OperatorAction.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.OperatorAction.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.OperatorAction.baboonAdtType
    }
    
    object OperatorAction {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Content]#OperatorAction"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.OperatorAction] = Content.OperatorAction_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.OperatorAction] = Content.OperatorAction_UEBACodec.instance
    }
    
    object OperatorAction_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.OperatorAction, BaboonJsonCodec[Content.OperatorAction]] {
      def encode(ctx: BaboonCodecContext, value: Content.OperatorAction): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "instructions" -> Json.fromString(value.instructions),
          "note" -> value.note.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.OperatorAction] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              instructions <- getField(jsonObject, "instructions").flatMap(v => decodeString(v.hcursor))
              note <- getField(jsonObject, "note").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Content.OperatorAction(instructions,note)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to OperatorAction: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.OperatorAction.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.OperatorAction.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.OperatorAction.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.OperatorAction.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.OperatorAction.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.OperatorAction]] = Lazy(Content.OperatorAction_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.OperatorAction]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.OperatorAction] = LazyInstance.value
    }
    
    
    object OperatorAction_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.OperatorAction, BaboonBinCodec[Content.OperatorAction]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.OperatorAction): Unit = {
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
                // instructions: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.instructions)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // note: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.note.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.note.get)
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
          BaboonBinTools.writeString(writer, value.instructions)
          if (value.note.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.note.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.OperatorAction] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.OperatorAction(
              instructions = _root_.ponygirls.wire.Ueba.string(wire),
              note = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // instructions: #str
        // note: #opt[#str]
        2
      }
    
      def baboonDomainVersion: String = Content.OperatorAction.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.OperatorAction.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.OperatorAction.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.OperatorAction.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.OperatorAction.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.OperatorAction]] = Lazy(Content.OperatorAction_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.OperatorAction]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.OperatorAction] = LazyInstance.value
    }
         
    
    final case class Answer(
      text: Option[String]
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Answer.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Answer.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Answer.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Answer.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Answer.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Answer.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Answer.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Answer.baboonAdtType
    }
    
    object Answer {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Content]#Answer"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Answer] = Content.Answer_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Content.Answer] = Content.Answer_UEBACodec.instance
    }
    
    object Answer_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Answer, BaboonJsonCodec[Content.Answer]] {
      def encode(ctx: BaboonCodecContext, value: Content.Answer): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> value.text.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Answer] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Content.Answer(text)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Answer: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Answer.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Answer.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Answer.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Answer.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Answer.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Answer]] = Lazy(Content.Answer_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Answer]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Answer] = LazyInstance.value
    }
    
    
    object Answer_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Content.Answer, BaboonBinCodec[Content.Answer]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Content.Answer): Unit = {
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
                // text: #opt[#str]
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                if (value.text.isEmpty) {
                  fakeWriter.writeByte(0);
                }
                else {
                  fakeWriter.writeByte(1);
                  BaboonBinTools.writeString(fakeWriter, value.text.get)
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
          if (value.text.isEmpty) {
            writer.writeByte(0);
          }
          else {
            writer.writeByte(1);
            BaboonBinTools.writeString(writer, value.text.get)
          }
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content.Answer] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Content.Answer(
              text = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // text: #opt[#str]
        1
      }
    
      def baboonDomainVersion: String = Content.Answer.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Answer.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Answer.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Answer.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Answer.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Content.Answer]] = Lazy(Content.Answer_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Content.Answer]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Content.Answer] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Content"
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
        case question: Content.Question => Json.obj("Question" -> Content.Question_JsonCodec.instance.encode(ctx, question))
        
        case operatoraction: Content.OperatorAction => Json.obj("OperatorAction" -> Content.OperatorAction_JsonCodec.instance.encode(ctx, operatoraction))
        
        case answer: Content.Answer => Json.obj("Answer" -> Content.Answer_JsonCodec.instance.encode(ctx, answer))
      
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
                case "Question" =>
                  Content.Question_JsonCodec.instance.decode(ctx, json)
                
                case "OperatorAction" =>
                  Content.OperatorAction_JsonCodec.instance.decode(ctx, json)
                
                case "Answer" =>
                  Content.Answer_JsonCodec.instance.decode(ctx, json)
      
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
        case question: Content.Question => writer.writeByte(0)
          Content.Question_UEBACodec.instance.encode(ctx, writer, question)
        case operatoraction: Content.OperatorAction => writer.writeByte(1)
          Content.OperatorAction_UEBACodec.instance.encode(ctx, writer, operatoraction)
        case answer: Content.Answer => writer.writeByte(2)
          Content.Answer_UEBACodec.instance.encode(ctx, writer, answer)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Content] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Content.Question_UEBACodec.instance.decode(ctx, wire)
        case 1 => Content.OperatorAction_UEBACodec.instance.decode(ctx, wire)
        case 2 => Content.Answer_UEBACodec.instance.decode(ctx, wire)
      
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