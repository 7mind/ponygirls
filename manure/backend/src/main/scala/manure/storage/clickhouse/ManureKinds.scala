package manure.storage.clickhouse

/** The kinds of Manure's rows in the engine's `control` table (`docs/drafts/20261202-0009-manure-clickhouse-design.md`,
  * 3.2). Each is one logical table and begins with `manure.`; the account adapter's kinds begin with `account.` and
  * the retrieval adapter's with `retrieval.`.
  *
  * Every kind of the store has its name here from the first build that lays a store out. This build reads and writes
  * the rows of three of them, whose keys are below and whose bodies are [[ManureRows]]'s:
  *
  *  - `manure.layout`, key `version`: the number of the layout.
  *  - `manure.store`, key `identity`: the number the store has for itself. Key `start`: the mark of a start.
  *  - `manure.root`, key `binding`: the binding of the payload root. Key `receipt`: the receipt of a root-identity
  *    migration. Key `destination`: the record an offline import left.
  *
  * Of `manure.artifact` this build asks one thing, whether a row exists; and of `manure.listed` one, whether a row
  * records a name as its creator, at the place the design's 3.2 gives the creator ([[CreatorCheck]]). It writes
  * neither. The keys and the bodies of those kinds and of the ones after them come with the storage of the
  * artifacts (slice S2-M2b).
  */
private[manure] object ManureKinds:
  /** What every kind of Manure's own begins with, and no kind of another adapter. */
  val Prefix = "manure."
  val Layout = "manure.layout"
  val Store = "manure.store"
  val Root = "manure.root"
  val Artifact = "manure.artifact"
  val Manifest = "manure.manifest"
  val Listed = "manure.listed"
  val Password = "manure.password"
  val Receipt = "manure.receipt"
  val Onetime = "manure.onetime"
  val Content = "manure.content"
  val OnetimeOf = "manure.onetime-of"
  val ContentOf = "manure.content-of"
  val OnetimeBy = "manure.onetime-by"
  val ContentBy = "manure.content-by"
  val SearchVersion = "manure.search-version"
  /** Every kind of Manure's own. */
  val All: Vector[String] = Vector(Layout,Store,Root,Artifact,Manifest,Listed,Password,Receipt,Onetime,Content,OnetimeOf,ContentOf,
    OnetimeBy,ContentBy,SearchVersion)

  val LayoutKey = "version"
  val IdentityKey = "identity"
  val StartKey = "start"
  val BindingKey = "binding"
  val ReceiptKey = "receipt"
  val DestinationKey = "destination"
  /** The layout this build reads and writes: these kinds, and the rows of [[ManureRows]]. A store whose layout row
    * holds anything else is not this build's to use: a later build's number, or the word of a store that a store
    * migration is filling (the design's section 8). */
  val LayoutVersion = 1
