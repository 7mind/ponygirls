package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.plugins.{ArchiveModule,BrowserModule}
import distage.{Injector,Module,ModuleDef,Tag}
import izumi.functional.bio.Error2
import ponygirls.runtime.{CheckedIO,CheckedIOError}

/** Fixtures with already-open ports (including instrumented JDBC connections and registry leases). The two
  * production modules below only wire values: resources belong to the enclosing fixture, not this graph. */
private[chronicle] object TestApplication {
  private def wired[A: Tag](module: Module): A = Injector().produceGet[A](module ++ new ModuleDef {
    make[Error2[CheckedIO]].from[CheckedIOError]
  }).use(identity)

  def apply(archive: SessionReads,raw: RawStore,search: SearchIndex,embedder: Embedder,auth: Auth,epochs: AccessEpochs,
      collectors: CollectorProgress[CheckedIO],index: ArchiveIndex,activity: ActivityIndex,hints: ExpressionHintIndex,usage: ModelUsageView): Application =
    wired[Application](ArchiveModule ++ new ModuleDef {
      make[SessionReads].fromValue(archive)
      make[RawStore].fromValue(raw)
      make[SearchIndex].fromValue(search)
      make[Embedder].fromValue(embedder)
      make[Auth].fromValue(auth)
      make[AccessEpochs].fromValue(epochs)
      make[CollectorProgress[CheckedIO]].fromValue(collectors)
      make[ArchiveIndex].fromValue(index)
      make[ActivityIndex].fromValue(activity)
      make[ExpressionHintIndex].fromValue(hints)
      make[ModelUsageView].fromValue(usage)
    })

  def browser(app: Application,runs: McpTestRuns,wire: McpTestWire): BrowserRpc = wired[BrowserRpc](BrowserModule ++ new ModuleDef {
    make[ArchiveApplication[CheckedIO]].fromValue(app.service)
    make[McpTestRuns].fromValue(runs)
    make[McpTestWire].fromValue(wire)
  })

  def current(i: Identity): ReadAccess[CheckedIO] = ArchiveIO.access(IO.pure(i),ReadBudget.unrestricted)

  def embed[A](plan: ArchivePage[A],query: (String,String) => IO[List[Double]]): IO[List[ArchiveVector]] =
    plan.embed[CheckedIO]((reader,text) => ArchiveIO.operand(query(reader,text)))(using new CheckedIOError).rethrow
}
