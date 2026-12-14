package chronicle

import chronicle.api.*
import java.math.{BigDecimal as Decimal}
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexPlan,TermPlan}

/** The shared-index Archive seam. Only memory and PostgreSQL have a Chronicle ArchiveIndex today;
  * MongoDB and ClickHouse need their own joined standing, publication and field reads first. */
private[chronicle] object ManifestArchiveInterfaces {
  enum Surface { case Table, Cards }

  /** A validated position; `route` is always Statements for the table. `embeddings` are distinct
    * texts, not identities: the indices in the calls below are term or clause indices, never vector indices. */
  final case class Page(surface: Surface,query: ArchiveQuery,parsed: ParsedArchiveExpression,route: ClauseRoute,
    cursor: Option[ArchiveCursor],embeddings: List[String])

  /** One complete fold. Map each returned MemberMatch.clause through indices before combining batches. */
  final case class Membership(corpus: ValueCorpus,indices: Vector[Int],clauses: Vector[MemberClause])
  /** One global piece cut; never split it into smaller ranks or refill exclusions. `fields` is applied
    * BEFORE the cut, not to the result. Take evidence from this execution, not a second rank. */
  final case class Window(index: Int,text: String,fields: ArchiveExpression,mode: RetrievalMode,plan: Option[LexPlan],
    excluded: Vector[TermPlan],reach: HybridReach)
  final case class Calls(members: List[Membership],windows: List[Window])

  /** Snapshot materialization of ids ONLY. None means unrestricted; Some(empty) means none. Replayable,
    * not a database iterator. Supply to the internal restriction on ONE RankRequest, never scope.among. */
  type QualifyingIds = Vector[String]

  /** Result of a complete members fold (one row per match), or a ref from the final piece window.
    * `index` already uses page-wide numbering. The corpus, not the shape of the id, identifies head words. */
  final case class Word(index: Int,corpus: ValueCorpus,source: String,version: String,publication: Option[String],hit: MemberMatch)
  final case class Candidate(index: Int,ref: RankedRef)
  final case class Facts(words: Vector[Word],candidates: Vector[Candidate])

  /** A selection address in a joined read, stamped with that namespace's incarnation. The logical
    * slot locates an item; its historical (possibly absent) tie ordinal is NOT a storage address. */
  final case class Address(corpus: ValueCorpus,session: UUID,version: String,publication: Option[String],incarnation: Incarnation,slot: Int,id: String)
  /** Independent facts read from the live authority: current pin and Chronicle installation receipt
    * (for pieces), exact named serving view and its entry at the logical slot. Not the origin's view. */
  final case class Authority(address: Address,view: ContentView,current: Option[ManifestPin],receipt: Option[ManifestPin],
    tieOrdinal: Option[Int],authorized: Boolean)
  final case class Bound(address: Address,view: ContentView,tieOrdinal: Option[Int])
  /** Order is decided on refs, before paying for any bodies. Word plans contain effective typed items. */
  final case class Place(ref: Bound,operand: String,word: Option[TermPlan])
  final case class Selection(page: ArchiveResult,places: Map[UUID,List[Place]])

  /** A named view read after binding; retirement is not a missing or inconsistent piece. */
  enum PieceRead {
    case Available(chunk: Chunk)
    case Retired(ref: Bound)
  }

  /** Bound to the joined page (including its decoded position and route) as well as the reader. */
  trait Fields {
    /** Raw readable live heads, including unpublished and indexing-off. No index read. Full tags for
      * tag predicates and first tag for Tags order; generated tags only under current consent. */
    def browse(): ArchiveResult
    /** Evaluate a nontrivial field-only formula locally, once per distinct formula needed by a rank. */
    def qualifyingIds(fields: ArchiveExpression): QualifyingIds
    /** The store evaluates the full expression (NOT over all readable live heads), counts distinct
      * sessions before seek, orders, cuts and materializes its own rows. Count scope is exact iff no
      * window was consulted. Use full tags, effective job and nanosecond time; never export the corpus. */
    def finishList(facts: Facts): Selection
    /** Field-qualify each complete head flag only for its own clause, union with every candidate
      * session, merge/count/seek. Materialize returned rows only. Neither finish joins retrieval
      * tables nor evaluates words/vectors. Bind selected identities through this snapshot's hydration. */
    def finishClauses(facts: Facts): Selection
  }
  trait Hydration {
    /** Validate exact source, lifetime, version, named revision/generation, receipt, logical slot/id
      * and live authority; return also the independent tie ordinal. No payload; mismatch = projection. */
    def bind(address: Address): Bound
    /** Authorize the named view, distinguish retirement from projection mismatch, measure/admit view
      * and whole piece before fetching. Never hydrate a replacement, origin's revision or lookahead. */
    def piece(ref: Bound): PieceRead
  }
  /** The only cut capability offered to the consumer. Its form and dimensions come from successful
    * unrestricted standing; the caller supplies the compared vector and the pre-cut field ids. */
  trait Windows {
    def standing: (StoredVector,Int)
    def rank(window: Window,ids: Option[QualifyingIds],vector: List[Double]): Ranked
  }
  trait Snapshot {
    def fields: Fields
    def hydration: Hydration
    def members[A](batch: Membership,initial: A)(append: (A,MemberRef) => A): A
    def windows: Option[Windows]
  }
  /** Adapter side only. Forward members to the corpus's RetrievalReads; attach the optional ids
    * to the request and call the pieces RetrievalReads.rank exactly once. No store-private search. */
  trait ReadUnit {
    def fields: Fields
    def hydration: Hydration
    def now: EpochSeconds
    /** Remaining allowance, recomputed at call time against one page deadline. */
    def remaining: ReadDeadline
    def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A
    def rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked
    /** Check enabled reader, own target if indexing, deployed descriptor/form, unknown then pending
      * across the unrestricted readable universe. A successful return grants a cut capability. */
    def semantic(): (StoredVector,Int)
  }
  trait Joined {
    /** One reader-scoped repeatable state. Enforce thread and callback lifetime; no nested reads or
      * escaping views/cursors. After leaving it check the indexing epoch in a FRESH read before
      * returning ANY answer, including empty. Admission precedes counts/cuts; consent gates indexed
      * content, not raw fields. Table uncharged, limit 1–100 with lookahead/anchor. Cards use the
      * cumulative ArchiveSearchPolicy budget plus caller admission, charge selected rows/tags once,
      * including list lookahead/anchor, cap each statement and check serialized result before return. */
    protected def read[A](reader: String,page: Page,budget: ReadBudget)(work: ReadUnit => A): A
    final def joined[A](reader: String,page: Page,budget: ReadBudget)(work: Snapshot => A): A =
      read(reader,page,budget)(unit => work(ManifestArchiveRules.scoped(reader,page,unit)))
  }

  /** Pure preflight and request construction. The adapter attaches D3's optional internal ids to
    * `rank`'s request, and supplies the standing-checked vector for window.text to RetrievalReads.rank. */
  trait Planning {
    def listRanking: ArchiveRanking
    def clauseRanking: ArchiveRanking
    def page(surface: Surface,reader: String,query: ArchiveQuery): Page
    def calls(page: Page): Calls
    def members(batch: Membership,scope: RetrievalScope,remaining: ReadDeadline): MembersRequest
    def rank(window: Window,scope: RetrievalScope,remaining: ReadDeadline): RankRequest
  }

  /** Pure rules shared by consumers and field/hydration adapters. `listScores` works on complete
    * word folds and whole windows, before full-expression filtering or seek. `listPlaces` accepts the
    * bound witnesses of ONE session, including their original term indices. `clausePlaces` consumes
    * that session's pieces in ArchiveClauseMerge order, not an independently scored set. */
  trait Rules extends Planning {
    def listScores(parsed: ParsedArchiveExpression,facts: Facts): Map[String,Decimal]
    def pieceScore(score: Double,session: UUID,piece: UUID): Decimal
    def flatScore: Decimal
    def bind(selected: Address,authority: Authority): Bound
    def matchedView(row: ArchiveRow,positiveHead: Boolean,positivePiece: Boolean): Option[ContentView]
    def listPlaces(parsed: ParsedArchiveExpression,words: List[(Int,Bound)],semantic: List[(Int,Double,Bound)]): List[Place]
    def clausePlaces(clauses: List[ArchiveClause],session: ArchiveClauseSession,pins: Map[(Int,UUID),Bound]): List[Place]
    def places(place: Place,read: PieceRead,remaining: Int): List[ArchiveSourceMatch]
  }
}
