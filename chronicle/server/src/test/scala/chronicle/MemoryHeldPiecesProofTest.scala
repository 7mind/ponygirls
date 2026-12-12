package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldPiecesProof,MemoryPublication,MemoryPublications}
import io.circe.Json
import java.util.UUID

final class MemoryHeldPiecesProofTest extends HeldPiecesProofContract(MemoryPiecesPreparationFixture) {
  def store(a: SessionArchive): HeldPiecesWork.Store = new MemoryHeldPiecesProof(a.asInstanceOf[MemoryArchive])
  def ties(a: SessionArchive,generation: UUID)=Vector.tabulate(4)(Some(_)) // no nullable tie column in this store
  for(values <- List(List(0.0,0.0,0.0),List(1.0,0.0),List(Double.NaN,1.0,0.0)))
    test(s"memory rejects a damaged stored winner: ${values.mkString(",")}") { scenario(2,SpaceForm.Text) { (_,h,a,p) =>
      val archive=a.asInstanceOf[MemoryArchive]; archive.locked {
        val stored=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
        stored.textVectors(stored.vectorReferences(h.chunks.last.id))=values
      }
      assertEquals(finish(p,h.id,1),HeldPiecesProof.Outcome.Omitted(h.id,h.generation,HeldPiecesProof.Reason.Vector))
    }}
  test("a posting pointing at a different source's real origin is not provenance") {
    MemoryPiecesPreparationFixture.use(config,SpaceForm.Piece) { f =>
      val h=plant(f,2); val other=plant(f,2); val a=f.startTransitionProfile(next)._1.asInstanceOf[MemoryArchive]
      a.locked {
        val stored=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(a).asInstanceOf[MemoryPublications]
        stored.entries(h.chunks.last.id)=other.generation
      }
      assertEquals(finish(new HeldPiecesProducer(store(a)),h.id,1),HeldPiecesProof.Outcome.Omitted(h.id,h.generation,HeldPiecesProof.Reason.Lineage))
    }
  }
  test("a repeated realized ID across two memory pages cannot seal even with its link present") {
    scenario(3,SpaceForm.Piece) { (_,h,a,p) =>
      val archive=a.asInstanceOf[MemoryArchive]; archive.locked {
        val records=classOf[MemoryArchive].getDeclaredMethod("generations").invoke(archive).asInstanceOf[scala.collection.mutable.Map[UUID,Product]]
        val old=records(h.generation); val args=old.productIterator.map(_.asInstanceOf[AnyRef]).toArray
        val content=args(4).asInstanceOf[Option[MemoryPublication]].get
        val chunks=content.chunks.updated(2,content.chunks.head)
        args(3)=chunks; args(4)=Some(new MemoryPublication(chunks,content.passages,content.spans,content.links.updated(2,content.links.head),content.context))
        records(h.generation)=old.getClass.getMethods.find(_.getName=="copy").get.invoke(old,args*).asInstanceOf[Product]
      }
      assertEquals(finish(p,h.id,1),HeldPiecesProof.Outcome.Omitted(h.id,h.generation,HeldPiecesProof.Reason.Identity))
    }
  }
  test("a retained journal borrow cannot inspect detached memory state") { scenario(1,SpaceForm.Piece) { (_,h,a,p) =>
    p.open(h.id)
    val escaped=storage.memory.HeldPiecesJournalBorrow.capture(a.asInstanceOf[MemoryArchive],h.id)
    intercept[IllegalStateException](escaped())
  }}
  def change(a: SessionArchive,session: UUID,generation: UUID,piece: UUID,damage: String): () => Unit = {
    val archive=a.asInstanceOf[MemoryArchive]
    // Use the fixture's real immutable registry and publication maps, under the archive lock. Do not add a
    // product setter to corrupt them, nor inject a precomputed outcome into the proof reader.
    archive.locked {
      val methods=classOf[MemoryArchive].getDeclaredMethods
      val publications=methods.find(_.getName=="publications").get.invoke(archive).asInstanceOf[MemoryPublications]
      type Registry=(Map[String,Json],Map[String,(String,IndexPolicy,Json)])
      damage match {
        case "missing-disabled-target" =>
          methods.find(_.getName=="targets").get.invoke(archive).asInstanceOf[scala.collection.mutable.Map[String,OwnerTarget]].remove(PiecesPreparationContract.Owner)
        case "missing-posting" => publications.entries.remove(piece)
        case "foreign-reference" | "foreign-owner" =>
          val key=publications.vectorReferences(piece)
          val wrong=if(damage=="foreign-owner") (key._1,"another-owner",key._3) else (EmbeddingSpaceDescriptor.from(next.embedding).id,key._2,key._3)
          publications.textVectors(wrong)=publications.textVectors(key); publications.vectorReferences(piece)=wrong
        case "missing-vector" => publications.textVectors.remove(publications.vectorReferences(piece))
        case _ =>
          val registry=methods.find(_.getName=="registry").get.invoke(archive).asInstanceOf[Registry]
          val name=config.profile; val (space,policy,descriptor)=registry._2(name)
          val updated=if(damage=="missing-profile") registry._2-name else registry._2.updated(name,(space,policy,Json.arr(descriptor)))
          methods.find(_.getName=="registry_$eq").get.invoke(archive,(registry._1,updated))
      }
    }; () => () // isolated archive per case
  }
}

package storage.memory {
  private[chronicle] object HeldPiecesJournalBorrow {
    def capture(archive: MemoryArchive,id: UUID): () => Unit = archive.publicationSearchUnits.heldProofUnit(id) { (_,journal) =>
      require(journal.get.nonEmpty); () => { journal.get; () }
    }
  }
}
