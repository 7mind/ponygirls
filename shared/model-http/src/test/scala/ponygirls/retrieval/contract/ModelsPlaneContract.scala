package ponygirls.retrieval.contract

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import distage.StandardAxis.Repo
import io.circe.Json
import org.http4s.{Method,Request,Status,Uri}
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*

/** The models' answer, stated against the plane over a store of readings ([[ModelsPlane]] with a
  * [[ModelReadingsStore]]) and run on every implementation of the store by a class in the module of its adapter. */
abstract class ModelsPlaneContract extends ReadingsSpec[PlaneFixture] {
  import PlaneFixtures.*
  import ManifestSource.{Declared,Reported}
  protected def caseBound: FiniteDuration = 120.seconds
  protected def open(backend: ReadingsBackend,runtime: IORuntime): PlaneFixture = new PlaneFixture(backend,runtime)
  private val minute=minuteOf(Now)
  private val hour=hourOf(Now)
  private val verified=IdentityState.Verified(at("2026-12-05T14:02:18Z"))
  private def member(json: Json,path: String*): Json = path.foldLeft(json)((at,name) => at.hcursor.downField(name).focus.getOrElse(throw new AssertionError(s"no member $name in ${at.noSpaces.take(200)}")))
  private def members(json: Json): List[String] = json.asObject.map(_.keys.toList).getOrElse(Nil)
  private def elements(json: Json): List[Json] = json.asArray.map(_.toList).getOrElse(throw new AssertionError(s"no array: ${json.noSpaces.take(120)}"))
  private def longs(json: Json): List[Option[Long]] = elements(json).map(value => if(value.isNull) None else Some(value.asNumber.flatMap(_.toLong).getOrElse(throw new AssertionError("no whole number"))))
  private def text(json: Json): String = json.asString.getOrElse(throw new AssertionError(s"no text: ${json.noSpaces.take(120)}"))
  private def entry(history: Json,role: String,purpose: String): Json = elements(member(history,"calls")).find(e => text(member(e,"role"))==role && text(member(e,"purpose"))==purpose)
    .getOrElse(throw new AssertionError(s"no entry $role $purpose"))
  private def entries(history: Json): List[(String,String)] = elements(member(history,"calls")).map(e => text(member(e,"role")) -> text(member(e,"purpose")))
  private def completed(texts: Int): EmbeddingCallEnd = EmbeddingCallEnd.Completed(texts,texts*10L,Some(texts*3L))
  private def number(value: Long): Json = Json.fromLong(value)

  // ── The example answers that the Models view's tests read ──
  stored("MP: the file of example answers holds exactly the named examples, in their order, each in canonical printing on a line of its own") { _ =>
    val lines=ModelsAnswerExamples.stored.split("\n",-1).toList
    assertEquals((lines.head,lines.takeRight(2)),("{",List("}","")))
    val named=lines.drop(1).dropRight(2).map(line => io.circe.parser.parse("{"+line.stripSuffix(",")+"}").toOption.flatMap(_.asObject).map(_.toList).getOrElse(Nil))
    assertEquals(named.map(_.map(_._1)),ModelsAnswerExamples.all.map(example => List(example.name)))
    lines.drop(1).dropRight(2).zip(named).zipWithIndex.foreach { case ((line,of),place) =>
      val (name,answer)=of.head
      assertEquals(line,Json.fromString(name).noSpaces+":"+canonical.print(answer)+(if(place==named.size-1) "" else ","),name)
    }
    assertEquals(ModelsAnswerExamples.all.map(_.name).distinct.size,ModelsAnswerExamples.all.size)
  }
  private lazy val examples: Map[String,Json] = io.circe.parser.parse(ModelsAnswerExamples.stored).toOption.flatMap(_.asObject).map(_.toMap).getOrElse(throw new AssertionError("the file of example answers is no JSON object"))
  ModelsAnswerExamples.all.foreach { example =>
    stored(s"MP: the example ${example.name} is, byte for byte in canonical printing, what the plane answers for its inputs") { fixture =>
      assertEquals(canonical.print(example.build(fixture())),canonical.print(examples.getOrElse(example.name,throw new AssertionError(s"the file has no example ${example.name}"))))
    }
  }

  stored("MP: the example of partial usage is what its name says: every entry of the annotation role has fewer calls with usage than completed ones in the range, and each has a point with completed calls and no call with usage") { _ =>
    val answer=examples.getOrElse("history/24h-annotation-usage-partial",throw new AssertionError("the file has no such example"))
    assertEquals(entries(answer),List("annotation" -> "annotation","annotation" -> "mcp-test","annotation" -> "all"))
    entries(answer).foreach { (role,purpose) =>
      val of=entry(answer,role,purpose)
      val (completed,usage)=(longs(member(of,"completed")),longs(member(of,"usageCalls")))
      val (all,reported)=(member(of,"range","completed").asNumber.flatMap(_.toLong),member(of,"range","usageCalls").asNumber.flatMap(_.toLong))
      assert(reported.exists(n => n>0 && all.exists(_>n)),s"$purpose: $reported of $all")
      assert(completed.zip(usage).exists((done,counted) => done.exists(_>0) && counted.contains(0L)),purpose)
    }
  }

  // ── The requests ──
  stored("MP: the plane's own values: version 1, at most twenty earlier adoptions, the last hour for the index's reading, a read of five seconds, an answer of at most two mebibytes, the four ranges") { _ =>
    assertEquals((ModelsPlane.Version,ModelsPlane.MaxEarlier,ModelsPlane.IndexWindowMinutes,ModelsPlane.ReadDeadline,ModelsPlane.MaxAnswerBytes),(1,20,60,5.seconds,2097152))
    assertEquals(HistoryRange.values.toList.map(range => (range.code,range.stepSeconds,range.points,range.hours)),List(("1h",60,60,false),("24h",300,288,false),("7d",3600,168,true),("30d",14400,180,true)))
    assertEquals(ModelsPlane.Refusals,List("not-found","invalid","unavailable","internal"))
  }
  stored("MP: every request is the service's to admit first: one it refuses fails as the service failed it, and neither the ledger nor the readings were read") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    val refusal=new IllegalStateException("controlled refusal of the service")
    f.refusing.set(Some(refusal))
    List(Summary,history(HistoryRange.Hour),"/api/models/v1/unknown",Summary+"?x=1").foreach(path => assert(intercept[IllegalStateException](f.get(plane,path)) eq refusal,path))
    assertEquals((f.authorizations.get,f.asked.get,f.reads.get),(4,Vector.empty[Int],Vector.empty[FiniteDuration]))
    f.refusing.set(None)
    assertEquals(f.get(plane,Summary).status,Status.Ok)
    assertEquals((f.authorizations.get,f.asked.get.size,f.reads.get),(5,1,Vector(ModelsPlane.ReadDeadline)))
  }
  stored("MP: only the two resources are answered: any other path or method under /api/models/ is not-found, a query string is invalid, nothing was read for either, and every response says no-store once") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    val unknown=List("/api/models/","/api/models/v1/","/api/models/v2","/api/models/v1/history","/api/models/v1/history/","/api/models/v1/history/2h","/api/models/v1/history/1h/","/api/models/v1/history/1H","/api/models/v1x")
    unknown.foreach { path =>
      val answer=f.get(plane,path)
      assertEquals((answer.status,answer.body,answer.header("Cache-Control")),(Status.NotFound,"""{"error":"not-found"}""",List("no-store")),path)
    }
    List(Method.POST,Method.PUT,Method.DELETE,Method.HEAD).foreach(method => List(Summary,history(HistoryRange.Day)).foreach(path => assertEquals(f.ask(plane,method,path).status,Status.NotFound,s"$method $path")))
    List(Summary+"?range=1h",Summary+"?",history(HistoryRange.Hour)+"?x").foreach { path =>
      val answer=f.get(plane,path)
      assertEquals((answer.status,answer.body,answer.header("Cache-Control")),(Status.BadRequest,"""{"error":"invalid"}""",List("no-store")),path)
    }
    assertEquals((f.asked.get,f.reads.get),(Vector.empty[Int],Vector.empty[FiniteDuration]))
    List("/api/models","/api/account/v1","/api/modelsx/v1").foreach(path => assert(!plane.routes.isDefinedAt(Request[IO](Method.GET,Uri.unsafeFromString(path))),path))
    List(Summary,history(HistoryRange.Hour)).foreach(path => assertEquals(f.get(plane,path).header("Cache-Control"),List("no-store"),path))
  }
  stored("MP: a store that fails is unavailable, and no line is told; anything else that fails an answer is internal, with one fixed line and nothing of the failure in the body") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
    val marked="MARKED-PRIVATE-TEXT"
    f.failing.set(Some(StorageFailure(StorageFailureClass.OutcomeUnknown,Some(new java.sql.SQLException(marked)))))
    List(Summary,history(HistoryRange.Week)).foreach { path =>
      val answer=f.get(plane,path)
      assertEquals((answer.status,answer.body,answer.header("Cache-Control")),(Status.ServiceUnavailable,"""{"error":"unavailable"}""",List("no-store")),path)
    }
    assertEquals(f.lines.get,Vector.empty[String])
    f.failing.set(Some(new IllegalArgumentException(marked)))
    List(Summary,history(HistoryRange.Week)).foreach { path =>
      val answer=f.get(plane,path)
      assertEquals((answer.status,answer.body),(Status.InternalServerError,"""{"error":"internal"}"""),path)
    }
    assertEquals(f.lines.get,Vector.fill(2)("models plane: an answer failed"))
    // A binding whose state cannot be told fails the answer the same way.
    val broken=f.plane(Some(ModelsBinding(narrow33,Reported,narrowAdoption,IO.raiseError(new IllegalArgumentException(marked)),IO.pure(false))),None)
    assertEquals(f.get(broken,Summary).status,Status.InternalServerError)
    assert(!f.lines.get.exists(_.contains(marked)))
  }
  stored("MP: a failed rebuilding read short-circuits the summary, and the same plane asks again on the next request") { fixture =>
    val f = fixture()
    val first = new java.util.concurrent.atomic.AtomicBoolean(true)
    val rebuilding = IO(first.getAndSet(false)).flatMap {
      case true => IO.raiseError(StorageFailure(StorageFailureClass.OutcomeUnknown, None))
      case false => IO.pure(true)
    }
    val plane = f.plane(Some(ModelsBinding(narrow33, Reported, narrowAdoption, IO.pure(verified), rebuilding)), None)
    assertEquals(f.get(plane, Summary).status, Status.ServiceUnavailable)
    assert(f.asked.get.isEmpty && f.reads.get.isEmpty && f.lines.get.isEmpty)
    assertEquals(member(f.ok(plane, Summary), "embedding", "rebuilding"), Json.True)
    assertEquals((f.asked.get.size, f.reads.get.size), (1, 1))
  }
  stored("MP: a stored row that the port did not write fails the answer that reads it as internal, with the line of a stored row; an answer that does not read it is given") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    f.process(writer).minute(minute-1,Some(IndexState(10,9,1,0)))
    assert(f.backend.plant(f.namespace,otherWriter,minute-200,PlantedRow.NegativeNumber))
    assertEquals(f.get(plane,history(HistoryRange.Day)).status,Status.InternalServerError)
    assertEquals(f.lines.get,Vector("models plane: a stored row failed its read"))
    assertEquals((f.get(plane,history(HistoryRange.Hour)).status,f.get(plane,Summary).status),(Status.Ok,Status.Ok))
    // The reading of the index under an earlier adoption likewise.
    f.adopt(wide32,Reported,at("2026-10-01T09:00:00Z")); f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
    f.backend.plantIndex(f.namespace,AdoptionKey(wide32.id,at("2026-10-01T09:00:00Z")),minute-5000)
    assertEquals(f.get(plane,Summary).status,Status.InternalServerError)
    assertEquals(f.lines.get,Vector.fill(2)("models plane: a stored row failed its read"))
  }

  // ── The models in use ──
  stored("MP: a service without an embedding block answers embedding and index as null, reads neither ledger nor readings, and has an annotation member only where it has such a model") { fixture =>
    val f=fixture()
    f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z")); f.process(writer).minute(minute-1,Some(IndexState(10,9,1,0)))
    assertEquals(f.ok(f.plane(None,None),Summary),Json.obj("version" -> Json.fromInt(1),"at" -> Json.fromString("2026-12-05T14:02:30Z"),"embedding" -> Json.Null,"index" -> Json.Null))
    assertEquals(member(f.ok(f.plane(None,Some(annotator)),Summary),"annotation"),
      Json.obj("model" -> Json.fromString("deepseek-ai/DeepSeek-V4.1-Flash-1017"),"revision" -> Json.fromString("2026-10-17"),"policy" -> Json.fromString("strict-json-schema:responseTokens32768")))
    assertEquals((f.asked.get,f.reads.get),(Vector.empty[Int],Vector.empty[FiniteDuration]))
  }
  stored("MP: a binding states the adoption it is bound under: a key that no ledger gives, and a key of another manifest than the bound one, are refused where the plane is made, as a configuration") { fixture =>
    val f=fixture()
    List(AdoptionKey(narrow33.id,at("2026-12-04T22:00:00.0000001Z")),AdoptionKey("no-id",at("2026-12-04T22:00:00Z")),AdoptionKey(wide33.id,at("2026-12-04T22:00:00Z")))
      .foreach(key => assertEquals(intercept[RetrievalError](f.plane(f.bound(narrow33,Reported,key,verified),None)).code,"config",key.toString))
    assertEquals((f.asked.get,f.reads.get),(Vector.empty[Int],Vector.empty[FiniteDuration]))
  }
  stored("MP: the identity's four states are states of an answer of status 200: declared, verified with its time, unverified with its beginning, and the hold with its beginning and the manifest the service reports, beside the bound one") { fixture =>
    val f=fixture()
    val adopted=AdoptionKey.of(f.adopt(wide32,Reported,at("2026-11-26T10:05:00Z")))
    def identity(state: IdentityState): Json = member(f.ok(f.plane(f.bound(wide32,Reported,adopted,state),None),Summary),"embedding","identity")
    assertEquals(identity(IdentityState.Declared),Json.obj("state" -> Json.fromString("declared")))
    assertEquals(identity(verified),Json.obj("state" -> Json.fromString("verified"),"at" -> Json.fromString("2026-12-05T14:02:18Z")))
    assertEquals(identity(IdentityState.Unverified(at("2026-12-05T13:40:00Z"))),Json.obj("state" -> Json.fromString("unverified"),"since" -> Json.fromString("2026-12-05T13:40:00Z")))
    val held=f.ok(f.plane(f.bound(wide32,Reported,adopted,IdentityState.Changed(narrow33,at("2026-12-05T11:48:00Z"))),None),Summary)
    assertEquals(members(member(held,"embedding","identity")),List("state","since","reported"))
    assertEquals((text(member(held,"embedding","identity","state")),text(member(held,"embedding","identity","since"))),("changed","2026-12-05T11:48:00Z"))
    assertEquals((text(member(held,"embedding","identity","reported","id")),text(member(held,"embedding","manifest","id")),text(member(held,"embedding","adopted","id"))),(narrow33.id,wide32.id,wide32.id))
    assertEquals(member(held,"embedding","identity","reported","dimensions"),Json.fromInt(256))
  }
  stored("MP: a manifest is given with its id, its model, revision, dimensions and normalization, its two prefixes as it states them, and its details or null; a source is reported or declared") { fixture =>
    val f=fixture()
    val reported=f.ok(f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None),Summary)
    assertEquals(member(reported,"embedding","manifest"),Json.obj(
      "id" -> Json.fromString(narrow33.id),"model" -> Json.fromString("google/embeddinggemma-2"),"revision" -> Json.fromString("914f7f89a1b2c3d4e5f60718293a4b5c6d7e8f90:vllm-0.33.0:bf16:text-only:8192:mean"),
      "dimensions" -> Json.fromInt(256),"normalization" -> Json.fromString("cosine"),"queryPrefix" -> Json.fromString("task: search result | query: "),"documentPrefix" -> Json.fromString("title: none | text: "),
      "details" -> Json.obj("name" -> Json.fromString("EmbeddingGemma 2"),"weights" -> Json.fromString("5c0e21ab"*8),"runtime" -> Json.fromString("vLLM 0.33.0"),"dtype" -> Json.fromString("bfloat16"),
        "pooling" -> Json.fromString("mean"),"maxInputTokens" -> Json.fromInt(8192),"nativeDimensions" -> Json.fromInt(768),"matryoshka" -> Json.arr(Json.fromInt(512),Json.fromInt(256),Json.fromInt(128)))))
    assertEquals(member(reported,"embedding","source"),Json.fromString("reported"))
    val stated=f.ok(f.plane(f.bound(declared,Declared,AdoptionKey(declared.id,at("2026-11-20T08:30:00Z")),IdentityState.Declared),None),Summary)
    assertEquals((member(stated,"embedding","manifest","details"),member(stated,"embedding","source")),(Json.Null,Json.fromString("declared")))
    assertEquals(members(member(stated,"embedding")),List("manifest","source","identity","adopted","earlier"))
    assertEquals((member(stated,"embedding","adopted"),member(stated,"embedding","earlier"),member(stated,"index")),(Json.Null,Json.arr(),Json.Null))
  }
  stored("MP: the texts of a manifest that another service chose reach the answer as they are: quotes, angle brackets, a backslash, the control characters a manifest may hold and letters beyond ASCII decode from valid JSON to exactly those texts") { fixture =>
    val hostile="\"<script>alert('x')</script>\\ \u0000\u0001\u0008\u0009\n\r\u001f </textarea> \u00e9\u65e5\u672c\ud83d\ude00 & {} [] \u2028\u202e end\""
    val manifest=EmbeddingManifest(EmbeddingSpace("model "+hostile,"revision "+hostile,768,sendDimensions=false,"query "+hostile,"document "+hostile,"cosine"),
      Some(ManifestDetails("name "+hostile,"5c0e21ab"*8,"runtime "+hostile,"dtype "+hostile,"pooling "+hostile,8192,768,Nil)))
    // The texts are a manifest's: its format admits them, and its document reads back as the same manifest.
    manifest.validate()
    assertEquals(EmbeddingManifest.parse(manifest.json.noSpaces),manifest)
    val f=fixture()
    val adopted=AdoptionKey.of(f.adopt(manifest,Reported,at("2026-11-01T00:00:00Z"))); f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
    val answer=f.get(f.plane(f.bound(manifest,Reported,adopted,IdentityState.Changed(manifest,at("2026-12-05T11:48:00Z"))),None),Summary)
    assertEquals(answer.status,Status.Ok)
    // The body is JSON as it was sent, with no raw control character in it.
    assert(answer.body.forall(_>=' '),"a raw control character in the body")
    val json=answer.json
    List(List("embedding","manifest"),List("embedding","identity","reported")).foreach { path =>
      val shown=member(json,path*)
      assertEquals(List("model","revision","queryPrefix","documentPrefix").map(name => text(member(shown,name))),List("model ","revision ","query ","document ").map(_+hostile),path.toString)
      assertEquals(List("name","runtime","dtype","pooling").map(name => text(member(shown,"details",name))),List("name ","runtime ","dtype ","pooling ").map(_+hostile),path.toString)
    }
    assertEquals(text(member(elements(member(json,"embedding","earlier")).head,"manifest","model")),"model "+hostile)
  }
  stored("MP: the adoption given is the ledger's last, whatever this process is bound to, and the earlier ones follow it, the newest first, each until the time of the one that replaced it; an earlier adoption has the count and the minute of the last reading of the index under it, or neither") { fixture =>
    val f=fixture()
    // The first manifest, another, and the first again: two adoptions of one manifest's id, each with a reading of its own.
    val first=f.adopt(wide32,Reported,at("2026-09-01T09:00:00Z")); val other=f.adopt(wide33,Declared,at("2026-10-01T09:00:00Z"))
    val again=f.adopt(wide32,Reported,at("2026-11-01T09:00:00.123456Z")); val current=f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
    f.unit { readings =>
      readings.recordIndex(AdoptionKey.of(first),minuteOf(at("2026-10-01T08:59:00Z")),IndexState(4100,4000,90,10))
      readings.recordIndex(AdoptionKey.of(again),minuteOf(at("2026-12-04T21:58:00Z")),IndexState(5800,5700,80,20))
      // A reading under the current adoption, and one of another namespace's, are no earlier adoption's.
      readings.recordIndex(AdoptionKey.of(current),minute-1,IndexState(5900,100,5800,0))
    }
    val beside=fixture(); beside.unit(_.recordIndex(AdoptionKey.of(other),minute-1,IndexState(1,1,0,0)))
    // This process is still bound to the manifest it started with, under the adoption it started under.
    val embedding=member(f.ok(f.plane(f.bound(wide32,Reported,AdoptionKey.of(again),verified),None),Summary),"embedding")
    assertEquals(member(embedding,"adopted"),Json.obj("id" -> Json.fromString(narrow33.id),"source" -> Json.fromString("reported"),"at" -> Json.fromString("2026-12-04T22:00:00Z")))
    assertEquals(text(member(embedding,"manifest","id")),wide32.id)
    val earlier=elements(member(embedding,"earlier"))
    assertEquals(earlier.map(members),List(List("manifest","source","from","until","embedded","at"),List("manifest","source","from","until"),List("manifest","source","from","until","embedded","at")))
    assertEquals(earlier.map(e => (text(member(e,"manifest","id")),text(member(e,"source")),text(member(e,"from")),text(member(e,"until")))),List(
      (wide32.id,"reported","2026-11-01T09:00:00.123456Z","2026-12-04T22:00:00Z"),(wide33.id,"declared","2026-10-01T09:00:00Z","2026-11-01T09:00:00.123456Z"),(wide32.id,"reported","2026-09-01T09:00:00Z","2026-10-01T09:00:00Z")))
    assertEquals(List(earlier.head,earlier.last).map(e => (member(e,"embedded"),text(member(e,"at")))),List((number(5700),"2026-12-04T21:58:00Z"),(number(4000),"2026-10-01T08:59:00Z")))
    assert(!members(embedding).contains("earlierTruncated"))
    assert(!members(embedding).contains("rebuilding"))
    assertEquals(f.asked.get,Vector(ModelsPlane.MaxEarlier+2))
  }
  stored("MP: an answer shows twenty earlier adoptions and says where the ledger holds more: with twenty-one adoptions nothing is said, with twenty-two the member is there and true; adoptions of one id at one time share a reading and fail nothing") { fixture =>
    def earlierOf(adoptions: Int): Json = {
      val f=fixture()
      (1 to adoptions).foreach(n => f.adopt(if(n%2==0) wide32 else wide33,Reported,at("2026-01-01T00:00:00Z").plusSeconds(n*3600L)))
      member(f.ok(f.plane(f.bound(wide33,Reported,AdoptionKey(wide33.id,at("2026-01-01T01:00:00Z")),verified),None),Summary),"embedding")
    }
    val (within,beyond)=(earlierOf(21),earlierOf(22))
    assertEquals((elements(member(within,"earlier")).size,members(within).contains("earlierTruncated")),(20,false))
    assertEquals((elements(member(beyond,"earlier")).size,member(beyond,"earlierTruncated")),(20,Json.True))
    assertEquals(elements(member(beyond,"earlier")).map(e => text(member(e,"from"))),(1 to 20).toList.map(n => at("2026-01-01T00:00:00Z").plusSeconds((22-n)*3600L).toString))
    // A ledger does not order its adoptions by their times: the same manifest twice at one time is one key of a reading.
    val f=fixture(); val same=at("2026-11-01T09:00:00Z")
    f.adopt(wide32,Reported,same); f.adopt(wide33,Reported,same); f.adopt(wide32,Reported,same); f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
    f.unit(_.recordIndex(AdoptionKey(wide32.id,same),minute-9,IndexState(7,6,1,0)))
    assertEquals(elements(member(f.ok(f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None),Summary),"embedding","earlier")).map(e => e.hcursor.downField("embedded").focus),
      List(Some(number(6)),None,Some(number(6))))
  }
  stored("MP: two adoptions of one manifest recorded at the same microsecond are one key, for the index as for the earlier ones: the process bound under the later of the two answers, before a write of its own, the reading that was written under the first") { fixture =>
    val f=fixture(); val same=at("2026-12-05T13:30:00Z"); val whole=IndexState(421,421,0,0)
    val first=f.adopt(wide32,Reported,same)
    f.process(otherWriter).minuteUnder(AdoptionKey.of(first),minute-20,whole)
    f.adopt(wide33,Reported,at("2026-12-05T13:45:00Z"))
    // A later start adopts the first manifest anew, and its clock gives the time of the first adoption again.
    val again=f.adopt(wide32,Reported,same)
    assertEquals((f.adoptions.get.size,AdoptionKey.of(again)),(3,AdoptionKey.of(first)))
    val answer=f.ok(f.plane(f.bound(wide32,Reported,AdoptionKey.of(again),verified),None),Summary)
    assertEquals(member(answer,"index"),Json.obj("minute" -> Json.fromString("2026-12-05T13:42:00Z"),"sources" -> number(421),"embedded" -> number(421),"pending" -> number(0),"failed" -> number(0)))
    assertEquals(elements(member(answer,"embedding","earlier")).map(e => (text(member(e,"manifest","id")),e.hcursor.downField("embedded").focus)),List((wide33.id,None),(wide32.id,Some(number(421)))))
  }
  stored("MP: rebuilding is present and true while the service says so and absent otherwise; the plane derives nothing for it") { fixture =>
    val f=fixture()
    f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z")); f.process(writer).minute(minute-1,Some(IndexState(5812443,1801857,4010583,3)))
    def embedding(rebuilding: Boolean): Json = member(f.ok(f.plane(Some(ModelsBinding(narrow33,Reported,narrowAdoption,IO.pure(verified),IO.pure(rebuilding))),None),Summary),"embedding")
    assertEquals(members(embedding(true)),List("manifest","source","identity","rebuilding","adopted","earlier"))
    assertEquals(member(embedding(true),"rebuilding"),Json.True)
    // A large backlog right after an adoption is not the plane's to read as a rebuild.
    assertEquals(members(embedding(false)),List("manifest","source","identity","adopted","earlier"))
  }
  stored("MP: the index is the last reading under the bound adoption where its minute is among the last sixty of the answer's time, with its minute: a later minute without one does not hide it, an older one is not given, nor one of a later minute than the answer's, and of two processes' readings of a minute the one written first") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
    f.process(writer).minuteUnder(narrowAdoption,minute-60,IndexState(100,90,8,2))
    assertEquals(member(f.ok(plane,Summary),"index"),Json.Null)
    f.process(writer).minuteUnder(narrowAdoption,minute-59,IndexState(101,91,8,2))
    assertEquals(member(f.ok(plane,Summary),"index"),Json.obj("minute" -> Json.fromString("2026-12-05T13:03:00Z"),"sources" -> number(101),"embedded" -> number(91),"pending" -> number(8),"failed" -> number(2)))
    f.process(otherWriter).minuteUnder(narrowAdoption,minute-3,IndexState(200,150,40,10)); f.process(writer).minuteUnder(narrowAdoption,minute-3,IndexState(201,151,40,10))
    f.process(writer).minute(minute-2,None); f.process(writer).minute(minute-1,None)
    // Of two readings of one minute under one adoption the readings keep the one written first, whatever the writers' ids.
    val last=Json.obj("minute" -> Json.fromString("2026-12-05T13:59:00Z"),"sources" -> number(200),"embedded" -> number(150),"pending" -> number(40),"failed" -> number(10))
    assertEquals(member(f.ok(plane,Summary),"index"),last)
    assertEquals(members(f.ok(plane,Summary)),List("version","at","embedding","index"))
    // A minute of the index's series that was not kept under the adoption (a process without one) is no reading of this member.
    f.process(otherWriter).minute(minute-1,Some(IndexState(300,1,299,0)))
    assertEquals(member(f.ok(plane,Summary),"index"),last)
    // The window is of the answer's time: in the reading's own minute it is given, a minute before that it is not.
    f.now.set(at("2026-12-05T13:59:00Z"))
    assertEquals(member(f.ok(plane,Summary),"index"),last)
    f.now.set(at("2026-12-05T13:58:59Z"))
    assertEquals(member(f.ok(plane,Summary),"index"),Json.Null)
  }
  stored("MP: the index is the reading under the key of the adoption the answering process is bound under: right after a start that adopted it is none, whatever the earlier process read under the earlier adoption's key, another one, then this process's own; a process still bound under the earlier adoption answers that adoption's") { fixture =>
    val f=fixture()
    val earlier=f.adopt(wide33,Reported,at("2026-11-26T10:05:00Z")); val later=f.adopt(narrow33,Reported,at("2026-12-05T14:01:10Z"))
    def read(index: IndexState,at: String): Json = Json.obj("minute" -> Json.fromString(at),"sources" -> number(index.sources),"embedded" -> number(index.embedded),"pending" -> number(index.pending),"failed" -> number(index.failed))
    // The last minute of the process that the start replaced: everything embedded, under the earlier model.
    val (whole,begun)=(IndexState(421,421,0,0),IndexState(421,0,421,0))
    f.process(otherWriter).minuteUnder(AdoptionKey.of(earlier),minute-2,whole)
    val started=f.plane(f.bound(narrow33,Reported,AdoptionKey.of(later),verified),None)
    assertEquals(member(f.ok(started,Summary),"index"),Json.Null)
    f.process(writer).minuteUnder(AdoptionKey.of(later),minute-1,begun)
    assertEquals(member(f.ok(started,Summary),"index"),read(begun,"2026-12-05T14:01:00Z"))
    // The ledger's last adoption is the later one: a process that holds its binding answers what was read under its own.
    val held=f.ok(f.plane(f.bound(wide33,Reported,AdoptionKey.of(earlier),verified),None),Summary)
    assertEquals((text(member(held,"embedding","adopted","id")),member(held,"index")),(narrow33.id,read(whole,"2026-12-05T14:00:00Z")))
    assertEquals(elements(member(held,"embedding","earlier")).map(e => (text(member(e,"manifest","id")),member(e,"embedded"),text(member(e,"at")))),List((wide33.id,number(421),"2026-12-05T14:00:00Z")))
  }

  // ── The history ──
  stored("MP: a range begins and ends at whole multiples of its step, its end is excluded, and its last point is the step that holds the answer's time, whatever that time is; it has the points of its range") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    List("2026-12-05T14:02:30Z","2026-12-05T14:00:00Z","2026-12-05T13:59:59.999Z","2026-12-05T23:59:59Z","2026-12-06T00:00:00Z").foreach { time =>
      f.now.set(at(time))
      HistoryRange.values.foreach { range =>
        val answer=f.ok(plane,history(range))
        val (from,until)=(at(text(member(answer,"from"))).getEpochSecond,at(text(member(answer,"until"))).getEpochSecond)
        assertEquals((member(answer,"version"),member(answer,"range"),member(answer,"stepSeconds")),(Json.fromInt(1),Json.fromString(range.code),Json.fromInt(range.stepSeconds)),s"$time $range")
        assertEquals((from%range.stepSeconds,until%range.stepSeconds,(until-from)/range.stepSeconds),(0L,0L,range.points.toLong),s"$time $range")
        val now=at(time).getEpochSecond
        assert(until-range.stepSeconds<=now && now<until,s"$time $range: the last point does not hold the time")
        assertEquals(longs(member(answer,"covered")),List.fill(range.points)(Some(0L)),s"$time $range")
        assertEquals(members(answer),List("version","range","from","until","stepSeconds","covered","calls","index","marks"))
      }
    }
    f.now.set(Now)
    val day=f.ok(plane,history(HistoryRange.Day))
    assertEquals((text(member(day,"from")),text(member(day,"until"))),("2026-12-04T14:05:00Z","2026-12-05T14:05:00Z"))
    val month=f.ok(plane,history(HistoryRange.Month))
    assertEquals((text(member(month,"from")),text(member(month,"until"))),("2026-11-05T16:00:00Z","2026-12-05T16:00:00Z"))
  }
  stored("MP: the ranges of an hour and of a day read the stored minutes, those of a week and of a month the settled hours only: a minute that is not settled is in the first two and in neither of the others, and the last point may be partly recorded") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    val process=f.process(writer)
    // Two minutes of the step that holds now (14:00 to 14:05 for a day), and three of the hour before.
    List(minute-2,minute-1,minute-40,minute-39,minute-38).foreach { at => process.embedded(EmbeddingPurpose.Document,Duration.Zero,20.millis,completed(1)); process.minute(at,None) }
    def covered(range: HistoryRange): List[Option[Long]] = longs(member(f.ok(plane,history(range)),"covered"))
    assertEquals(covered(HistoryRange.Hour).takeRight(3),List(Some(1L),Some(1L),Some(0L)))
    assertEquals(covered(HistoryRange.Hour).flatten.sum,5L)
    assertEquals((covered(HistoryRange.Day).last,covered(HistoryRange.Day).flatten.sum),(Some(2L),5L))
    assertEquals((covered(HistoryRange.Week).flatten.sum,covered(HistoryRange.Month).flatten.sum),(0L,0L))
    assertEquals(entries(f.ok(plane,history(HistoryRange.Week))),Nil)
    // The hour before is settled: the long ranges have its three minutes, and nothing of the hour in progress.
    f.unit(_.settle(hour-1))
    assertEquals((covered(HistoryRange.Week).takeRight(2),covered(HistoryRange.Month).last),(List(Some(3L),Some(0L)),Some(3L)))
    assertEquals(longs(member(entry(f.ok(plane,history(HistoryRange.Week)),"embedding","documents"),"completed")).takeRight(2),List(Some(3L),None))
  }
  stored("MP: a number of a point is what was recorded, 0 where the point was recorded and nothing was counted, and null in a gap; the range's member is the sum, and an entry has the members of its role") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    val process=f.process(writer)
    // 13:57: two calls of documents, one of them failed. 13:58: recorded, no call. 13:59: not recorded. 14:00: two of queries, and an annotation call.
    process.embedded(EmbeddingPurpose.Document,1.millis,30.millis,completed(4)); process.embedded(EmbeddingPurpose.Document,Duration.Zero,2.seconds,EmbeddingCallEnd.Failed(Some("model-timeout")))
    process.minute(minute-5,Some(IndexState(100,90,8,2)))
    process.minute(minute-4,Some(IndexState(100,95,3,2)))
    process.embedded(EmbeddingPurpose.Query,Duration.Zero,15.millis,completed(1)); process.embedded(EmbeddingPurpose.Query,Duration.Zero,15.millis,EmbeddingCallEnd.Cancelled)
    process.annotated(AnnotationPurpose.Annotation,Duration.Zero,900.millis,AnnotationCallEnd.Completed(Some(TokenUsage(700,90))))
    process.minute(minute-2,None)
    val answer=f.ok(plane,history(HistoryRange.Hour))
    assertEquals(entries(answer),List("embedding" -> "documents","embedding" -> "queries","embedding" -> "all","annotation" -> "annotation"))
    def last(json: Json): List[Option[Long]] = longs(json).takeRight(6)
    val (documents,queries,all,annotation)=(entry(answer,"embedding","documents"),entry(answer,"embedding","queries"),entry(answer,"embedding","all"),entry(answer,"annotation","annotation"))
    def recorded(first: Long,fourth: Long): List[Option[Long]] = List(Some(first),Some(0L),None,Some(fourth),None,None)
    assertEquals(last(member(answer,"covered")),List(Some(1L),Some(1L),Some(0L),Some(1L),Some(0L),Some(0L)))
    assertEquals((last(member(documents,"completed")),last(member(documents,"failed","model-timeout"))),(recorded(1,0),recorded(1,0)))
    assertEquals(List("texts","bytes","inputTokens","usageCalls","inFlightMax").map(name => last(member(documents,name))),List(recorded(4,0),recorded(40,0),recorded(12,0),recorded(1,0),recorded(1,0)))
    assertEquals((last(member(queries,"completed")),last(member(queries,"cancelled"))),(recorded(0,1),recorded(0,1)))
    assertEquals((last(member(all,"completed")),last(member(all,"cancelled")),last(member(all,"texts"))),(recorded(1,1),recorded(0,1),recorded(4,1)))
    // The members of an entry: those of its role, the failure names that occur, and no greatest number in flight for the purposes together.
    assertEquals(members(documents),List("role","purpose","completed","cancelled","failed","texts","bytes","inputTokens","usageCalls","inFlightMax","wait","request","total","range"))
    assertEquals(members(all),List("role","purpose","completed","cancelled","failed","texts","bytes","inputTokens","usageCalls","wait","request","total","range"))
    assertEquals(members(annotation),List("role","purpose","completed","cancelled","failed","inputTokens","outputTokens","usageCalls","inFlightMax","wait","request","total","range"))
    assertEquals((members(member(documents,"failed")),members(member(queries,"failed")),members(member(all,"failed"))),(List("model-timeout"),Nil,List("model-timeout")))
    assertEquals((last(member(annotation,"inputTokens")),last(member(annotation,"outputTokens"))),(recorded(0,700),recorded(0,90)))
    // The range's members: one number each.
    assertEquals(members(member(documents,"range")),List("completed","cancelled","failed","texts","bytes","inputTokens","usageCalls","inFlightMax","wait","request","total","busiest"))
    assertEquals(List("completed","cancelled","texts","bytes","inputTokens","usageCalls","inFlightMax").map(name => member(documents,"range",name)),List(1L,0L,4L,40L,12L,1L,1L).map(number))
    assertEquals(member(documents,"range","failed"),Json.obj("model-timeout" -> number(1)))
    assertEquals((member(all,"range","completed"),member(all,"range","cancelled"),member(all,"range","texts")),(number(2),number(1),number(5)))
    // The index: the last reading of a point and the greatest of what waited, null where no reading was written.
    assertEquals(members(member(answer,"index")),List("sources","embedded","pending","pendingMax","failed"))
    def read(first: Long,second: Long): List[Option[Long]] = List(Some(first),Some(second),None,None,None,None)
    assertEquals(List("sources","embedded","pending","pendingMax","failed").map(name => last(member(answer,"index",name))),List(read(100,100),read(90,95),read(8,3),read(8,3),read(2,2)))
  }
  stored("MP: a percentile is the nearest rank in the counts, placed linearly inside its bucket, in microseconds; the purposes together are added before a percentile is taken, a point without an observation has null, and the range's is of all its points added") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    val process=f.process(writer)
    // 13:58: a hundred calls of documents that ran for 2 ms (within the bound of 2.512 ms and above that of 1.995 ms).
    (1 to 100).foreach(_ => process.embedded(EmbeddingPurpose.Document,Duration.Zero,2.millis,completed(1)))
    // And ten of queries that waited 1.5 s and ran for 500 ms: their total is 2 s.
    (1 to 10).foreach(_ => process.embedded(EmbeddingPurpose.Query,1500.millis,500.millis,completed(1)))
    process.minute(minute-4,None)
    // 13:59: recorded, no call. 14:00: one call of documents beyond the largest bound.
    process.minute(minute-3,None)
    process.embedded(EmbeddingPurpose.Document,Duration.Zero,1000.seconds,completed(1))
    process.minute(minute-2,None)
    val answer=f.ok(plane,history(HistoryRange.Hour))
    def tail(of: Json,histogram: String,name: String): List[Option[Long]] = longs(member(of,histogram,name)).takeRight(5).take(3)
    val (documents,queries,all)=(entry(answer,"embedding","documents"),entry(answer,"embedding","queries"),entry(answer,"embedding","all"))
    assertEquals(members(member(documents,"request")),List("count","p50","p95","p99"))
    // A hundred observations in one bucket of 1995 to 2512: the rank r lies at 1995 + 517·r/100, to the nearest whole number.
    assertEquals(List("count","p50","p95","p99").map(tail(documents,"request",_)),List(
      List(Some(100L),Some(0L),Some(1L)),List(Some(2254L),None,Some(794300000L)),List(Some(2486L),None,Some(794300000L)),List(Some(2507L),None,Some(794300000L))))
    // The documents did not wait: every wait is in the first bucket, 0 to 1 ms, placed by its rank.
    assertEquals(List("p50","p95","p99").map(tail(documents,"wait",_).head),List(Some(500L),Some(950L),Some(990L)))
    // The queries: wait 1.5 s in the bucket of 1259 to 1585 ms, request 500 ms in that of 398.1 to 501.2 ms, total 2 s in that of 1995 to 2512 ms.
    assertEquals(List("wait","request","total").map(histogram => tail(queries,histogram,"p50").head),List(Some(1422000L),Some(449650L),Some(2253500L)))
    assertEquals(List("wait","request","total").map(histogram => tail(queries,histogram,"count")),List.fill(3)(List(Some(10L),Some(0L),Some(0L))))
    // Together: 110 totals, a hundred of 2 ms and ten of 2 s. The 50th percentile is the 55th of the hundred, the 95th the fifth of the ten, the 99th the ninth.
    assertEquals(List("count","p50","p95","p99").map(tail(all,"total",_).head),List(Some(110L),Some(2279L),Some(2253500L),Some(2460300L)))
    // The range: every point added. Documents: 101 requests, a hundred in the bucket of 2 ms and one beyond the last bound.
    assertEquals(List("count","p50","p95","p99").map(name => member(documents,"range","request",name)),List(101L,2259L,2491L,2512L).map(number))
    assertEquals(member(queries,"range","total"),Json.obj("count" -> number(10),"p50" -> number(2253500),"p95" -> number(2512000),"p99" -> number(2512000)))
    // An entry without an observation of a histogram in the whole range has its count 0 and its percentiles null.
    val idle=fixture(); val recorded=idle.process(writer)
    recorded.recorder.embedding.call(EmbeddingPurpose.Document).flatMap(_.ended(EmbeddingCallEnd.Failed(Some("model-busy")))).unsafeRunSync()
    recorded.minute(minute-1,None)
    assertEquals(member(entry(idle.ok(idle.plane(idle.bound(narrow33,Reported,narrowAdoption,verified),None),history(HistoryRange.Hour)),"embedding","documents"),"range","total"),
      Json.obj("count" -> number(0),"p50" -> Json.Null,"p95" -> Json.Null,"p99" -> Json.Null))
  }
  stored("MP: the busiest minute of a purpose is its own, and that of the purposes together is the minute with the most calls of both, which is neither the greater of the two nor their sum; of several such minutes the latest; none where no call ended") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    val process=f.process(writer)
    def calls(at: Long,documents: Int,queries: Int): Unit = {
      (1 to documents).foreach(_ => process.embedded(EmbeddingPurpose.Document,Duration.Zero,5.millis,completed(1)))
      (1 to queries).foreach(n => process.embedded(EmbeddingPurpose.Query,Duration.Zero,5.millis,if(n%2==0) EmbeddingCallEnd.Cancelled else EmbeddingCallEnd.Failed(None)))
      process.minute(at,None)
    }
    // Documents are busiest at 13:20 (nine), queries at 13:40 (seven), and both together at 13:50 and at 13:51 (six and five).
    calls(minute-42,9,1); calls(minute-22,2,7); calls(minute-12,6,5); calls(minute-11,6,5); calls(minute-10,1,0)
    def busiest(range: HistoryRange,purpose: String): Json = member(entry(f.ok(plane,history(range)),"embedding",purpose),"range","busiest")
    def held(calls: Long,from: String,seconds: Long): Json = Json.obj("calls" -> number(calls),"from" -> Json.fromString(from),"seconds" -> number(seconds))
    assertEquals((busiest(HistoryRange.Hour,"documents"),busiest(HistoryRange.Hour,"queries"),busiest(HistoryRange.Hour,"all")),
      (held(9,"2026-12-05T13:20:00Z",60),held(7,"2026-12-05T13:40:00Z",60),held(11,"2026-12-05T13:51:00Z",60)))
    // The figure of both together is one that a minute had: more than either purpose's own, less than the two of them added.
    assert(11>9.max(7) && 11<9+7)
    // A day's points are of five minutes: the minute is found among the minutes of the point that holds the most.
    assertEquals((busiest(HistoryRange.Day,"documents"),busiest(HistoryRange.Day,"queries"),busiest(HistoryRange.Day,"all")),
      (held(9,"2026-12-05T13:20:00Z",60),held(7,"2026-12-05T13:40:00Z",60),held(11,"2026-12-05T13:51:00Z",60)))
    // The long ranges read hours: the figure is still a minute's calls, and the place is the hour that minute was in.
    f.unit(_.settle(hour-1))
    List(HistoryRange.Week,HistoryRange.Month).foreach { range =>
      assertEquals((busiest(range,"documents"),busiest(range,"queries"),busiest(range,"all")),(held(9,"2026-12-05T13:00:00Z",3600),held(7,"2026-12-05T13:00:00Z",3600),held(11,"2026-12-05T13:00:00Z",3600)),range.toString)
    }
    // An hour two days before with as many calls in a minute: of two hours with the same figure, the later one is given.
    calls((hour-49)*60+5,9,0); f.unit(_.settle(hour-49))
    assertEquals((busiest(HistoryRange.Week,"documents"),busiest(HistoryRange.Month,"documents")),(held(9,"2026-12-05T13:00:00Z",3600),held(9,"2026-12-05T13:00:00Z",3600)))
    // No call ended: an entry of a pair that only has a call in flight has no busiest minute.
    val quiet=fixture(); val waiting=quiet.process(writer)
    waiting.recorder.embedding.call(EmbeddingPurpose.Query).flatMap(call => call.queued *> call.started).unsafeRunSync()
    waiting.minute(minute-1,None)
    assertEquals(member(entry(quiet.ok(quiet.plane(quiet.bound(narrow33,Reported,narrowAdoption,verified),None),history(HistoryRange.Hour)),"embedding","queries"),"range","busiest"),Json.Null)
  }
  stored("MP: a stored reading of no ended call is no busiest minute: with a zero alone, a zero of the purposes together and a purpose without the series, every entry's busiest is null in every range; beside a minute in which a call ended, the zero is not the one given") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    val ended=Series.call(ModelPair.Documents,CallMeasure.EndedMax).get
    def stored(at: Long,documents: Option[Long]): Unit = f.unit(_.record(writer,at,List(Reading.of(Series.RecorderMinute,60),Reading.of(Series.call(ModelPair.Documents,CallMeasure.Completed).get,0),
      Reading.of(Series.call(ModelPair.Queries,CallMeasure.Completed).get,0),Reading.of(Series.ended(ModelRole.Embedding),0))++documents.map(Reading.of(ended,_))))
    // The port takes a zero as well formed; the recorder writes none. Two minutes of a zero, one of them later.
    stored(minute-200,Some(0)); stored(minute-20,Some(0)); stored(minute-10,None)
    f.unit(_.settle(hour-4))
    def busiest(range: HistoryRange,purpose: String): Json = member(entry(f.ok(plane,history(range)),"embedding",purpose),"range","busiest")
    HistoryRange.values.toList.foreach { range =>
      assertEquals(entries(f.ok(plane,history(range))),List("embedding" -> "documents","embedding" -> "queries","embedding" -> "all"),range.toString)
      assertEquals((busiest(range,"documents"),busiest(range,"queries"),busiest(range,"all")),(Json.Null,Json.Null,Json.Null),range.toString)
    }
    // A minute in which three calls ended, earlier than the zeros of its range: the latest row is not taken for the greatest.
    f.unit(_.record(otherWriter,minute-30,List(Reading.of(ended,3))))
    def held(from: String): Json = Json.obj("calls" -> number(3),"from" -> Json.fromString(from),"seconds" -> number(60))
    assertEquals((busiest(HistoryRange.Hour,"documents"),busiest(HistoryRange.Day,"documents")),(held("2026-12-05T13:32:00Z"),held("2026-12-05T13:32:00Z")))
    assertEquals((busiest(HistoryRange.Hour,"all"),busiest(HistoryRange.Day,"all"),busiest(HistoryRange.Hour,"queries")),(Json.Null,Json.Null,Json.Null))
  }
  stored("MP: the marks are the adoptions inside the range that replaced another, the oldest first: the ledger's first adoption is none, one outside the range is none, and of more adoptions than the plane asks for the oldest it was given is none") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),None)
    def marks(range: HistoryRange): List[(String,String)] = elements(member(f.ok(plane,history(range)),"marks")).map(mark => text(member(mark,"at")) -> text(member(mark,"id")))
    assertEquals(marks(HistoryRange.Month),Nil)
    // The first adoption, inside every long range, replaced nothing.
    f.adopt(wide32,Reported,at("2026-12-01T10:00:00Z"))
    assertEquals((marks(HistoryRange.Week),marks(HistoryRange.Month)),(Nil,Nil))
    f.adopt(wide33,Reported,at("2026-12-04T22:00:00.5Z")); f.adopt(narrow33,Reported,at("2026-12-05T13:30:00Z"))
    val (second,third)=("2026-12-04T22:00:00.500Z" -> wide33.id,"2026-12-05T13:30:00Z" -> narrow33.id)
    assertEquals((marks(HistoryRange.Hour),marks(HistoryRange.Day),marks(HistoryRange.Week),marks(HistoryRange.Month)),(List(third),List(second,third),List(second,third),List(second,third)))
    assertEquals(f.asked.get.distinct,Vector(ModelsPlane.MaxEarlier+2))
    // The bounds of a range: its first second is inside, its end is not.
    f.now.set(at("2026-12-05T14:29:59Z"))
    assertEquals(marks(HistoryRange.Hour),List(third))
    f.now.set(at("2026-12-05T14:30:00Z"))
    assertEquals(marks(HistoryRange.Hour),Nil)
    f.now.set(Now)
    // A ledger that holds more than the plane asks for: the oldest adoption it was given may be the first, and is no mark.
    val long=fixture(); val began=at("2026-12-05T13:10:00Z")
    (0 until 30).foreach(n => long.adopt(if(n%2==0) wide32 else wide33,Reported,began.plusSeconds(n*60L)))
    val marked=elements(member(long.ok(long.plane(long.bound(wide33,Reported,AdoptionKey(wide33.id,began.plusSeconds(29*60L)),verified),None),history(HistoryRange.Hour)),"marks")).map(mark => text(member(mark,"at")))
    assertEquals(marked,(9 until 30).toList.map(n => began.plusSeconds(n*60L).toString))
    // A service without an embedding block has no ledger to read: no mark, and the ledger is not asked.
    val none=fixture(); none.adopt(wide32,Reported,at("2026-12-01T10:00:00Z")); none.adopt(wide33,Reported,at("2026-12-05T13:30:00Z"))
    assertEquals((member(none.ok(none.plane(None,None),history(HistoryRange.Hour)),"marks"),none.asked.get),(Json.arr(),Vector.empty[Int]))
  }
  stored("MP: nothing of a request, of a failure or of a recording process is in an answer: a writer's id, a namespace and a refused code's text are in no body") { fixture =>
    val f=fixture(); val plane=f.plane(f.bound(narrow33,Reported,narrowAdoption,verified),Some(annotator))
    f.adopt(wide32,Reported,at("2026-10-01T09:00:00Z")); f.adopt(narrow33,Reported,at("2026-12-04T22:00:00Z"))
    val process=f.process(writer)
    process.embedded(EmbeddingPurpose.Document,Duration.Zero,5.millis,EmbeddingCallEnd.Failed(Some("controlled-private-code")))
    process.minute(minute-1,Some(IndexState(10,9,1,0)))
    val bodies=(Summary::HistoryRange.values.toList.map(history)).map(path => f.get(plane,path)).map { answer => assertEquals(answer.status,Status.Ok); answer.body }
    List(writer,f.namespace,"controlled-private-code").foreach(forbidden => bodies.foreach(body => assert(!body.contains(forbidden),forbidden)))
    // The code that is none of the fixed ones was counted under the one name for those.
    assertEquals(members(member(entry(f.ok(plane,history(HistoryRange.Hour)),"embedding","documents"),"failed")),List("other"))
  }
}
/** The contract on the in-memory readings. */
final class MemoryModelsPlaneContract extends ModelsPlaneContract {
  protected def repo = Repo.Dummy
}
