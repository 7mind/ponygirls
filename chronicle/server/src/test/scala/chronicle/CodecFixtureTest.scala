package chronicle
import chronicle.api.*
import baboon.runtime.shared.BaboonJsonCodec
import java.nio.file.{Files,Path}
class CodecFixtureTest extends munit.FunSuite {
  def check[A](name: String,codec: BaboonJsonCodec[A]): Unit = {
    val raw=Files.readString(Path.of(s"server/src/test/fixtures/$name.json")).trim
    val json=Wire.parse(raw)
    assertEquals(Wire.encode(codec,Wire.decode(codec,json)).noSpaces,json.noSpaces,"crosslanguage compact golden bytes")
  }
  private def checkList[A](name: String,codec: BaboonJsonCodec[A]): Vector[A] = {
    val raw=Files.readString(Path.of(s"server/src/test/fixtures/$name.json")).trim
    val fixtures=Wire.parse(raw).asArray.getOrElse(fail("expected codec fixture array"))
    val values=fixtures.map(json => Wire.decode(codec,json))
    assertEquals(io.circe.Json.fromValues(values.map(value => Wire.encode(codec,value))).noSpaces,raw,"crosslanguage golden bytes")
    values
  }
  test("BA: crosslanguage client fixture UUID ADT enum timestamp Unicode nullable") { check("client",ClientEnvelope.codecJson) }
  test("BA: crosslanguage chunk result UTF8 spans and score") { check("server",ServerEnvelope.codecJson) }
  test("BA: crosslanguage collector ingest fixture") { check("ingest",IngestRequest.codecJson) }
  test("BA specified: current Historian ingest codec retains structured claims and evidence references without evidence bodies") {
    val decoded=SourceFormat_JsonCodec.instance.decode(baboon.runtime.shared.BaboonCodecContext.Default,io.circe.Json.fromString("Historian"))
    assert(decoded.isRight,decoded.toString)
    check("historian-ingest",IngestRequest.codecJson)
    val request=HistorianFixtures.snapshot()
    assertEquals(request.source.format.toString,"Historian")
    assertEquals(request.metadata.producer,"Historian")
    assertEquals(request.messages.map(message => (message.id,message.role,message.recordIndex)),List(("episode","historian",0)))
    val record=Wire.parse(request.files.head.content)
    assertEquals(record.hcursor.downField("episode").downField("claims").downArray.get[List[String]]("evidence"),Right(List("synthetic-ref-1")))
    assert(record.hcursor.downField("evidence").focus.get.asArray.get.forall(value => !value.asObject.get.contains("text")))
    assert(request.messages.head.text.contains("[synthetic-ref-1]"))
  }
  test("BA: crosslanguage progress decimal i64 strings preserve exact sequence and payload sizes") { check("progress",CollectorProgressUpdate.codecJson) }
  test("BA specified: API1.4 client fixtures cover every additive branch and exact i64 sequence") {
    val envelopes=checkList("api14-clients",ClientEnvelope.codecJson)
    assertEquals(envelopes.map(_.operation.baboonTypeIdentifier).distinct.size,10)
    assertEquals(envelopes.collect { case ClientEnvelope(_,Operation.ExpressionHints(query)) => query.target.baboonTypeIdentifier }.distinct.size,3)
    assertEquals(envelopes.collect { case ClientEnvelope(_,Operation.ReadMcpTest(_,_,sequence,_)) => sequence },Vector(9007199254740993L))
  }
  test("BA specified: API1.4 result golden bytes preserve counts, nullable usage, passage pages and all transient event variants") {
    val envelopes=checkList("api14-results",ServerEnvelope.codecJson)
    assertEquals(envelopes.map(_.result.baboonTypeIdentifier).distinct.size,8)
    val usage=envelopes.collectFirst { case ServerEnvelope(_,Result.ModelUsage(result)) => result }.getOrElse(fail("missing usage fixture"))
    assertEquals(usage.samples.map(_.purpose),List(ModelPurpose.Annotation,ModelPurpose.DocumentEmbedding,ModelPurpose.QueryEmbedding,ModelPurpose.McpTest))
    assertEquals(usage.samples.head.input.knownTokens,9007199254740993L)
    assertEquals(usage.samples.head.input.sampleAgeMillis,Some(Long.MaxValue))
    assert(usage.samples.filter(slice => slice.purpose==ModelPurpose.DocumentEmbedding || slice.purpose==ModelPurpose.QueryEmbedding).forall(slice => slice.output.isEmpty && slice.reasoningSubset.isEmpty))
    assertEquals(envelopes.collect { case ServerEnvelope(_,Result.Passages(result)) => result.format }.distinct.size,3)
    val runs=envelopes.collect { case ServerEnvelope(_,Result.McpTestRun(result)) => result }
    assertEquals(runs.map(_.state).distinct.size,7)
    assertEquals(runs.flatMap(_.events.map(_.item.baboonTypeIdentifier)).distinct.size,3)
  }
  test("BA specified: API1.6 literal-search goldens preserve exact pins, UTF8 literals and position-only results") {
    val requests=checkList("api16-clients",ClientEnvelope.codecJson)
    val operations=requests.map(_.operation.asInstanceOf[Operation.SearchSessionMessages])
    assertEquals(operations.map(_.cursor),Vector(None,Some("synthetic-cursor")))
    assertEquals(operations.map(_.limit),Vector(1,100))
    assert(operations.forall(_.view.generationId.nonEmpty))
    val responses=checkList("api16-results",ServerEnvelope.codecJson)
    val results=responses.map(_.result.asInstanceOf[Result.SessionMessageSearch].result)
    assertEquals(results.map(_.hits.size),Vector(0,2))
    assertEquals(results.last.hits.map(_.position),List(0,Int.MaxValue))
    assertEquals(results.map(_.nextCursor),Vector(None,Some("synthetic-cursor")))
  }
  test("BA: API1.7 current rebuild and nullable failure-stage golden bytes remain exact") {
    val requests=checkList("api17-clients",ClientEnvelope.codecJson)
    val responses=checkList("api17-results",ServerEnvelope.codecJson)
    assert(requests.exists(_.operation.isInstanceOf[Operation.GetReindexStatus]))
    val statuses=responses.collect { case ServerEnvelope(_,Result.ReindexStatus(value)) => value }
    assert(statuses.nonEmpty); statuses.foreach(value => assertEquals(value.complete+value.superseded+value.failed+value.pending,value.total))
  }
  test("BA specified: API1.8 archive flags roundtrip both required Boolean values without changing ArchiveSort") {
    val requests=checkList("api18-clients",ClientEnvelope.codecJson)
    val responses=checkList("api18-results",ServerEnvelope.codecJson)
    assertEquals(requests.map(_.operation.asInstanceOf[Operation.Archive].query.preferRelevance),Vector(false,true))
    assertEquals(responses.map(_.result.asInstanceOf[Result.Archive].result.relevanceOrdered),Vector(false,true))
    assertEquals(ArchiveSort.all.map(_.toString).toSet,Set("LastTimestamp","Title","Owner","Project","Branch","Producer","Format","Model","Status","MessageCount","Tags"))
  }
  test("BA specified: archive decoders reject missing required flags without compatibility defaults") {
    val requests=checkList("api18-clients",ClientEnvelope.codecJson)
    requests.foreach { envelope =>
      val query=envelope.operation.asInstanceOf[Operation.Archive].query
      val oldJson=Wire.encode(ArchiveQuery.codecJson,query).mapObject(_.remove("preferRelevance"))
      assertEquals(intercept[DomainError](Wire.decode(ArchiveQuery.codecJson,oldJson)).code,"invalid")
    }
    val responses=checkList("api18-results",ServerEnvelope.codecJson)
    responses.foreach { envelope =>
      val result=envelope.result.asInstanceOf[Result.Archive].result
      val oldJson=Wire.encode(ArchiveResult.codecJson,result).mapObject(_.remove("relevanceOrdered"))
      assertEquals(intercept[DomainError](Wire.decode(ArchiveResult.codecJson,oldJson)).code,"invalid")
    }
  }
  test("BA specified: API1.9 context golden bytes roundtrip through the sole codec boundary") {
    val requests=checkList("api19-clients",ClientEnvelope.codecJson)
    val responses=checkList("api19-results",ServerEnvelope.codecJson)
    val protocol=new VersionedWire
    requests.foreach(value => assertEquals(protocol.decodeClient("1.9.0",Wire.encode(ClientEnvelope.codecJson,value)),value))
    responses.foreach(value => assertEquals(protocol.encodeServer("1.9.0",value),Wire.encode(ServerEnvelope.codecJson,value)))
  }

  test("BA specified: archive source-search goldens preserve Archive counts, independent HEAD and generation evidence pins") {
    val requests=checkList("archive-search-clients",ClientEnvelope.codecJson)
    val responses=checkList("archive-search-results",ServerEnvelope.codecJson)
    assertEquals(requests.head.operation.asInstanceOf[Operation.ArchiveSearch].query.limit,10)
    val value=responses.head.result.asInstanceOf[Result.ArchiveSearch].result
    assertEquals(value.page.total,9007199254740993L)
    assertEquals(value.evidence.head.matches.map(_.kind),List(ArchiveMatchKind.Literal,ArchiveMatchKind.Semantic))
    assertEquals(value.evidence.head.matches.map(_.view.revision),List(2,1))
    assertEquals(value.evidence.map(_.sessionId),value.page.rows.map(_.head.id))
    assertEquals(responses.last.result.asInstanceOf[Result.ArchiveSearch].result.evidence,Nil)
  }
  test("BA specified: upload open/part/state goldens keep 64-bit byte sizes exact, the optional base, receipts and failures") {
    val opens=checkList("upload-open",UploadOpen.codecJson)
    assertEquals(opens.map(open => (open.base.map(_.rawBytes),open.rawBytes)),Vector((Some(9007199254740993L),Long.MaxValue),(None,9007199254740993L)))
    assertEquals(checkList("upload-part",UploadPart.codecJson).map(_.messages.map(_.recordIndex)),Vector(List(0,1)))
    val states=checkList("upload-state",UploadState.codecJson)
    assertEquals(states.map(state => (state.phase,state.receivedRawBytes,state.receipt.map(_.revision),state.failure)),
      Vector((UploadPhase.Committed,9214364837600034814L,Some(4),None),(UploadPhase.Failed,0L,None,Some("content-mismatch"))))
    assertEquals(states.map(_.limits.maxRawBytes).distinct,Vector(Long.MaxValue))
  }
  test("BA specified: raw manifest goldens keep 64-bit file sizes exact and the files in index order") {
    val manifests=checkList("raw-manifest",RawManifest.codecJson)
    assertEquals(manifests.map(manifest => (manifest.revision,manifest.files.map(file => (file.index,file.bytes)))),
      Vector((7,List((0,9007199254740993L))),(Int.MaxValue,List((0,0L),(1,Long.MaxValue)))))
  }
  test("BA specified: claim-order Activity goldens (their own results) keep the job list unchanged, every waiting reason, nullable age, class and exact i64 counts") {
    val envelopes=checkList("activity-claim-order",ServerEnvelope.codecJson)
    val result=envelopes.head.result match { case Result.ActivityClaimOrderJobs(result) => result; case other => fail(s"unexpected $other") }
    assertEquals(result.claimOrder,ActivityClaimOrder.Waiting)
    assertEquals(result.jobs.map(_.jobId),result.page.jobs.map(_.job.id))
    assertEquals(result.jobs.flatMap(_.waiting).map(_.getClass.getSimpleName).distinct.size,10)
    assertEquals(result.jobs.map(_.ahead).head,Some(9007199254740993L))
    assertEquals(result.jobs.map(_.bulk).take(3),List(Some(true),Some(false),None))
    val queues=envelopes.tail.map(_.result match { case Result.ActivityClaimOrderSummary(result) => result.queue; case other => fail(s"unexpected $other") })
    assertEquals(queues.map(q => (q.claimOrder,q.bulk.queued,q.largeAhead,q.activeRunning)),Vector((ActivityClaimOrder.Waiting,9007199254740993L,Some(2L),9007199254740993L),(ActivityClaimOrder.SourceId,9007199254740993L,None,0L)))
  }
  test("BA specified: the opt-in Hello offer is read by the unchanged ClientEnvelope decoder as the same Hello with the same id, and the enriched Hello result round-trips") {
    val file=Wire.parse(Files.readString(Path.of("server/src/test/fixtures/archive-reader-help.json")).trim).hcursor
    val offers=file.downField("offers").focus.flatMap(_.asArray).getOrElse(fail("missing offers"))
    assertEquals(offers.map(json => Wire.encode(ArchiveHelpOffer.codecJson,Wire.decode(ArchiveHelpOffer.codecJson,json)).noSpaces),offers.map(_.noSpaces),"offer golden bytes")
    offers.foreach { json =>
      val offer=Wire.decode(ArchiveHelpOffer.codecJson,json)
      // The generated decoder of every server that predates the offer: the member it does not know is ignored.
      val old=Wire.decode(ClientEnvelope.codecJson,json)
      assertEquals(old,ClientEnvelope(offer.requestId,offer.operation))
      assert(old.operation.isInstanceOf[Operation.Hello])
    }
    assertEquals(offers.map(json => Wire.decode(ArchiveHelpOffer.codecJson,json).wantArchiveReader),Vector(true,false))
    // A plain Hello carries no offer: the offer decoder refuses it, so it can never turn into an opt-in.
    val plain=file.downField("plain").focus.getOrElse(fail("missing plain Hello"))
    assert(intercept[DomainError](Wire.decode(ArchiveHelpOffer.codecJson,plain)).code=="invalid")
    assertEquals(Wire.encode(ClientEnvelope.codecJson,Wire.decode(ClientEnvelope.codecJson,plain)).noSpaces,plain.noSpaces)
    val results=file.downField("results").focus.flatMap(_.asArray).getOrElse(fail("missing results"))
    val decoded=results.map(json => Wire.decode(ServerEnvelope.codecJson,json))
    assertEquals(io.circe.Json.fromValues(decoded.map(value => Wire.encode(ServerEnvelope.codecJson,value))).noSpaces,io.circe.Json.fromValues(results).noSpaces,"enriched result golden bytes")
    assertEquals(decoded.map(_.result.asInstanceOf[Result.HelloWithArchiveReader].archiveReader),Vector("shared","a-future-reader"))
  }
}
