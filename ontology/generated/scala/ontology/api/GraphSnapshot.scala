import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class GraphSnapshot(
    scope: String,
    generation: Long,
    coveredFrontier: Long,
    sourceFrontier: Long,
    definitions: List[Definition],
    relations: List[Relation],
    bindings: List[Binding],
    events: List[StateEvent],
    actors: List[ActorRecord],
    selections: List[BindingSelection]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GraphSnapshot.baboonDomainVersion
    override def baboonDomainIdentifier: String = GraphSnapshot.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GraphSnapshot.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GraphSnapshot.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GraphSnapshot.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GraphSnapshot.baboonMinReaderVersions
  }
  
  object GraphSnapshot {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#GraphSnapshot"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GraphSnapshot] = GraphSnapshot_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GraphSnapshot] = GraphSnapshot_UEBACodec.instance
  }
  
  object GraphSnapshot_JsonCodec extends BaboonJsonCodec.BaseGenerated[GraphSnapshot, BaboonJsonCodec[GraphSnapshot]] {
    def encode(ctx: BaboonCodecContext, value: GraphSnapshot): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "generation" -> Json.fromString(value.generation.toString),
        "coveredFrontier" -> Json.fromString(value.coveredFrontier.toString),
        "sourceFrontier" -> Json.fromString(value.sourceFrontier.toString),
        "definitions" -> Json.fromValues(value.definitions.map(e => Definition_JsonCodec.instance.encode(ctx, e))),
        "relations" -> Json.fromValues(value.relations.map(e => Relation_JsonCodec.instance.encode(ctx, e))),
        "bindings" -> Json.fromValues(value.bindings.map(e => Binding_JsonCodec.instance.encode(ctx, e))),
        "events" -> Json.fromValues(value.events.map(e => StateEvent_JsonCodec.instance.encode(ctx, e))),
        "actors" -> Json.fromValues(value.actors.map(e => ActorRecord_JsonCodec.instance.encode(ctx, e))),
        "selections" -> Json.fromValues(value.selections.map(e => BindingSelection_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GraphSnapshot] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            coveredFrontier <- getField(jsonObject, "coveredFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            sourceFrontier <- getField(jsonObject, "sourceFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            definitions <- getField(jsonObject, "definitions").flatMap(v => decodeList(Definition_JsonCodec.circeDecoder)(v.hcursor))
            relations <- getField(jsonObject, "relations").flatMap(v => decodeList(Relation_JsonCodec.circeDecoder)(v.hcursor))
            bindings <- getField(jsonObject, "bindings").flatMap(v => decodeList(Binding_JsonCodec.circeDecoder)(v.hcursor))
            events <- getField(jsonObject, "events").flatMap(v => decodeList(StateEvent_JsonCodec.circeDecoder)(v.hcursor))
            actors <- getField(jsonObject, "actors").flatMap(v => decodeList(ActorRecord_JsonCodec.circeDecoder)(v.hcursor))
            selections <- getField(jsonObject, "selections").flatMap(v => decodeList(BindingSelection_JsonCodec.circeDecoder)(v.hcursor))
          } yield GraphSnapshot(scope,generation,coveredFrontier,sourceFrontier,definitions,relations,bindings,events,actors,selections)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to GraphSnapshot: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GraphSnapshot.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GraphSnapshot.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GraphSnapshot.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GraphSnapshot]] = Lazy(GraphSnapshot_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GraphSnapshot]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GraphSnapshot] = LazyInstance.value
  }
  
  
  object GraphSnapshot_UEBACodec extends BaboonBinCodec.BaseGenerated[GraphSnapshot, BaboonBinCodec[GraphSnapshot]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GraphSnapshot): Unit = {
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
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
            {
              // coveredFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.coveredFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // sourceFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.sourceFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // definitions: #lst[ontology.api/:#Definition]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.definitions.size)
              value.definitions.foreach {
                i =>
                  Definition_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // relations: #lst[ontology.api/:#Relation]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.relations.size)
              value.relations.foreach {
                i =>
                  Relation_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // bindings: #lst[ontology.api/:#Binding]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.bindings.size)
              value.bindings.foreach {
                i =>
                  Binding_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // events: #lst[ontology.api/:#StateEvent]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.events.size)
              value.events.foreach {
                i =>
                  StateEvent_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // actors: #lst[ontology.api/:#ActorRecord]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.actors.size)
              value.actors.foreach {
                i =>
                  ActorRecord_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // selections: #lst[ontology.api/:#BindingSelection]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.selections.size)
              value.selections.foreach {
                i =>
                  BindingSelection_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.scope)
        writer.writeLong(value.generation)
        writer.writeLong(value.coveredFrontier)
        writer.writeLong(value.sourceFrontier)
        writer.writeInt(value.definitions.size)
        value.definitions.foreach {
          i =>
            Definition_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.relations.size)
        value.relations.foreach {
          i =>
            Relation_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.bindings.size)
        value.bindings.foreach {
          i =>
            Binding_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.events.size)
        value.events.foreach {
          i =>
            StateEvent_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.actors.size)
        value.actors.foreach {
          i =>
            ActorRecord_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.selections.size)
        value.selections.foreach {
          i =>
            BindingSelection_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GraphSnapshot] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          GraphSnapshot(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            coveredFrontier = wire.readLong(),
            sourceFrontier = wire.readLong(),
            definitions = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Definition_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            relations = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Relation_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            bindings = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Binding_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            events = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => StateEvent_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            actors = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ActorRecord_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            selections = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => BindingSelection_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // definitions: #lst[ontology.api/:#Definition]
      // relations: #lst[ontology.api/:#Relation]
      // bindings: #lst[ontology.api/:#Binding]
      // events: #lst[ontology.api/:#StateEvent]
      // actors: #lst[ontology.api/:#ActorRecord]
      // selections: #lst[ontology.api/:#BindingSelection]
      7
    }
  
    def baboonDomainVersion: String = GraphSnapshot.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GraphSnapshot.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GraphSnapshot.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GraphSnapshot]] = Lazy(GraphSnapshot_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GraphSnapshot]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GraphSnapshot] = LazyInstance.value
  }
}