package chronicle

import chronicle.api.ContentView
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Recognition in a joined read, AFTER the store has checked present-day reader access and consent.
  * The proof's historical preference and deployment fences belong to installation, not serving. */
private[chronicle] object ManifestPublicationAuthority {
  final case class Installed(view: ContentView,count: Int)
  final case class Live(source: HeldPiecesProof.Source,profile: IndexProfile,form: ManifestVectorForm,count: Int)

  /** Only publication facts cross the receipt boundary. Head metadata still belongs to the raw-head door. */
  def identities(facts: ManifestArchiveInterfaces.Facts): Set[(String,String,Option[String])] = {
    val words=facts.words.iterator.filter(_.corpus==ValueCorpus.Publications).map(w=>(w.source,w.version,w.publication))
    val cut=facts.candidates.iterator.map(_.ref).map(r=>(r.source,r.version,r.publication))
    (words++cut).toSet
  }

  def restored(live: Live,life: Incarnation,head: ManifestHead,journal: HeldRestoreJournal.Reader,index: RetrievalReads): Installed = {
    def requireFact(ok: Boolean): Unit = if(!ok) ManifestSearch.mismatch()
    val row=journal.current.getOrElse(ManifestSearch.mismatch()); val r=row.receipt.getOrElse(ManifestSearch.mismatch())
    val token=row.stage.getOrElse(ManifestSearch.mismatch()).stage
    val binding=row.seal.binding; val source=live.source; val spec=row.effective.target
    requireFact(row.phase==HeldRestoreJournal.Phase.Sealed && row.cursor.session==source.session && row.cursor.attempt==row.seal.attempt &&
      row.receipt.contains(row.installed(life,head)) && row.verification.exists(_.sealedVersion) &&
      row.seal.request.target.replaces.isEmpty && row.effective==row.seal.request.copy(target=row.seal.request.target.copy(replaces=spec.replaces)) &&
      row.pairs==row.seal.pairs && row.description.contains(spec.description) && row.effective.checkpoint==row.cursor.attempt.toString &&
      binding.source==source && binding.profile==live.profile && binding.form==live.form && binding.count==live.count && binding.rule==LexicalRule.id &&
      life.live && token.incarnation==life && token.source==source.session.toString && token.namespace==SessionProjection.piecesNamespace &&
      head.pin.version==token.version && spec.source==token.source && spec.incarnation==life && spec.version==token.version &&
      spec.mode==ManifestMode.Vectors(SearchUnits.profile(live.profile),live.form) && spec.rule==binding.rule &&
      spec.owners==Set(source.owner) && spec.admissionOwner.contains(source.owner) && spec.chunkCount==live.count &&
      row.appended==StageProgress(live.count,row.seal.request.held.contentDigest) && spec.contentDigest==row.appended.digest &&
      journal.anchor(life,token.version).contains(token))
    val status=index.stageStatus(r.token.stage)
    requireFact(status==StageStatus(row.appended,row.verification,Some(head.pin)))
    Installed(ContentView(source.revision,Some(source.generation)),live.count)
  }
}
