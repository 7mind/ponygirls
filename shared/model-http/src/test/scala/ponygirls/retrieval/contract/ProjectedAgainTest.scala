package ponygirls.retrieval.contract

import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*

/** What an index answers a caller that projects again what it holds (`RetrievalReads.outstanding`), and the projection
  * of many sources in one call (`RetrievalUnit.putAll`): stated against the port and run on every implementation. */
abstract class ProjectedAgainTest extends BackendSuite {
  import ControlledFixtures.*
  private val policy=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
  private def text(id: String): SourceProjection = source(id,s"alpha $id",Set("reader"))
  /** A query by words that every chunk of a source in the reader's audience matches, archived ones too. */
  private val everything=query(RetrievalMode.Lexical).copy(text="",includeArchived=true,limit=100000)
  /** The heads a reader finds, each by its version, the head's own id and its first chunk. */
  private def heads(index: IndexUnderTest): Map[String,(String,String,InputChunk)] = index.search(everything).hits.map(hit => hit.id -> (hit.version,hit.generation,hit.chunk)).toMap
  /** Every job that is due, each claimed once, in the order of the claims. */
  private def claims(index: IndexUnderTest)(using Claiming): List[WorkClaim] = Iterator.continually(index.claim()).takeWhile(_.nonEmpty).flatten.toList
  private def asked(index: IndexUnderTest,sources: Seq[SourceProjection]): Outstanding = index.read(_.outstanding(sources))

  claimCase("outstanding names the sources that put would change or refuse, and no other: one the index does not hold, another version, a version with other content, a removed source; asking changes nothing, and neither does put of a source it does not name") {
    val index=fixture().index
    val (kept,versioned,reused,removed)=(text("kept"),text("versioned"),text("reused"),text("removed"))
    List(kept,versioned,reused,removed).foreach(index.put)
    index.remove("removed")
    val claimed=claims(index)
    assertEquals(claimed.map(_.sourceId).toSet,Set("kept","versioned","reused"))
    val again=List(kept,versioned.copy(version="version-2"),reused.copy(chunks=List(InputChunk("first","alpha other content",provenance))),removed,text("absent"))
    val before=heads(index)
    assertEquals(asked(index,again),Outstanding(Set("versioned","reused","removed","absent"),Set.empty))
    assertEquals(heads(index),before)
    // The source it does not name: its head, its job and the claim of that job are as they were.
    index.put(kept)
    assertEquals(heads(index),before)
    claimed.foreach(claim => index.read(_.requireCurrent(claim)))
    assertEquals(index.claim(),None)
    // Those it names: put refuses the version with other content and changes the others, which it then holds.
    assertEquals(intercept[RetrievalError](index.put(again(2))).code,"conflict")
    List(again(1),again(3),again(4)).foreach(index.put)
    assertEquals(asked(index,again),Outstanding(Set("reused"),Set.empty))
    assertEquals(heads(index).view.mapValues(_._1).toMap,Map("kept" -> "version-1","versioned" -> "version-2","reused" -> "version-1","removed" -> "version-1","absent" -> "version-1"))
    assertEquals(claims(index).map(_.sourceId).toSet,Set("versioned","removed","absent"))
  }

  test("a source projected again with another audience, attribute, eligibility, archive flag or expiry is outstanding, and held once put has taken it; what was held before is outstanding then") {
    val index=fixture().index
    val held=text("rescoped")
    index.put(held)
    val variants=List(held.copy(audience=Set("other")),held.copy(attributes=Vector(ProjectionAttribute(field,AttributeValue("moved")))),held.copy(attributes=Vector.empty),
      held.copy(eligible=false),held.copy(archived=true),held.copy(expiresAt=Some(EpochSeconds(BigDecimal("4102444800.5")))))
    variants.foldLeft(held) { (before,next) =>
      assertEquals(asked(index,List(next)).projection,Set("rescoped"),next.toString)
      assertEquals(asked(index,List(before)).projection,Set.empty[String],before.toString)
      index.put(next)
      assertEquals((asked(index,List(next)).projection,asked(index,List(before)).projection),(Set.empty[String],Set("rescoped")),next.toString)
      next
    }
    // The same expiry written with other digits is the same expiry.
    assertEquals(asked(index,List(variants.last.copy(expiresAt=Some(EpochSeconds(BigDecimal("4102444800.50")))))).projection,Set.empty[String])
  }

  test("a head is outstanding for an index of another profile, and for one without a profile, until that index has projected it") {
    val f=fixture()
    val one=text("one")
    f.index.put(one)
    val other=f.open(Some(profile.copy(policy="another-corpus-policy")),f.candidatesPerLeg,None)
    val lexical=f.open(None,f.candidatesPerLeg,None)
    assertEquals(List(f.index,other,lexical).map(asked(_,List(one)).projection),List(Set.empty[String],Set("one"),Set("one")))
    lexical.put(one)
    assertEquals(List(f.index,other,lexical).map(asked(_,List(one)).projection),List(Set("one"),Set("one"),Set.empty[String]))
  }

  test("in an account-controlled index a head without owners and a head with other owners are outstanding, and a parked head is outstanding once every owner allows and not while one refuses; an index without account control is to project a head that has owners") {
    val db=fixture()
    val controlled=db.open(db.profile,db.candidatesPerLeg,Some(policy))
    val (owner,other)=(s"${db.namespace}/owner",s"${db.namespace}/other")
    // As an index without account control wrote it: a head without owners.
    val unowned=text("unowned")
    db.index.put(unowned)
    val owned=text("owned").copy(owners=Set(owner))
    controlled.put(owned)
    assertEquals(asked(controlled,List(unowned.copy(owners=Set(owner)),owned)).projection,Set("unowned"))
    assertEquals(asked(controlled,List(owned.copy(owners=Set(other)))).projection,Set("owned"))
    assertEquals(intercept[RetrievalError](controlled.put(owned.copy(owners=Set(other)))).code,"conflict")
    assertEquals(asked(db.index,List(unowned,owned)).projection,Set("owned"))
    // A head projected while its owner refuses is parked: the same version again changes nothing until the owner allows.
    db.backend.choose(policy,owner,IndexingChoice.Disable)
    val parked=owned.copy(version="version-2",chunks=List(InputChunk("second","alpha parked words",provenance)))
    controlled.put(parked)
    assertEquals(asked(controlled,List(parked)).projection,Set.empty[String])
    db.backend.choose(policy,owner,IndexingChoice.Enable)
    assertEquals(asked(controlled,List(parked)).projection,Set("owned"))
    controlled.put(parked)
    assertEquals(asked(controlled,List(parked)).projection,Set.empty[String])
    assertEquals(heads(controlled).get("owned").map(found => found._1 -> found._3),Some("version-2" -> parked.chunks.head))
  }

  test("attribution names the sources whose publication has no owners, in an account-controlled index and in no other, until the publication has its owners") {
    val db=fixture()
    val (published,unpublished)=(text("published"),text("unpublished"))
    db.index.put(published)
    db.index.publishAll()
    db.index.put(unpublished)
    assertEquals(asked(db.index,List(published,unpublished,text("absent"))),Outstanding(Set("absent"),Set.empty))
    val controlled=db.open(db.profile,db.candidatesPerLeg,Some(policy))
    val owner=s"${db.namespace}/owner"
    val again=List(published,unpublished,text("absent")).map(_.copy(owners=Set(owner)))
    // The heads an index without account control wrote have no owners, and the one publication has none.
    assertEquals(asked(controlled,again),Outstanding(Set("published","unpublished","absent"),Set("published")))
    var versions=List.empty[String]
    controlled.unit { unit =>
      unit.putAll(again)
      unit.backfillPublishedOwners("published") { version => versions=versions:+version; Set(owner) }
    }
    assertEquals(versions,List("version-1"))
    assertEquals(asked(controlled,again),Outstanding(Set.empty,Set.empty))
    assertEquals(controlled.search(query(RetrievalMode.Semantic)).hits.map(_.id),List("published"))
  }

  claimCase("putAll leaves what put of each source in its order leaves: heads that are kept, new versions, other scopes, new sources and a source given twice; and its refusal is the first refusal in that order, of a unit that keeps nothing") {
    val together=fixture()
    val apart=together.beside(together.profile)
    val first=List(text("kept"),text("versioned"),text("rescoped"))
    val second=List(text("kept"),text("versioned").copy(version="version-2",chunks=List(InputChunk("second","alpha second version",provenance))),text("rescoped").copy(archived=true),text("new"))
    // A source given twice is projected the second time over what the first projection left.
    val third=List(text("twice"),text("twice").copy(version="version-2",chunks=List(InputChunk("later","alpha given twice",provenance))),text("after"))
    /** What a caller sees of a namespace: the heads by version and chunk, the jobs that are due with what they are to embed, and what is still to be embedded. */
    def state(f: IndexFixture): (Map[String,(String,InputChunk)],List[(String,String,List[InputChunk],Int)],Long) =
      (heads(f.index).view.mapValues(found => found._1 -> found._3).toMap,claims(f.index).map(claim => (claim.sourceId,claim.version,claim.chunks,claim.attempt)),f.index.search(query(RetrievalMode.Semantic)).pending)
    List(together,apart).foreach(f => first.foreach(f.index.put))
    List(second,third).foreach { sources =>
      together.index.unit(_.putAll(sources))
      apart.index.unit(unit => sources.foreach(unit.put))
    }
    val (all,one)=(state(together),state(apart))
    assertEquals(all,one)
    val versions=Map("kept" -> "version-1","versioned" -> "version-2","rescoped" -> "version-1","new" -> "version-1","twice" -> "version-2","after" -> "version-1")
    assertEquals((all._1.view.mapValues(_._1).toMap,all._2.map(claim => claim._1 -> claim._2).toMap,all._3),(versions,versions,5L))
    // A version with other content is a conflict, a projection without a version invalid: the first in the order is the call's refusal.
    val conflicting=text("kept").copy(chunks=List(InputChunk("first","alpha other content",provenance)))
    val invalid=text("unversioned").copy(version="")
    List(List(text("before"),conflicting,invalid) -> "conflict",List(text("before"),invalid,conflicting) -> "invalid").foreach { (sources,code) =>
      assertEquals(intercept[RetrievalError](together.index.unit(_.putAll(sources))).code,code)
      assertEquals(heads(together.index).keySet,all._1.keySet)
    }
  }

  test("outstanding refuses a source that is given twice, and answers nothing for no source") {
    val index=fixture().index
    assertEquals(intercept[RetrievalError](asked(index,List(text("one"),text("other"),text("one").copy(version="version-2")))).code,"invalid")
    assertEquals(asked(index,Nil),Outstanding(Set.empty,Set.empty))
  }

  test("outstanding and putAll answer for many sources among many others: every third of a thousand held sources with sources the index does not hold between them, some of them changed") {
    // Without a profile and without chunks: a head is its row alone.
    val index=fixture(None).index
    def bare(i: Int): SourceProjection = text(f"source-$i%04d").copy(chunks=Nil)
    val all=(1 to 1100).map(bare)
    index.unit(_.putAll(all))
    assertEquals(asked(index,all),Outstanding(Set.empty,Set.empty))
    val absent=(1 to 60).map(i => text(f"source-${i*17}%04d-absent").copy(chunks=Nil))
    val chosen=all.zipWithIndex.collect { case (held,i) if i%3==0 => if(i%21==0) held.copy(archived=true) else held }
    val changed=chosen.filter(_.archived).map(_.id).toSet
    assertEquals(changed.size,53)
    val again=chosen++absent
    assertEquals(asked(index,again),Outstanding(changed++absent.map(_.id),Set.empty))
    index.unit(_.putAll(again))
    assertEquals(asked(index,again),Outstanding(Set.empty,Set.empty))
    // What was not asked for is as it was, and what was changed is as it was asked for.
    assertEquals(asked(index,all).projection,changed)
    val reader=query(RetrievalMode.Lexical)
    assertEquals((changed.take(3).toList.map(index.visible(reader,_)),List(all(1).id,all(3).id,absent.head.id).map(index.visible(reader,_))),(List(false,false,false),List(true,true,true)))
  }
}
