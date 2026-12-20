package chronicle.storage.clickhouse

import java.util.UUID
import ponygirls.clickhouse.{KeyRange, StageNames, StagedColumn, StagedTable}

/** One component of a key. Every form is written without a `/`, which is the separator of the components, and so that
  * two values of one component never give the same text: a key has one reading, and the keys that begin with some
  * components' values are exactly the keys of those values ([[Kind.prefix]]). */
enum KeyPart(val label: String) {
  /** Any text: a user's id, a login, a name, a tag, a digest. Written by [[Keys.text]]: `%` as `%25`, `/` as `%2F`, the
    * empty text as `%`, every other character as it is. Keys of one component order as the texts' UTF-8 bytes do but
    * for those two characters. */
  case Text(name: String) extends KeyPart(name)
  /** A UUID in its canonical form: 36 characters, lower case. */
  case Id(name: String) extends KeyPart(name)
  /** A whole number from 0 in `digits` decimal digits, zero-padded, so that the keys order as the numbers do: 10 digits
    * hold every `Int`, 19 every `Long`. */
  case Number(name: String, digits: Int) extends KeyPart(name)
  /** One of the fixed keys of a kind that has no other. */
  case Fixed(values: List[String]) extends KeyPart(values.mkString("|"))
}

/** What a component of a key is built from: a text, a UUID or a number, as its [[KeyPart]] asks. */
type KeyValue = String | UUID | Long | Int

/** One kind of Chronicle's rows in its `control` table: the logical table of the design's section 2.2
  * (`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`).
  *
  * @param name the kind as `control` holds it; every kind of Chronicle's begins with [[ChronicleKinds.Prefix]]
  * @param parts the components of a row's key, in their order; they are joined by `/`
  * @param body what the row's body holds, in words; a body is one line of JSON unless said otherwise
  * @param columns which typed columns the row sets, and to what: the values ClickHouse itself filters or orders by
  * @param replaces what the kind is in PostgreSQL
  * @param slice the slice of the design's section 7 that writes and reads the kind */
final case class Kind(name: String, parts: List[KeyPart], body: String, columns: String, replaces: String, slice: String) {
  private def written(part: KeyPart, value: KeyValue): String = (part, value) match {
    case (KeyPart.Text(_), text: String) => Keys.text(text)
    case (KeyPart.Id(_), id: UUID) => id.toString
    case (KeyPart.Number(_, digits), number: Long) => Keys.number(number, digits)
    case (KeyPart.Number(_, digits), number: Int) => Keys.number(number.toLong, digits)
    case (KeyPart.Fixed(values), text: String) if values.contains(text) => text
    case _ => throw new IllegalArgumentException(s"$name: ${part.label} is not written from $value")
  }
  private def joined(values: Seq[KeyValue]): String = parts.zip(values).map(written).mkString(Keys.Separator)
  /** The key of the row with these components, all of them, in the order of [[parts]]. */
  def key(values: KeyValue*): String = {
    require(values.size == parts.size, s"$name: a key has ${parts.size} components")
    joined(values)
  }
  /** What the keys of the rows with these leading components begin with, and no other key of the kind: the components
    * and the separator after them. Without a component it is the empty prefix, every row of the kind. */
  def prefix(values: KeyValue*): String = {
    require(values.size < parts.size, s"$name: a prefix has fewer than ${parts.size} components")
    if (values.isEmpty) "" else joined(values) + Keys.Separator
  }
  /** A page of the kind's rows under the leading components `values`, in key order, after the key `beyond`. */
  def page(values: KeyValue*)(beyond: Option[String], limit: Int): KeyRange = KeyRange(name, prefix(values*), beyond, limit, reverse = false)
}

/** How the components of a key are written. */
object Keys {
  val Separator = "/"
  /** A text as a component: without a `/`, never empty (a key is not), and read back by [[textOf]]. */
  def text(value: String): String = if (value.isEmpty) "%" else value.replace("%", "%25").replace("/", "%2F")
  /** The text of a component [[text]] wrote; anything else is no component. */
  def textOf(component: String): String = if (component == "%") "" else {
    val text = new StringBuilder
    var index = 0
    while (index < component.length) {
      val char = component.charAt(index)
      if (char == '%') {
        val escaped = component.substring(index, math.min(index + 3, component.length))
        text.append(escaped match { case "%25" => '%'; case "%2F" => '/'; case _ => throw new IllegalArgumentException("not a key component") })
        index += 3
      } else {
        require(char != '/', "not a key component")
        text.append(char)
        index += 1
      }
    }
    require(text.nonEmpty, "not a key component")
    text.result()
  }
  /** The most characters of a text as a component ([[text]] of it) where the text is a caller's: a user's id, a login, a
    * profile's name. The engine takes a key that travels in at most 131 072 bytes as a field of a read's request, which a
    * key of 14 563 characters always does, whatever its characters (`shared/clickhouse-runtime/README.md`, "What one
    * request may hold"). A component within this bound leaves 563 characters for the rest of its key: the separators,
    * ids of 36, digests of 64 and numbers of at most 19 characters, which is more than any kind with one text component
    * has (`ClickHouseKindsTest` holds every such kind to it). A start refuses a user or a profile beyond it
    * (`ClickHouseStorage.firstPhase`), so no row of the store has an owner beyond it, and a port asked for a longer id
    * answers as for an id that names nothing, before it builds a key. */
  val MaxText = 14000
  /** The most characters of a key that always travels within the engine's bound, whatever its characters. */
  val AlwaysFits = 14563
  /** Whether `value` is a text that a key of this store can hold as a component ([[MaxText]]). */
  def fits(value: String): Boolean = value.length <= MaxText && text(value).length <= MaxText
  def number(value: Long, digits: Int): String = {
    require(digits >= 1 && digits <= 19 && value >= 0 && (digits == 19 || value < math.pow(10, digits).toLong), s"$value is not a number of $digits digits")
    String.format(java.util.Locale.ROOT, "%0" + digits + "d", java.lang.Long.valueOf(value))
  }
}

/** The name space of Chronicle's own rows in its `control` table: every kind that begins with `ch.`, and no other. The
  * shared account adapter owns `account.` and the retrieval adapter `retrieval.`; nothing here reads or writes theirs.
  *
  * Every kind of the design's section 2.2 is declared here, also those that later slices fill, so that the keys, their
  * order and their prefixes are settled in one place. A kind that orders or filters its rows for a statement of the
  * adapter is small by rule M8 of the design: an index row of its own, keyed by what the statement selects by, and
  * deleted when it stops applying. `→` in a body: the row holds another row's key, as that row's kind writes it.
  *
  * Keys order by their UTF-8 bytes. A number inside a key is zero-padded ([[KeyPart.Number]]); a text inside a key is
  * written without `/` ([[KeyPart.Text]]), so `<owner>/` is the prefix of exactly one owner's rows whatever a user's id
  * holds. */
object ChronicleKinds {
  import KeyPart.*
  /** The prefix of every kind of Chronicle's own. */
  val Prefix = "ch."
  private val revision = Number("revision", 10)
  private val window = Number("window", 10)
  private def kind(name: String, parts: List[KeyPart], body: String, columns: String, replaces: String, slice: String): Kind =
    Kind(Prefix + name, parts, body, columns, replaces, slice)

  // The store's own rows.
  /** The layout of these kinds that the store is written in: the one row, [[LayoutKey]]. Body: the number, in digits. */
  val Layout: Kind = kind("layout", List(Fixed(List("chronicle"))), "the layout's number, in digits", "n1 the number", "ch_schema_migrations", "A0")
  /** The two counters of AccessEpochs, under [[SecurityKey]] and [[IndexingKey]]. No body. */
  val Epoch: Kind = kind("epoch", List(Fixed(List("security", "indexing"))), "none", "n1 the counter", "ch_security_epoch and its triggers", "A0")

  // Users, and what the credential store keeps of them.
  val User: Kind = kind("user", List(Text("user id")), "login, enabled, admin, credential hash", "s1 login", "ch_users", "A0")
  val Login: Kind = kind("login", List(Text("login")), "→ user", "", "the unique login of ch_users", "A0")
  val Session: Kind = kind("session", List(Text("hash")), "owner, end", "s1 owner, t1 end", "ch_sessions", "A5")
  val SessionBy: Kind = kind("sessionby", List(Text("owner"), Text("hash")), "none", "", "all sessions of an owner", "A5")
  val Token: Kind = kind("token", List(Id("token id")), "owner, name, scopes, hash, created, revoked", "s1 owner", "ch_tokens", "A5")
  val TokenHash: Kind = kind("tokenhash", List(Text("hash")), "→ token", "", "the unique hash of ch_tokens", "A5")
  val Group: Kind = kind("group", List(Id("group")), "owner, name", "s1 owner", "ch_groups", "A5")
  val Member: Kind = kind("member", List(Id("group"), Text("user")), "none", "", "ch_members", "A5")
  val MemberOf: Kind = kind("memberof", List(Text("user"), Id("group")), "none", "", "the groups of a user", "A5")
  val Invite: Kind = kind("invite", List(Id("invite")), "group, target, accepted", "t1 the invitation's end", "ch_invites", "A5")
  val InviteByGroup: Kind = kind("invitegroup", List(Id("group"), Id("invite")), "none", "", "ch_invites by group", "A5")
  val InviteByUser: Kind = kind("inviteuser", List(Text("target"), Id("invite")), "none", "", "ch_invites by target", "A5")
  val Mutation: Kind = kind("mutation", List(Text("owner"), Id("request id")), "operation digest, stored result", "", "ch_mutations", "A5")

  // Owner targets and the registry of profiles.
  val AccountFence: Kind = kind("accountfence", List(Fixed(List("account"))), "none", "", "the account unit commit fence", "A5")
  val Target: Kind = kind("target", List(Text("owner")), "profile, epoch", "s1 profile, n1 epoch", "ch_owner_targets", "A0")
  val Profile: Kind = kind("profile", List(Text("name")), "embedding space, policy, descriptor", "", "ch_index_profiles", "A0")
  val Space: Kind = kind("space", List(Text("name")), "the registered descriptor, as it is", "", "ch_embedding_spaces", "A0")

  // Sources, revisions and their content.
  val Source: Kind = kind("source", List(Text("owner"), Text("digest of the source key")), "→ src", "", "one source per owner and key", "A1")
  val Tombstone: Kind = kind("tombstone", List(Id("source")), "owner", "", "the permanent tombstone of ch_sources", "A5")
  val PurgeQ: Kind = kind("purgeq", List(Id("source")), "owner", "", "the erasure queue of purged sources", "A5")
  val Src: Kind = kind("src", List(Id("source")), "owner, key, head revision, published generation, tombstone, current epoch", "s1 owner, n1 head", "ch_sources", "A1")
  /** As slice A1 writes it: the head's revision, its count of messages and its latest time, and in `s1` the stage of the
    * fragments of the head's metadata values. The folded sort keys and the filter values of the archive index are A4b's
    * to add, with the layout's number. */
  val SrcBy: Kind = kind("srcby", List(Text("owner"), Id("source")),
    "the head's description for the archive index: its revision, messages and latest time (A4b: folded sort keys, filter values, tags)",
    "s1 the stage of the fragments of the head's metadata values, n1 head", "ch_revision_info of the head; the head's rows of ch_archive_fragments", "A1, A4b")
  val Receipt: Kind = kind("receipt", List(Id("source"), Id("request id")), "payload digest, the receipt", "", "ch_ingest_receipts", "A1")
  val Rev: Kind = kind("rev", List(Id("source"), revision),
    "envelope, counts, raw files, digest state, chain, binding, the epoch and how many of its segments it holds",
    "n1 messages, n2 what its description costs a read, s1 epoch, s2 how many of the epoch's segments it holds, in digits", "ch_revisions, ch_revision_info", "A1")
  /** One step of an epoch's growth: what one ingest (later: one upload part) staged for it. The engine opens a stage for
    * one table, so a segment names up to four stages, in `a1` at the places of [[ChronicleTables.SegmentTables]]; the
    * empty text stands for a table the segment staged no row of. */
  val Seg: Kind = kind("seg", List(Id("source"), Id("epoch"), Number("n", 10)),
    "one recorded step of an epoch: first position, messages, the byte range of each raw file, records, fragments",
    "n1 first position, n2 messages, a1 the stages of its messages, raw segments, records and fragments",
    "the rows below a revision's counts of ch_epoch_*", "A1")

  /** One reference per logical bucket intersected by a native payload row. The segment, not this row, names the stage. */
  val RawSpan: Kind = kind("rawspan", List(Id("source"), Id("epoch"), Number("file", 10), Number("bucket", 19), Number("start", 19)),
    "none", "s1 stage, s2 segment, n1 length, n2 stage ordinal", "byte seeks in ch_raw", "H5a")

  val FileRoot: Kind = kind("fileroot", List(Fixed(List("raw"))), "root binding and adoption state", "", "raw filesystem authority", "H5b")
  val FileObject: Kind = kind("fileobject", List(Id("object")), "root, owner, generation, length, digest and disposition", "", "point-addressed object naming and escape fences", "H5b")
  val FileSpan: Kind = kind("filespan", List(Id("source"), Id("epoch"), Number("file", 10), Number("bucket", 19), Number("start", 19)),
    "one logical bucket slice proof", "s1 object ID, n1 length", "filesystem byte seeks", "H5b")
  val FileObserved: Kind = kind("fileobserved", List(Id("object")), "root binding", "t1 first observation", "orphan scan age", "H5b")
  val FileOrphan: Kind = kind("fileorphan", List(Number("shard", 3)), "root binding", "s1 claimed object", "one outstanding orphan erase per shard", "H5b")
  val FileOwned: Kind = kind("fileowned", List(Id("source"), Id("object")), "none", "", "source-owned physical cleanup", "H5b")

  // Uploads.
  val Upload: Kind = kind("upload", List(Id("upload")), "declaration, phase, frontiers, digest state, unresolved parents and terminal history",
    "s1 owner, s2 source, n1 phase, n2 cleaned, t1 lease or terminal time", "ch_uploads, ch_upload_parents", "A6")
  val UploadBy: Kind = kind("uploadby", List(Text("owner"), Id("upload")), "none", "t1 lease end", "the owner's count of live attempts", "A6")
  val UploadSrc: Kind = kind("uploadsrc", List(Text("owner"), Text("source digest")), "→ upload", "t1 lease end", "one open attempt of a source, even before its first revision", "A6")
  val Intent: Kind = kind("intent", List(Text("owner"), Text("source digest"), Id("request id"), Number("attempt", 10)), "→ upload",
    "s1 declaration digest", "one retained attempt of an intent", "A6")
  val Part: Kind = kind("part", List(Id("upload"), Number("ordinal", 10)), "digest, segment frontiers and raw cuts",
    "a1 stages of private messages, raw, records and fragments", "ch_upload_parts", "A6")
  val UploadPurge: Kind = kind("uploadpurge", List(Text("owner"), Text("source digest"), Id("upload")), "none", "", "private upload cleanup by canonical source identity", "A6")

  val UploadFileProof: Kind = kind("uploadfileproof", List(Id("object"), Number("start", 19)),
    "one private logical bucket slice proof", "n1 length", "filesystem upload tail authentication", "H6b")

  // Jobs, checkpoints and the annotation ledger.
  /** A job as the store keeps it, with its retry epoch (the budget epoch of its annotation ledger) and whether it has
    * rows under [[Partial]]. `jobby` and `jobsrc` hold the same body. Written through one place, `JobRows`, by every
    * unit that changes a job: a head switch, a claim, each operation of a claim, a start. */
  val Job: Kind = kind("job", List(Id("job")),
    "source, revision, profile, state, fence, run, attempts, lease, hold, error, stage, window counts, indexing and target epoch, order values, retry epoch, optional route and prefix",
    "s1 owner, s2 source, t1 end of lease or hold", "ch_jobs", "A1, A2")
  val JobKey: Kind = kind("jobkey", List(Id("source"), revision, Text("profile")), "→ job", "", "one job per source, revision and profile", "A1, A2")
  /** What a claim's statement selects by: one row for each job that is Queued or Running, written and deleted with the
    * job's rows. `a1`: the source, the class (`bulk`, `fresh`, or the empty text of a job without one), since when it
    * waits (milliseconds, or the empty text), its window count (the empty text: none), its attempts, its indexing
    * epoch, the name of its owner and profile as a claim asks for them, and optionally its route, each as text.
    * `a2` only for an outstanding prefix: target epoch, prefix lease or cooldown deadline (ms, 0 if none),
    * grant's security epoch (empty for no grant), whether the main hold is database-transient. */
  // Fractional waits carry a `u` before the signed epoch microseconds; whole milliseconds keep their old spelling.
  val JobQ: Kind = kind("jobq", List(Id("job")), "none; present while the job is Queued or Running",
    "s1 owner, s2 profile, n1 state, n2 revision, t1 end of lease or hold (0: none), a1 source, class, waiting since, window count, attempts, indexing epoch, owner and profile, optional route, a2 pending prefix",
    "what ClaimOrder selects by", "A1, A2")
  val JobBy: Kind = kind("jobby", List(Text("owner"), Id("job")), "the job, as ch.job holds it: what statuses and Activity show of it",
    "s2 source, n1 state, n2 what its row costs a status page, a1 what it costs shown parked, its indexing epoch", "their joins", "A1, A2")
  val JobSrc: Kind = kind("jobsrc", List(Id("source"), Id("job")), "the job, as ch.job holds it: what a head switch and a purge find of a source's jobs", "n1 state",
    "their joins", "A1, A2")
  /** A run's accepted work at its coordinates. Put once and never changed (it is compared, not written, by a repeat);
    * deleted by `discardCheckpoints`. Its value is staged in `ch_values` under the stage that `s1` names. */
  val Ckpt: Kind = kind("ckpt", List(Id("job"), Id("run"), Text("stage"), window, Number("part", 10)), "input hash, output hash, the rows of its staged value",
    "s1 the stage of its value, s2 content hash", "ch_index_checkpoints", "A2")
  /** Which checkpoints a source's runs accepted for a content hash, for the reuse of `windowWork`: one row for each
    * checkpoint that has a content hash, put and deleted with it. The design's key ended at the run; a run can accept
    * the same content at two coordinates, and a discard removes one of them, so the key names the checkpoint. */
  val CkHash: Kind = kind("ckhash", List(Id("source"), Text("profile"), Text("content hash"), Text("stage"), Id("job"), Id("run"), window, Number("part", 10)),
    "the revision of the job, the output hash", "", "the reuse of a checkpoint", "A2")
  val CkRef: Kind = kind("ckref", List(Id("job"), Id("run"), Text("stage"), window, Number("part", 10)), "input hash; → ckpt of another run, with the output hash it held", "",
    "ch_index_checkpoint_refs", "A2")
  /** The ledger of a window's annotation calls and the window's kept parts, keyed as both other stores key them: by
    * job, run, retry epoch and window (the design's keys left the run out; its section 11, "From A0"). A rebuild gives a
    * job a new run without advancing its retry epoch, and the new run starts an empty ledger: its prefix is its own.
    * `partial` is one row for a window's chain marker and its partial answer, whose kept parts are staged in
    * `ch_values` under the stage that `s1` names (the empty text: no partial). */
  val Att: Kind = kind("att", List(Id("job"), Id("run"), Number("epoch", 19), window, Number("attempt", 10)), "the ledger's record of one authorization", "",
    "ch_annotation_attempts", "A2")
  val Partial: Kind = kind("partial", List(Id("job"), Id("run"), Number("epoch", 19), window), "the partial answer (its kept parts staged), the chain marker",
    "s1 the stage of its kept parts", "ch_annotation_partials, ch_annotation_active_chains", "A2")

  // Publication, generations and retirement (slice A3). The design's keys of `ch.batch` and `ch.lseg` are settled
  // here by what the statements of a read select by: both begin with the lineage and the kind of row, so that one
  // statement reads what a version of a lineage holds of one kind (`Generations.held`).
  /** A run's staged generation, which no reader selects: where its publication continues. Put by a publication's
    * start, rewritten by each recorded part, deleted by the switch; one that no run continues is marked abandoned
    * and deleted by its job's next start or by the maintenance, which is the deletion of a generation. */
  val SGen: Kind = kind("sgen", List(Id("job"), Id("run")),
    "generation, source, lineage, parent, horizon, phase, the step it resumes at, counts, for each kind of row the last point a recorded part added, the passages open at that step, the rewritten windows, abandoned, how often its pieces were invalidated",
    "s1 source", "ch_staged_generations", "A3")
  /** A recorded part of a publication, one row for each kind of row the part adds: the stage that holds them and
    * the range of points it adds, those above the last one that a recorded part of the run added (the design's 2.4,
    * Publication, point 3). A part of pieces names two stages: of the pieces and, in `s2`, of their vectors, until a
    * retirement takes the vectors' name away. */
  val Batch: Kind = kind("batch", List(Id("lineage"), Text("kind"), Id("origin"), Number("n", 10)),
    "the part's last step and the rows the server acknowledged under its stage", "s1 stage; s2 the stage of the pieces' vectors; a1 the range of points it adds: lo major, lo, hi major, hi (exclusive); a2 the origin",
    "the committed batches of PassageStorage", "A3")
  /** A generation: staged from the last part of its passages on (`s1` staged), with its counts and its cut, and
    * published by its switch (`s1` published), which a later switch replaces without changing the row. */
  val Gen: Kind = kind("gen", List(Id("source"), Id("generation")), "revision, profile, format, lineage, version, run, job, parent, counts, cut, retired; optional publishing and retiring tickets", "s1 state, s2 run",
    "ch_generations, ch_generation_lineage", "A3")
  /** A range of an origin's rows that the versions `since` to below `until` of a lineage hold, as PostgreSQL's
    * segments: written by a switch, and closed (`n2`) by the switch of the version that holds other rows there. */
  val LSeg: Kind = kind("lseg", List(Id("lineage"), Text("kind"), Number("since", 10), Number("lo major", 10), Number("lo", 19)), "none",
    "n1 since, n2 until (the largest number: open), s1 origin, a1 the range of points: lo major, lo, hi major, hi (exclusive)", "ch_lineage_segments", "A3")
  /** The versions of a lineage, each with the run that published it: which version is a lineage's latest, and whether
    * a run's accepted work is the published lineage's (the reuse of `windowWork`). Not in the design's table. */
  val LVer: Kind = kind("lver", List(Id("lineage"), Number("version", 10)), "the job of the run", "s1 run, s2 generation", "ch_generations by run and by lineage", "A3")
  // Search (slice A4b-1): what a published generation contributes to it, and the access path of a session scope. The
  // design declared `ch.pub`, `ch.ltag`, `ch.gtag` and `ch.gcount`; as built, the two that count are keyed by a
  // digest of the tag (a tag is any text, a key is bounded), `ch.gtag` is not kept (a generation's own tags were for
  // a generation without a version, and every generation of this store gets one at its switch), and two kinds are
  // new: the tags of what a source has published as a statement reads them, and the sources that carry a producer's
  // session id.
  /** The scope row of a search (the design's M9): one for each published source, under its owner, written by the
    * switch (also for a generation without pieces) with what a read asks of its whole corpus: the published
    * generation and its revision (a hit's view), its profile, whether it is in a current format and whether an
    * explicit rebuild retired it, what the revision's description costs a read, the published revision's filter
    * values (project, branch, the microsecond of its start), and the runs of pieces the generation holds: for each
    * the stage of the pieces, the stage of their vectors and the range of ordinals, as the lineage's segments valid
    * at its version cut the recorded parts. A purge hides it; the erasure queue deletes it. */
  val Pub: Kind = kind("pub", List(Text("owner"), Id("source")),
    "none",
    "s1 generation, s2 profile, n1 the microsecond of the published revision's start (the least number: none that a filter places), n2 revision, " +
      "a1 current format (0 or 1), retired (0 or 1), the cost of the revision's description, lineage, version, has a project (0 or 1), project, has a branch (0 or 1), branch; " +
      "a2 the runs of pieces: pieces' stage, vectors' stage, lo, hi (exclusive), four for each run",
    "what GenerationRows.piece and publishedInfo join for a search (M9); ch_revision_info of the published revision", "A4b-1")
  /** The tags of what a source has published, as the port defines a session's tags: the tags of the published
    * generation's pieces (its lineage's tag set) and the tags of the published revision's metadata, each once, as
    * they are stored, with the fold of each ([[chronicle.TextFold.fold]]) beside it for the tag catalog's match. Its
    * own kind, beside [[Pub]], so that a search without a tag filter reads no tag. Written by the switch with
    * [[Pub]]; a purge hides it; the erasure queue deletes it. */
  val PubTag: Kind = kind("pubtag", List(Text("owner"), Id("source")), "none",
    "n1 how many of the leading tags are the generation's own; a1 the tags, the generation's first and then the metadata's that are not among them; a2 the fold of each",
    "ch_lineage_tags of the published lineage and the tags of ch_revision_info of the published revision, as a statement reads them", "A4b-1")
  /** A lineage's count of pieces with a tag, of its latest version: put and changed by a switch, which folds the
    * staged generation's changes into it ([[GCount]]), and deleted when the count reaches 0; a replaced lineage's
    * rows go with its retirement. */
  val LTag: Kind = kind("ltag", List(Id("lineage"), Text("digest of the tag")), "none", "s1 the tag, n1 the count of pieces, above 0", "ch_lineage_tags", "A4b-1")
  /** A staged generation's change of its lineage's count of pieces with a tag: the pieces its recorded parts added
    * (not a repeat's copies) and, for a version, less the parent's pieces they replace. Put by the record of a part
    * of pieces; deleted by the switch that folds it, by discarded embedding parts and with a deleted staged
    * generation. */
  val GCount: Kind = kind("gcount", List(Id("generation"), Text("digest of the tag")), "none", "s1 the tag, n1 the change, never 0", "ch_lineage_tag_deltas", "A4b-1")
  /** The sources of an owner that carry a producer's session id (`SourceIdentity.producerSessionId`, the same in
    * every revision of a source): the access path of a session scope's `producerSessionIds`
    * (`docs/drafts/20261202-1955-chronicle-session-scoped-search.md`, 9), and of the archive index's lookup by that
    * id when slice A4b-2 builds it. Put with a source's first revision; a purge hides it; the erasure queue deletes it. */
  val Producer: Kind = kind("producer", List(Text("owner"), Text("digest of the producer's session id"), Id("source")), "none",
    "s1 the producer's session id, s2 the subagent id, n1 whether it has one (0 or 1)", "ch_revision_info.source->>'producerSessionId' of a source's head", "A4b-1")
  /** What is left to remove in bounded units: of a staged generation that was deleted (`staged`: the rows of its
    * recorded parts), and of a lineage that a root's switch replaced (`lineage`: the names of its vectors' stages). */
  val Retire: Kind = kind("retire", List(Id("source"), Text("what"), Id("generation or lineage")), "the lineage", "", "the three retirement queues, and the rows of an abandoned staged generation", "A3")

  // Rebuilds and collectors.
  val Reindex: Kind = kind("reindex", List(Text("owner"), Id("request")), "family, profile, selection hash, accepted total, invalidations, creation stamp, purged counts", "", "ch_reindex_requests", "A5")
  val ReindexLatest: Kind = kind("reindexlatest", List(Text("owner")), "creation stamp and request id", "", "latest ch_reindex_requests of each owner", "A5")
  val CohortMember: Kind = kind("cohortmember", List(Text("owner"), Id("request"), Id("source")), "revision, profile, target epoch, job, run, prior generation, completion and retirement witnesses", "", "ch_reindex_members", "A5")
  val CohortRun: Kind = kind("cohortrun", List(Text("owner"), Id("job"), Id("run")), "request and source of the member", "", "ch_reindex_members by run", "A5")
  val CohortSource: Kind = kind("cohortsource", List(Text("owner"), Id("source"), Text("profile digest"), Text("19 ASCII epoch digits"), Id("request")), "none (member identity in the key)", "", "ch_reindex_members by source and target", "A5")
  val PinRetirement: Kind = kind("pinretirement", List(Id("source"), Id("prior generation")), "publishing root and its ticket", "", "conditional pin retirement", "A5")
  val RetirementGuard: Kind = kind("retirementguard", List(Id("source")), "publishing root, ticket and claim, staging and obligation digests", "", "current retirement prepare by source", "A5")
  val RetirementTicket: Kind = kind("retirementticket", List(Id("source"), Id("ticket")), "prepare binding", "", "retirement cleanup by source and ticket", "A5")
  val Collector: Kind = kind("collector", List(Text("owner"), Text("collector id")), "the report, received at", "n1 sequence", "ch_collector_progress", "A4a")

  val Continue: Kind = kind("continue", List(Id("source"), Id("job"), Id("run")), "predecessor job and run", "", "ch_run_continuations", "A3-4")
  val SpaceChange: Kind = kind("spacechange", List(Number("sequence", 19)), "change profile, space, time and counts", "", "ch_embedding_space_changes", "A3-4")
  val PartPosition: Kind = kind("partposition", List(Fixed(List("parts"))), "last inspected checkpoint key", "", "embedding part retirement position", "A3")

  val PiecesPrep: Kind = kind("piecesprep", List(Id("session"), Id("candidate"), Number("attempt", 10)), "pieces preparation checkpoint and switch receipt", "", "pieces preparation journal", "H8b")
  val PiecesPrepOpen: Kind = kind("piecesprepopen", List(Id("session"), Id("candidate"), Text("seek"), Number("attempt", 10)), "checkpoint key (open count or unsettled replacement)", "", "pieces preparation journal seeks", "H8b")

  val HeldPieces: Kind = kind("heldpieces", List(Id("session")), "held proof checkpoint (no payload)", "s1 transition nonce", "earlier-space publication proof", "H8b")
  val HeldRestore: Kind = kind("heldrestore", List(Id("session")), "held restore checkpoint and eventual receipt (no payload)", "s1 transition nonce", "earlier-space restore preparation", "H8b")
  val HeldRestoreAnchor: Kind = kind("heldrestoreanchor", List(Id("session"), Number("life epoch", 19), Text("version commitment")),
    "exact stage token", "", "earlier-space restore replacement anchor", "H8b")

  /** Every kind of Chronicle's own, in the order of the design's table. */
  val All: Vector[Kind] = Vector(FileRoot, FileObject, FileSpan, FileObserved, FileOrphan, FileOwned) ++
    Vector(UploadFileProof) ++
    Vector(User, Login, Session, SessionBy, Token, TokenHash, Group, Member, MemberOf, Invite, InviteByGroup, InviteByUser, Mutation, Epoch, Target, Profile, Space, Source, Src, Tombstone, PurgeQ,
    SrcBy, Receipt, Rev, Seg, RawSpan, Upload, UploadBy, UploadSrc, Intent, Part, Job, JobKey, JobQ, JobBy, JobSrc, Ckpt, CkHash, CkRef, Att, Partial, SGen, Batch, Gen, LSeg, LVer, Pub,
    PubTag, LTag, GCount, Producer, Retire, Reindex, ReindexLatest, CohortMember, CohortRun, CohortSource, PinRetirement, RetirementGuard, RetirementTicket, Collector, Layout, AccountFence) ++
    Vector(UploadPurge)
    ++ Vector(Continue, SpaceChange)
    ++ Vector(PartPosition)
    ++ Vector(PiecesPrep, PiecesPrepOpen, HeldPieces, HeldRestore, HeldRestoreAnchor)

  val AccountFenceKey: String = AccountFence.key("account")
  val LayoutKey: String = Layout.key("chronicle")
  val SecurityKey: String = Epoch.key("security")
  val IndexingKey: String = Epoch.key("indexing")
  /** The layout of these kinds and of [[ChronicleTables]] that this code reads and writes. A start lays an empty store
    * out in it and refuses a store of any other number (`ClickHouseStorage.start`). Until a configuration can select
    * this store (the design's slice A7) no store of an earlier number has to be carried on: a slice that changes what
    * an existing kind or table holds raises the number, and this code then refuses what it wrote before.
    *
    * 3: a revision's row holds its extent in typed columns (`ch.rev`: `s2`, how many of its epoch's segments it holds),
    * which a page of a session reads in place of the row. A store of layout 2 has revisions without it: no upgrade is
    * built, and a start refuses such a store as it refuses any other layout.
    *
    * 4: the rows of a job and of its work (slice A2). A job keeps its retry epoch, whether it has rows of kept partial
    * answers, and claim-order values that can be absent; `ch.jobq` and `ch.jobby` hold what a claim's statement and a
    * status page select by; `ch.att` and `ch.partial` are keyed by the run (and `ch.partial` by the retry epoch),
    * `ch.ckhash` by the checkpoint. A store of layout 3 has jobs without these: refused as any other layout.
    *
    * 5: publications (slice A3). A source's row names its published generation with that generation's revision,
    * lineage and version; the kinds of a publication are keyed as they are declared above (`ch.batch`, `ch.lseg` and
    * `ch.retire` otherwise than layout 4 declared them, which wrote none of them), `ch.lver` is new, and the staged
    * tables of passages, spans and pieces have the columns that a read selects by. A store of layout 4 holds users,
    * sources, revisions, jobs and accepted work, all of which this code would read as they are, no generation, and
    * the three staged tables without those columns, which a start does not change (its statements leave an existing
    * table as it is): a publication's first part would fail there. No upgrade is built, since nothing deployed is of
    * layout 4, and a start refuses such a store as it refuses any other layout.
    *
    * Still 5, since no store of layout 5 was ever written outside this slice's own suites (the slice was not merged
    * when its review asked for it): a staged generation's row (`ch.sgen`) holds, beside where its publication
    * continues, `invalidations`, the revision of its pieces' staging, which every invalidation by discarded
    * embedding parts advances. A unit of a publication writes only while that row, whole, is the row its call
    * holds ([[StoredStaging]]).
    *
    * 6: search (slice A4b-1). A publication's switch writes the scope row and the tags of what it publishes
    * (`ch.pub`, `ch.pubtag`) and folds the staged generation's tag counts into its lineage's (`ch.gcount`,
    * `ch.ltag`, keyed by a digest of the tag); an ingest writes the source's row under its producer's session id
    * (`ch.producer`); and `words` of `ch_pieces` holds a piece's words under the rule `words`
    * ([[chronicle.SearchWords]]), joined by single spaces, where layout 5 wrote the fold of its whole text. A store
    * of layout 5 has published generations without these rows, sources without the access path and pieces under
    * the other column: a search would answer of none of them. No upgrade is built, since nothing deployed is of
    * layout 5, and a start refuses such a store as it refuses any other layout.
    *
    * 7: purge removes both live head rows and keeps a separate irreversible tombstone and a bounded erasure queue.
    * A layout 6 reader would show jobs and search results awaiting erasure, so it may not open this layout.
    *
    * The release ([[DarkLayout]] + 1): the first layout a public build serves, raised with the transfer search dispatch's
    * persisted format. No archive of a dark build is started or resumed by it: no upgrade is built. */
  /** The layout of the dark builds before the release (declared first: the layout is computed from it). */
  private[clickhouse] val DarkLayout = 7
  val LayoutVersion = DarkLayout + 1
}

/** Chronicle's staged tables (the design's section 2.3): bulk rows that a row of `control` names by its stage. Each has
  * the engine's four columns, `namespace, source, stage, ordinal`, and is ordered by them; `namespace` is the owner
  * where a reader's scope is made of owners, so that one owner's rows lie together. A staged row never changes, and an
  * ordinal can be staged more than once: which staged row counts is recorded in `control`, as the stages and the ranges
  * of ordinals that a revision or a generation holds.
  *
  * A number travels as its digits in a text column and is read through `toUInt64` in the adapter's statement: the
  * engine's staged tables have no numeric column. The tables of a revision's content are staged by an ingest (slice
  * A1); the others are declared here so that a start creates them and their order is settled with the kinds'.
  *
  * Each table declares which control rows name its stages for the engine's collection. A stage is not
  * garbage while a retained version of any naming row still holds it. */
object ChronicleTables {
  import StagedColumn.{SearchableText, Text, Vector as Embedding}
  import ChronicleKinds.{Batch, Ckpt, Part, Partial, Pub, Seg, SrcBy}
  private val segmentNames = List(StageNames.a1(Seg.name), StageNames.a1(Part.name))
  private val batchNames = List(StageNames.s1(Batch.name))
  private val publishedNames = List(StageNames.a2(Pub.name))
  /** A revision's messages. Ordinal: the position in the revision. `value` the stored message, as compact JSON; `fold`
    * the port's fold of its text; `cost` what its row `{"value"}` charges a read (`ReadBudget.bytes`), in digits; `size`
    * the UTF-8 bytes of `value`, in digits, by which a read bounds what one statement fetches. Stages named by `a1` of
    * `ch.seg`, of the segments that a `ch.rev` holds. */
  val Messages: StagedTable = StagedTable("ch_messages", List(Text("message_id"), Text("value"), Text("fold"), Text("cost"), Text("size")), segmentNames)
  /** Raw UTF-8 bytes in scalar-aligned rows. Ordinal: the number of the row in its stage, in file and byte order.
    * `file` is the file's index; `byte_offset` is the byte position of `content` in it. Stages are named by `a1`
    * of `ch.seg`; `ch.rawspan` locates bytes without scanning a stage. */
  val Raw: StagedTable = StagedTable("ch_raw", List(Text("file"), Text("byte_offset"), Text("content")), segmentNames)
  /** The keys of a raw record that a message's parent may name. Ordinal: the number of the record among the revision's
    * records. `keys` the SHA-256 of each of its keys (its `id` and its `uuid`), in hexadecimal, separated by a space; a
    * record without a key has no row. Stages named by `a1` of `ch.seg`. */
  val Records: StagedTable = StagedTable("ch_records", List(Text("keys")), segmentNames)
  /** The fragments of the fold of a message's text and of a revision's metadata values, which the archive's literal
    * search reads (`ArchiveProjection.fragments`). Ordinal: the number of the fragment in its stage. Stages named by
    * `a1` of `ch.seg` (the fragments of a segment's messages) and by `s1` of `ch.srcby` (those of the head's metadata
    * values, a stage of their own for each head). */
  val Fragments: StagedTable = StagedTable("ch_fragments", List(Text("value")), segmentNames :+ StageNames.s1(SrcBy.name))
  /** The tables a segment of an epoch stages rows of, in the order of the stages in `a1` of its `ch.seg` row. */
  val SegmentTables: List[StagedTable] = List(Messages, Raw, Records, Fragments)
  /** The closed passages of a publication. Ordinal: the passage's ordinal. `passage_id` its id, by which the spans of
    * a passage are asked for; `value` its `PassageInfo`, as compact JSON. A passage's row while it is open is not
    * staged: no read reads a staged generation, and the finishing step closes the last one. Stages named by `s1` of
    * the `ch.batch` rows of the kind `passage`. */
  val Passages: StagedTable = StagedTable("ch_passages", List(Text("passage_id"), Text("value")), batchNames)
  /** The final source spans of a publication's passages. Ordinal: the number of the row in its stage. `passage_id`
    * the passage's id, `passage` its ordinal and `span` the span's ordinal in its passage, both in digits; `value`
    * the span (`PassageSourceSpan`), as compact JSON. Named by `s1` of the `ch.batch` rows of the kind `span`. */
  val Spans: StagedTable = StagedTable("ch_spans", List(Text("passage_id"), Text("passage"), Text("span"), Text("value")), batchNames)
  /** The Context spans of a publication. Ordinal: the span's ordinal. Named by `s1` of the `ch.batch` rows of the
    * kind `context`. */
  val Context: StagedTable = StagedTable("ch_context", List(Text("value")), batchNames)
  /** The pieces a search answers with. Ordinal: the piece's ordinal. `value` the chunk, as compact JSON; `words` the
    * words of its document under the lexical rule `words` ([[chronicle.SearchWords]]: its text, summary and tags; a
    * word a longest run of letters and digits of the port's fold), joined by single spaces, under the text index:
    * the index's tokenizer splits at ASCII characters that are no letter or digit, of which a word holds none, and
    * its preprocessor lowers ASCII letters, of which a folded word holds no capital, so the index's tokens are the
    * rule's words; `cost` what its row `{"value"}` charges a read (`ReadBudget.bytes`), in digits; `link` the
    * ordinal of its passage and the position of its source's message, in digits, separated by a space. Named by
    * `s1` of the `ch.batch` rows of the kind `piece`. */
  val Pieces: StagedTable = StagedTable("ch_pieces", List(Text("value"), SearchableText("words"), Text("cost"), Text("link")), batchNames ++ publishedNames)
  /** Accepted checkpoint values and kept partial answers, as text. Ordinal: the number of the row in its stage, a
    * value's text cut into rows of at most `Work.ValueRowChars` characters. Stages named by `s1` of `ch.ckpt` and by
    * `s1` of `ch.partial` (`StageNames.s1` of both). */
  val Values: StagedTable = StagedTable("ch_values", List(Text("value")), List(StageNames.s1(Ckpt.name), StageNames.s1(Partial.name)))
  /** The vectors of the pieces of an embedding space of `dimension` dimensions, in the stage of their pieces. Ordinal:
    * the piece's ordinal. No vector index: the semantic search is an exact scan of one owner's vectors. Named by `s2`
    * of the `ch.batch` rows of the kind `piece`. */
  def vectors(dimension: Int): StagedTable = StagedTable(s"ch_vectors_$dimension", List(Embedding("embedding", dimension)), StageNames.s2(Batch.name) :: publishedNames)

  /** The tables whose names do not depend on a declaration. */
  val Fixed: List[StagedTable] = List(Messages, Raw, Records, Fragments, Passages, Spans, Context, Pieces, Values)
  /** Every table of a store whose embedding spaces have these dimensions. */
  def all(dimensions: Seq[Int]): List[StagedTable] = Fixed ++ dimensions.distinct.sorted.map(vectors)
}
