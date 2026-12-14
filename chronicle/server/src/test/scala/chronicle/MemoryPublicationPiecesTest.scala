package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.storage.memory.*
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.util.UUID

final class MemoryPublicationPiecesTest extends PublicationPiecesContract(MemoryPublicationPiecesFixture) {
  import PublicationPieces.*

  test("the plain memory archive in either joined callback exposes the published piece") {
    val config=Fixtures.config()
    val catalog=IndexProfileCatalog.current(config)
    val clock=new StoreClock(MemoryStore.start)
    val store=new MemoryStorage(config,catalog,clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
    store.lifecycle.start(ArchiveDeclaration.of(config,catalog),_ => ())
    val (target,chunk)=PublicationPiecesContract.publishOne(store.archive,config,List(1.0,0.0,0.0))
    def read(archive: MemoryArchive): Vector[Piece] = {
      val reader=archive.publicationPieces
      reader.pieces(reader.plan(target),0,1,Selection.Whole)
    }
    val readJoined=store.searchUnits.readJoined((archive,_,_,_) => read(archive))
    val writeJoined=store.searchUnits.writeJoined((archive,_,_,_) => read(archive))
    val pin=SessionProjection.PiecePin(SessionProjection.PieceLocation(target.generation,0),Some(0))
    assertEquals(readJoined,Vector(Piece(0,chunk.id,SessionProjection.Piece(pin,chunk),VectorBits.Text(Vector(0x3c00.toShort,0.toShort,0.toShort)))))
    assertEquals(writeJoined,readJoined)
  }
}

private object MemoryPublicationPiecesFixture extends PublicationPiecesContract.Backend {
  val forms=List(SpaceForm.Piece,SpaceForm.Text)
  import PublicationPieces.*
  def use(config: Config,form: SpaceForm)(work: PublicationPiecesContract.Fixture => Unit): Unit = {
    val catalog=IndexProfileCatalog.current(config)
    val clock=new StoreClock(MemoryStore.start)
    val memory=if(form==SpaceForm.Piece) MemoryVectorForm.Piece else MemoryVectorForm.Text
    val store=new Archive(config,catalog,clock,memory)
    store.start(ArchiveDeclaration.of(config,catalog),_ => ())
    work(store)
  }
  private final class Archive(config: Config,catalog: IndexProfileCatalog,clock: StoreClock,form: MemoryVectorForm)
      extends MemoryArchive(config,catalog,clock,form) with PublicationPiecesContract.Fixture {
    def archive: SessionArchive & SessionReads = this
    private var currentChecks=Option.empty[Int]
    override protected def makePublications(delegate: MemoryPublications.Archive): MemoryPublications = {
      // Interpose only stage/switch's authority check, not any of the store's rows or publication code.
      val kind=classOf[MemoryPublications.Archive]
      val guarded=Proxy.newProxyInstance(kind.getClassLoader,Array(kind),(_,method,args) => {
        if(method.getName=="current" && currentChecks.nonEmpty) currentChecks=currentChecks.map(_+1)
        if(method.getName=="current" && currentChecks.contains(2)) java.lang.Boolean.FALSE
        else try method.invoke(delegate,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case wrapped: InvocationTargetException => throw wrapped.getCause }
      }).asInstanceOf[MemoryPublications.Archive]
      new MemoryPublications(config,guarded)
    }
    def stop(claim: Claim,rows: ProblemRows): Boolean = locked {
      currentChecks=Some(0)
      try publishProblems(claim,rows) finally currentChecks=None
    }
    def read[A](work: PublicationPieces => A): A = locked(work(publicationPieces))
    def sweep(): Unit = sweepStaged.unsafeRunSync()
    def legacy(plan: Plan): Vector[Piece] = locked {
      chunksOf(plan.publication.generation).iterator.zipWithIndex.map { (indexed,ordinal) =>
        val id=indexed.chunk.id
        val origin=publications.entries(id).origin
        val vector=if(form==MemoryVectorForm.Piece) VectorBits.Piece(indexed.vector.iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector)
          else VectorBits.Text(indexed.vector.iterator.map(x => java.lang.Float.floatToFloat16(x.toFloat)).toVector)
        Piece(ordinal,id,SessionProjection.Piece(SessionProjection.PiecePin(SessionProjection.PieceLocation(origin,ordinal),Some(ordinal)),indexed.chunk),vector)
      }.toVector
    }
    def damaged[A](absent: UUID,zero: UUID)(work: PublicationPieces => A): A = locked {
      if(form==MemoryVectorForm.Piece) {
        // P3's uninstalled piece rows are private. Damage those rows under the archive lock, not the projection.
        val field=classOf[MemoryPublications].getDeclaredField("stagings")
        field.setAccessible(true)
        val stage=field.get(publications).asInstanceOf[scala.collection.mutable.Map[UUID,AnyRef]](publications.entries(absent).origin)
        val rows=stage.getClass.getMethod("pieces").invoke(stage).asInstanceOf[scala.collection.mutable.Map[Int,ProblemRows.Piece]]
        val a=rows(publications.entries(absent).ordinal.get); val z=rows(publications.entries(zero).ordinal.get)
        rows(a.ordinal)=a.copy(embedded=ProblemRows.Embedded.Rewritten(a.chunk.id,None))
        rows(z.ordinal)=z.copy(embedded=ProblemRows.Embedded.Accepted(List.fill(z.vector.get.size)(0.0)))
        try work(publicationPieces) finally { rows(a.ordinal)=a; rows(z.ordinal)=z }
      } else {
        val lost=publications.vectorReferences.remove(absent).get
        val key=publications.vectorReferences(zero)
        val old=publications.textVectors(key)
        publications.textVectors(key)=List.fill(old.size)(0.0)
        try work(publicationPieces) finally { publications.vectorReferences(absent)=lost; publications.textVectors(key)=old }
      }
    }
  }
}
