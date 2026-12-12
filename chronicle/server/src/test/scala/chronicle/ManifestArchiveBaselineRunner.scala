package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64,UUID}
import scala.util.Try

private[chronicle] object ManifestArchiveBaselineRunner {
  import ManifestArchiveInterfaces.Surface
  import ManifestArchiveBaselineFixtures.{Backend,Corpus,east}
  import ManifestArchiveBaselineTraffic.{bytes,number}

  type Vectors = String => Option[List[Double]]
  type Answer = Either[DomainError,ArchiveSearchResult]
  type Request = (Surface,String,ArchiveQuery,ReadBudget,Vectors) => Answer

  val defaultVectors: Vectors = _ => Some(east)
  val missingVectors: Vectors = _ => None

  /** Application's cursor-before-embedding preflight. A missing scripted lookup leaves the vector missing for
    * the actual door to refuse. Table results get an empty evidence list only in the common test result type. */
  def legacy(index: ArchiveIndex): Request = (surface,reader,q,budget,lookup) => refused {
    if(surface==Surface.Cards) ArchiveSearchPolicy.page(q.limit)
    val parsed = ArchiveExpression.parse(q.expression)
    val route = if(surface==Surface.Cards) ArchiveClauses.route(q,parsed) else ClauseRoute.Statements
    val texts = route match {
      case ClauseRoute.Clauses(clauses) =>
        ArchivePaging.decode(q,reader,true,index.searchRanking)
        clauses.map(_.text).distinct
      case ClauseRoute.Statements =>
        ArchivePaging.page(q.limit)
        ArchivePaging.decode(q,reader,ArchiveExpression.relevanceOrdered(q,parsed),index.ranking)
        if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.distinct
    }
    val vectors = texts.flatMap(text => lookup(text).map(ArchiveVector(text,_)))
    surface match {
      case Surface.Table => ArchiveSearchResult(index.browse(reader,q,parsed,vectors),Nil)
      case Surface.Cards => index.sourceSearch(reader,q,parsed,vectors,budget)
    }
  }

  def refused(work: => ArchiveSearchResult): Answer =
    try Right(work) catch { case error: DomainError => Left(error) }

  def decoded(cursor: String): Json = Wire.parse(new String(Base64.getUrlDecoder.decode(cursor),UTF_8))
  def recode(json: Json): String = Base64.getUrlEncoder.withoutPadding().encodeToString(json.noSpaces.getBytes(UTF_8))
  private def cursor(value: Option[String]): Json = value.flatMap(s => Try(decoded(s)).toOption).getOrElse(Json.Null)
  private def pin(view: Option[ContentView]): Json = view.fold(Json.Null)(Wire.encode(ContentView.codecJson,_))
  private def text(s: String): Json = Json.fromString(s)
  private def string(value: String): Json = if(value.length<=160) text(value) else Json.obj("prefix" -> text(value.take(160)),"sha256" -> text(Wire.hash(value)))
  private def array(values: Iterable[Json]): Json = Json.fromValues(values)
  private def emit(json: Json): Unit = println(s"archive-baseline ${json.noSpaces}")

  enum Door { case Legacy, Shared }
  final case class Observation(answer: Answer,lookups: List[String],charges: List[Long])
  final case class Step(label: String,surface: Surface,query: ArchiveQuery,reader: String,deployment: String,observation: Observation)

  final class Driver(caseName: String,backend: Backend,corpus: Corpus,makeRequest: Backend => Request,side: Door,observe: Step => Unit) {
    private val request = makeRequest(backend)
    def under(store: Backend): Driver = new Driver(caseName,store,corpus,makeRequest,side,observe)
    private var order = 0
    private val maximumRequests = 160
    private val occurrences = scala.collection.mutable.Map.empty[(String,Surface),Int]
    private def header(label: String): List[(String,Json)] = List("case" -> text(caseName),"step" -> text(label),
      "backend" -> text(backend.name),"door" -> text(side.toString),"deployment" -> text(backend.config.profile),
      "vectorForm" -> text(backend.form.toString))

    def apply(label: String,surface: Surface,q: ArchiveQuery,reader: String="a",vectors: Vectors=defaultVectors,
        admission: ReadAdmission=ReadAdmission.unlimited): Observation = {
      order += 1
      require(order<=maximumRequests,"unbounded archive fixture walk")
      val occurrence = occurrences.getOrElse((label,surface),0)+1
      occurrences((label,surface)) = occurrence
      val looked = List.newBuilder[String]
      val attempts = List.newBuilder[Long]
      val charged = List.newBuilder[Long]
      val lookup: Vectors = word => { looked += word; vectors(word) }
      val budget = if(surface==Surface.Table) ReadBudget.unrestricted else ReadBudget.admitted(new ReadAdmission {
        def consume(size: Long): Unit = { attempts += size; admission.consume(size); charged += size; () }
      })
      val (answer,traffic) = backend.traffic.measured(side==Door.Shared)(request(surface,reader,q,budget,lookup))(_.toOption.map(_.page.rows.map(_.head.id).toSet))
      val used = looked.result(); val charges = charged.result()
      // A diagnostic of the expression after execution, not a preplanner for either door.
      val route = Try(ArchiveExpression.parse(q.expression)).toOption.map { parsed =>
        if(surface==Surface.Table) "list"
        else ArchiveClauses.route(q,parsed) match {
          case ClauseRoute.Statements => "fallback"
          case ClauseRoute.Clauses(Nil) => "clauses-empty"
          case ClauseRoute.Clauses(_) => "clauses"
        }
      }
      val body = answer.fold(error => Json.obj("refusal" -> text(error.code)),result => {
        val page = result.page
        val payload = if(surface==Surface.Table) Wire.encode(ArchiveResult.codecJson,page) else Wire.encode(ArchiveSearchResult.codecJson,result)
        Json.obj("total" -> number(page.total),"scope" -> text(page.textScope.toString),
          "window" -> page.annChunkLimitPerOperand.fold(Json.Null)(number(_)),"relevance" -> Json.fromBoolean(page.relevanceOrdered),
          "next" -> cursor(page.nextCursor),"resultJsonUtf8" -> number(bytes(payload.noSpaces)),
          "deliveredRowsJsonUtf8" -> number(page.rows.map(r => bytes(Wire.encode(ArchiveRow.codecJson,r).noSpaces)).sum),
          "deliveredTagsJsonUtf8" -> number(page.rows.map(r => bytes(array(r.tags.map(text)).noSpaces)).sum),
          "rows" -> array(page.rows.map(r => Json.obj("id" -> text(r.head.id.toString),"role" -> corpus.roles.get(r.head.id).fold(Json.Null)(text),
            "head" -> pin(Some(r.head.view)),"published" -> pin(r.publishedView),"matched" -> pin(r.matchedView)))),
          "evidence" -> array(result.evidence.map(e => Json.obj("id" -> text(e.sessionId.toString),
            "places" -> array(e.matches.map(Wire.encode(ArchiveSourceMatch.codecJson,_)))))))
      })
      emit(Json.fromFields(header(label)++List("request" -> number(order),"occurrence" -> number(occurrence),"surface" -> text(surface.toString),
        "expression" -> string(q.expression),"sort" -> text(q.sort.toString),"direction" -> text(q.direction.toString),
        "limit" -> number(q.limit),"preferRelevance" -> Json.fromBoolean(q.preferRelevance),"reader" -> text(reader),
        "routeByExpression" -> route.fold(Json.Null)(text),"replay" -> cursor(q.cursor),
        "vectorsRequested" -> array(used.map(string)),"admissionAttempts" -> array(attempts.result().map(number)),"admitted" -> array(charges.map(number)),"answer" -> body,"traffic" -> traffic)))
      val observation = Observation(answer,used,charges)
      observe(Step(label,surface,q,reader,backend.config.profile,observation))
      observation
    }

    def fixture(): Unit = emit(Json.fromFields(header("fixture") :+ ("roles" -> array(corpus.all.map { p =>
      Json.obj("role" -> text(p.role),"owner" -> text(p.owner),"id" -> text(p.id.toString),"head" -> pin(Some(p.head)),
        "publication" -> pin(p.published),"messages" -> number(p.request.messages.size))
    }))))

    def find(label: String,p: ManifestArchiveBaselineFixtures.Plant,literal: String): SessionMessageSearchResult = {
      val result = backend.archive.searchSessionMessages("a",p.id,p.published.get,literal,None,10)
      emit(Json.fromFields(header(label)++List("surface" -> text("Find"),"id" -> text(p.id.toString),"role" -> text(p.role),
        "literal" -> text(literal),"result" -> Wire.encode(SessionMessageSearchResult.codecJson,result))))
      result
    }
  }
}
