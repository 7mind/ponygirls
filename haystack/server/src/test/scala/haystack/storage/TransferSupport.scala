package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.application.TestQueries
import haystack.domain.*
import haystack.query.{Search, SearchInput, SearchSort, SearchSummary}
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import ponygirls.auth.{AccountTransferSupport, IndexingPolicy}
import ponygirls.retrieval.{RetrievalMode, RetrievalProfile}
import TestSupport.*

/** What the cases of a migration share: a corpus written through the ordinary ports, every answer of the items' port
  * that two stores must give alike, and a migration over two storages. Synthetic content only. */
object TransferSupport {
  val policy = ProjectionPolicy("transfer-contract-metadata", true, Vector("/public"), 4096)
  /** No embedding: the index is lexical, as a server without an embedding endpoint has it. */
  val profile: Option[RetrievalProfile] = None
  /** The policy the account corpus's preferences were chosen under. */
  val indexing: IndexingPolicy = AccountTransferSupport.Policy
  val Creator = Principal("Créator/雪", "human", "creator-token")
  val FormerAuthor = Principal("FormerAuthor", "human", "former-token")
  val RefusedOnly = Principal("RefusedOnly", "agent", "refused-token")

  /** A write the corpus made: the operation, its principal and what the commit answered (the revision, or the code and
    * the current revision of a refusal). */
  final case class Written(operation: AcceptedOperation, principal: Principal, answer: Either[(String, Option[Long]), (Long, ItemMetadata)])

  private def document(title: String, status: String = "actual", fields: String = "{}", links: String = "[]", tags: String = "[]", description: String = "d"): String =
    s"""{"title":"$title","description":"$description","fields":$fields,"type":"fact","status":"$status","importance":"low","human-attention":"cleared","links":$links,"tags":$tags}"""

  /** The corpus: items with several revisions by several principals and tokens, an item archived and restored, links
    * and tags, keys that order differently by their text and by their qualified id, a document heavier than a small
    * piece, refused writes of each final kind, and a request sent twice. Answers every write it made, in order. */
  def corpus(items: ItemRepository): IO[Vector[Written]] = {
    val heavy = "word " * 6000
    val plan: Vector[(String, Long, String, Principal, Long)] = Vector(
      ("p:a", 0L, document("Alpha first", fields = """{"public":{"note":"approved searchable words"},"n":9007199254740993,"private":"confidential"}"""), Alice, 0L),
      ("p:a", 1L, document("Alpha second", tags = """["red","blue"]""", links = """[["rel","q:z"]]"""), Bot, 60L),
      ("p:a", 2L, document("Alpha third", tags = """["red"]""", links = """[["rel","q:z"],["rel","p:b"]]""", fields = """{"public":"third witness","n":-1e-16383}"""), Creator, 120L),
      ("p:b", 0L, document("Beta", tags = """["blue"]"""), Bot, 1L),
      ("p:b", 1L, document("Beta", status = "archived", tags = """["blue"]"""), Alice, 61L),
      ("p:b", 2L, document("Beta restored", tags = """["blue","green"]"""), Bot, 121L),
      ("q:z", 0L, document("Zed 😀", description = "ＥＸＡＣＴ café", links = """[["rel","p:a"]]""", fields = """{"public":"exact phrase here","n":1e131071}"""), Creator, 2L),
      ("p:big", 0L, document("Big", description = heavy), Alice, 3L),
      ("p:big", 1L, document("Bigger", description = heavy + "more"), Alice, 63L),
      // Keys whose order by their text is not the order of their qualified ids.
      ("a:x", 0L, document("in a"), Alice, 4L), ("a1:y", 0L, document("in a1"), Bot, 5L), ("a-b:z", 0L, document("in a-b"), Alice, 6L),
      ("p:~tilde", 0L, document("tilde"), Bot, 7L), ("%D0%B6:%D0%BA%D0%BB%D1%8E%D1%87", 0L, document("кириллица"), Creator, 8L), ("p:100%25", 0L, document("percent"), Alice, 9L),
      ("p:archived", 0L, document("Gone", status = "archived"), Bot, 10L),
      // An author and the principal of a refused write that no account row names, spelt with capitals: identities the
      // accounts retain by what the items and the ledger hold alone.
      ("p:authored", 0L, document("Authored"), FormerAuthor, 11L), ("p:nothing-of-hers", 3L, document("Nothing"), RefusedOnly, 12L),
      // Refused, each recorded: a conflict with the revision found, an item that is not there, a document outside the rules.
      ("p:a", 0L, document("Alpha again"), Alice, 200L), ("p:a", 1L, document("Alpha stale"), Bot, 201L),
      ("p:none", 4L, document("Nothing"), Alice, 202L),
      ("p:invalid", 0L, document("Invalid").replace("\"links\":[]", "\"links\":[],\"unknown\":1"), Bot, 203L))
    plan.traverse { (key, revision, text, principal, seconds) =>
      val operation = op(key, revision, text)
      items.commit(operation, principal, Now.plusSeconds(seconds)).attempt.map {
        case Right(done) => Written(operation, principal, Right(done.revision -> done.metadata))
        case Left(fault: Fault) => Written(operation, principal, Left(fault.code -> fault.currentRevision))
        case Left(other) => throw other
      }
    }.flatTap(written => items.commit(written.head.operation, written.head.principal, Later).map(replay => assert(replay.replayed)))
  }

  private val queries = Vector("", "archived:all", "status:archived", "project:p type:fact", "id:\"q:z\"", "created-by:alice", "modified-by:bot", "alpha OR beta", "\"exact phrase\"",
    "ＣＡＦÉ", "tag:red", "tag:blue tag:green", "exists[\"/public\"]", "field[\"/n\"] = 9007199254740993", "archived:all field[\"/n\"] < 1e999999",
    "link:[\"rel\",\"q:z\"]", "linked-to:\"p:a\"", "linked-from:\"q:z\"", "modified-at < \"2026-10-07T18:01:30Z\"", "word")
  private val fragments = Vector("", "t", "tag:", "tag:r", "tags:b", "status:", "type:f", "importance:", "p:", "a", "q:z", "zz")
  private def stored(item: StoredItem): (String, Long, String, ItemMetadata) = (item.key.qualified, item.revision, item.documentCanonical, item.metadata)
  private def outcome[A](answer: IO[A]): IO[Either[String, A]] = answer.attempt.map(_.leftMap {
    case fault: Fault => "fault " + fault.code + fault.currentRevision.fold("")(" " + _)
    case other => other.getClass.getSimpleName
  })

  /** Every answer of the items' port about the corpus, each under a name: what two stores that hold the same answer
    * the same. A retried write is among them: each write of the corpus sent again answers what it answered, as a
    * replay, and the same identity with another operation is refused. `written` is what [[corpus]] answered. */
  def answers(items: ItemRepository, written: Vector[Written]): IO[Vector[(String, Any)]] = {
    val keys = (written.map(_.operation.key) :+ ItemKey("p", "never")).distinct
    def all(query: String, sort: SearchSort): IO[Vector[SearchSummary]] = {
      def loop(cursor: Option[String], found: Vector[SearchSummary]): IO[Vector[SearchSummary]] = items.search(SearchInput(query, limit = 3, cursor = cursor, sort = sort)).flatMap { page =>
        if (page.cursor.nonEmpty) loop(page.cursor, found ++ page.items) else IO.pure(found ++ page.items)
      }
      loop(None, Vector.empty)
    }
    for {
      current <- keys.traverse(key => outcome(items.current(key).map(_.map(stored))).map(s"current ${key.qualified}" -> _))
      history <- keys.traverse(key => outcome(items.history(key)).map(s"history ${key.qualified}" -> _))
      revisions <- keys.flatTraverse(key => (0L to 4L).toVector.traverse(n => outcome(items.revision(key, n).map(_.map(stored))).map(s"revision ${key.qualified} $n" -> _)))
      everything <- items.allCurrent().map(found => "all current" -> found.map(stored).sortBy(_._1))
      searches <- queries.traverse(query => outcome(items.search(SearchInput(query, limit = 100))).map(s"search $query" -> _))
      paged <- Search.SortFields.flatTraverse(field => Vector("asc", "desc").traverse(direction => all("archived:all", SearchSort(field, direction)).map(s"pages by $field $direction" -> _)))
      values <- Vector("type", "status", "importance", "tags", "unknown").traverse(set => outcome(items.observedValues(set)).map(s"values $set" -> _))
      completions <- fragments.traverse(fragment => outcome(items.complete(fragment)).map(s"complete $fragment" -> _))
      // The same request again: its recorded outcome, whatever was written since. Then its identity with another
      // operation, which no store takes.
      retried <- written.traverse(write => outcome(items.commit(write.operation, write.principal, Later.plusSeconds(900)).map(done => (done.revision, done.metadata, done.replayed)))
        .map(s"retry ${write.operation.requestId}" -> _))
      reused <- written.take(3).traverse(write => outcome(items.commit(op(write.operation.key.qualified, 0L, doc("another operation"), write.operation.requestId), write.principal, Later).void)
        .map(s"reuse ${write.operation.requestId}" -> _))
    } yield current ++ history ++ revisions ++ Vector(everything) ++ searches ++ paged ++ values ++ completions ++ retried ++ reused
  }

  /** The key file of the corpus's second factors: every store of a run opens the sealed secrets with it. */
  private lazy val vault = {
    val directory = java.nio.file.Files.createTempDirectory("haystack-transfer-keys-")
    Runtime.getRuntime.addShutdownHook(new Thread(() => { java.nio.file.Files.deleteIfExists(directory.resolve("totp.key")); java.nio.file.Files.deleteIfExists(directory); () }))
    AccountTransferSupport.vault(directory)
  }
  /** The account rows of the corpus, through the storage's account port (the account library's own corpus:
    * `AccountTransferSupport`): declared users with a tombstone, sessions, issued and revoked tokens, imperative
    * accounts in each state with a second factor and failures on their counters, an invitation, preferences. */
  def accountCorpus(storage: HaystackStorage): IO[AccountTransferSupport.Corpus] = IO.blocking(AccountTransferSupport.corpus(storage.accounts, vault))
  /** Every answer of the account port about that corpus. */
  def accountAnswers(storage: HaystackStorage, written: AccountTransferSupport.Corpus): IO[Vector[(String, Any)]] = IO.blocking(AccountTransferSupport.answers(storage.accounts, written))

  /** What a sign-up answers under the names that only the items and the ledger hold (an author, the principal of a
    * refused write, each in lower case), and under a name nothing holds: a store retains the first two, whichever
    * rows it keeps them in, and takes the third. */
  def identityAnswers(storage: HaystackStorage, written: AccountTransferSupport.Corpus): IO[Vector[(String, Any)]] =
    IO.blocking(Vector("formerauthor", "refusedonly", "freshname").map(name => s"sign-up as $name" -> AccountTransferSupport.signUp(storage.accounts, written, name)))

  /** What a sign-up answers under each of `names`, in turn, on a store whose account rows no corpus wrote: an import
    * of pieces made by hand. */
  def signUps(storage: HaystackStorage, names: Vector[String]): IO[Vector[Either[String, String]]] =
    IO.blocking(names.map(name => AccountTransferSupport.signUp(storage.accounts, AccountTransferSupport.unwritten(vault), name)))

  /** The sources of the corpus a lexical query of the index finds on a started storage, by id. */
  def retrieved(storage: HaystackStorage, text: String): IO[Vector[String]] =
    TestQueries(new HaystackRetrieval(policy, profile, storage.index, storage.background, None, 16)).search(text, RetrievalMode.Lexical, None, true, 0, 50).map(_.hits.map(_.id).toVector.sorted)

  /** The name the cases' migrations give their target, in the form a retirement holds. */
  val Successor = "memory://127.0.0.1:1/target_of_the_case"
  /** A store on the engine as the source of a case's migration. No tool migrates from such a store, and it keeps no
    * retirement: the migration's write to its source is nothing here, and its export says that it is not retired. */
  private final class Unretired(inner: HaystackStorage & StoreExport) extends HaystackStorage with StoreExport with StoreRetirement {
    def migrate(activityProjectId: String): IO[Unit] = inner.migrate(activityProjectId)
    def items: ItemRepository = inner.items
    def accounts: ponygirls.auth.AccountStorage = inner.accounts
    def index: ponygirls.retrieval.RetrievalStore = inner.index
    def background: ponygirls.retrieval.RetrievalStore = inner.background
    def initializeProjection: IO[Unit] = inner.initializeProjection
    def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A] = inner.exporting(bounds)(work)
    def standing: IO[StoreStanding] = inner.exporting(PieceBounds.production)(view => IO.pure(StoreStanding(view.origin, None)))
    def retire(retirement: Retirement): IO[Unit] = IO.unit
    def restore(retirement: Retirement): IO[Unit] = IO.unit
  }
  /** `source` as a migration takes it: with its own retirement where the store keeps one (PostgreSQL, memory). */
  def retirable(source: HaystackStorage & StoreExport): HaystackStorage & StoreExport & StoreRetirement = source match {
    case own: (HaystackStorage & StoreExport & StoreRetirement) => own
    case other => new Unretired(other)
  }
  /** A migration of `source` into `target` in pieces of `bounds`, with what it reported; `after` stops it for a case. */
  def migration(source: HaystackStorage & StoreExport, target: HaystackStorage & StoreImport & StoreExport, bounds: PieceBounds,
      lines: java.util.concurrent.ConcurrentLinkedQueue[String], after: StoreMigration.Step => IO[Unit] = _ => IO.unit, successor: String = Successor): StoreMigration =
    new StoreMigration(retirable(source), target, successor, Activity, bounds, line => IO { lines.add(line); () }, after, IO.pure(false))
}
