package ponygirls.retrieval

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The hand-written in-memory ledger of adopted manifests: the whole of [[ManifestLedger]] over immutable rows, one
  * unit of work at a time; a unit that fails leaves the rows untouched. It refuses what the PostgreSQL ledger refuses.
  * Tests and local experiments only: nothing survives the process.
  *
  * `rows`: what the ledgers store. Ledgers over the same rows and namespace see the same adoptions, as two processes
  * on one database do. They are rows of their own, not those of [[MemoryRetrieval]]: a unit of work of this ledger is
  * atomic by itself and with no unit of an in-memory index.
  *
  * Where it differs from PostgreSQL: units of work run one at a time, so none waits for another's adoption and none
  * fails by the store itself; a manifest is kept as the object it was given, where PostgreSQL keeps its document and
  * reads it again; and every time is kept, where PostgreSQL refuses an adoption at a time its table does not hold. */
final class MemoryManifestLedger(val namespace: String,rows: MemoryManifestLedger.Rows) {
  RetrievalChecks.text(namespace,128)

  /** Runs `work` as one unit of work: alone, on the adoptions as the units before it left them; they change only when
    * it returns. A unit inside another unit of the same rows is refused. */
  def unit[A](work: ManifestLedger => A): A = rows.exclusive(namespace) { before =>
    val view=new View(before)
    val result=work(view)
    (view.adoptions,result)
  }

  /** `adoptions`: those of the namespace, the last one first. */
  private final class View(var adoptions: List[AdoptedManifest]) extends ManifestLedger {
    def current: Option[AdoptedManifest] = adoptions.headOption
    def adopt(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): AdoptedManifest = {
      manifest.validate()
      // A text that UTF-8 cannot encode (an unpaired surrogate) has no document a store of text keeps as given.
      RetrievalChecks(UTF_8.newEncoder().canEncode(manifest.json.noSpaces),"model-identity","a text of the manifest cannot be encoded")
      adoptions.headOption.filter(_.manifest.id==manifest.id).getOrElse {
        val adopted=AdoptedManifest(manifest,source,at.truncatedTo(ChronoUnit.MICROS))
        adoptions=adopted::adoptions
        adopted
      }
    }
    def history(limit: Int): List[AdoptedManifest] = {
      RetrievalChecks(limit>=1 && limit<=ManifestLedger.MaxHistory,"invalid","invalid manifest history limit")
      adoptions.take(limit)
    }
  }
}
object MemoryManifestLedger {
  /** What ledgers store: the adoptions of every namespace, changed by one unit of work at a time. */
  final class Rows {
    private var namespaces=Map.empty[String,List[AdoptedManifest]]
    private var open=false
    private[MemoryManifestLedger] def exclusive[A](namespace: String)(work: List[AdoptedManifest] => (List[AdoptedManifest],A)): A = synchronized {
      if(open) throw new IllegalStateException("memory manifest ledger invariant: a unit of work inside another")
      open=true
      try {
        val (after,result)=work(namespaces.getOrElse(namespace,Nil))
        namespaces=namespaces.updated(namespace,after)
        result
      } finally open=false
    }
  }
}
