package manure

import izumi.functional.bio.{Error2,F}
import manure.{api => wire}

private[manure] type RequestFailure = ArtifactFailure | SearchFailure
private[manure] final case class UploadChunk(file: String,offset: Long,bytes: Array[Byte],hash: String)

private[manure] trait ManagementRequests[F[+_,+_]]:
  def dispatch(r: RequestHead[F],caller: Option[RequestCaller],command: wire.Command): F[RequestFailure,wire.Result]
  def legacyLogin(r: RequestHead[F]): F[DomainError,Nothing]
  def formLogout(r: RequestHead[F],caller: Option[RequestCaller],form: F[DomainError,Unit]): F[ArtifactFailure | AccountProblem,Unit]
  def chunk(r: RequestHead[F],caller: Option[RequestCaller],id: String,body: F[DomainError,UploadChunk]): F[ArtifactFailure,wire.ChunkReceipt]
  def download(caller: Option[RequestCaller],id: String): F[ArtifactFailure,Artifact]

private[manure] object ManagementRequests:
  final class Impl[F[+_,+_]: Error2](access: RequestAccess[F],accounts: AccountService[F],artifacts: ArtifactService[F],
    catalogue: Catalogue[F],search: SearchService[F],config: Config) extends ManagementRequests[F]:
    private val limits = config.limits
    private val maxExpirySeconds = 31536000
    private def required(caller: Option[RequestCaller]): F[DomainError,RequestCaller] = F.fromOption(DomainError("unauthorized"))(caller)
    private def admitted(r: RequestHead[F],caller: Option[RequestCaller]): F[DomainError,RequestCaller] =
      required(caller).flatMap(c => access.mutation(r,c).as(c))
    private def logout(c: RequestCaller): F[ArtifactFailure | AccountProblem,Unit] =
      if c.secret.cookie then accounts.logout(c.secret.value) else artifacts.logout(c.identity)
    def legacyLogin(r: RequestHead[F]): F[DomainError,Nothing] =
      r.checkOrigin(r.origin.value,optional = false) *> F.fail(DomainError("bad-envelope"))
    def formLogout(r: RequestHead[F],caller: Option[RequestCaller],form: F[DomainError,Unit]): F[ArtifactFailure | AccountProblem,Unit] =
      admitted(r,caller).flatMap(c => form *> logout(c))
    def chunk(r: RequestHead[F],caller: Option[RequestCaller],id: String,body: F[DomainError,UploadChunk]): F[ArtifactFailure,wire.ChunkReceipt] =
      // A raw PUT checks the origin even without a credential, before decoding the range or reading the bytes.
      caller match
        case None => r.checkOrigin(r.origin.value,optional = true) *> F.fail(DomainError("unauthorized"))
        case Some(c) =>
          for
            _ <- access.mutation(r,c)
            chunk <- body
            received <- artifacts.putChunk(c.identity,id,chunk.file,chunk.offset,chunk.bytes,chunk.hash)
          yield wire.ChunkReceipt(chunk.file,chunk.offset,chunk.bytes.length,received)
    def download(caller: Option[RequestCaller],id: String): F[ArtifactFailure,Artifact] = caller match
      case Some(c) => artifacts.downloadable(c.identity,id)
      case None => artifacts.contentInfo(id,None,None,None)

    /** Authentication admitted only the body. Recheck even for public commands when a credential was presented. */
    def dispatch(r: RequestHead[F],caller: Option[RequestCaller],command: wire.Command): F[RequestFailure,wire.Result] =
      F.traverse_(caller)(access.recheck).flatMap(_ => execute(r,caller,command))

    private def execute(r: RequestHead[F],caller: Option[RequestCaller],command: wire.Command): F[RequestFailure,wire.Result] =
      def read(use: Identity => F[RequestFailure,wire.Result]): F[RequestFailure,wire.Result] = required(caller).flatMap(c => use(c.identity))
      def mutate(use: Identity => F[ArtifactFailure,wire.Result]): F[ArtifactFailure,wire.Result] = admitted(r,caller).flatMap(c => use(c.identity))
      def url(id: String): String = config.contentUrl(id,r.origin)
      def summary(a: Artifact): wire.Artifact = CurrentWire.artifact(a,url(a.id))
      command match
        case _: wire.Command.Version => F.pure(wire.Result.Version(wire.VersionInfo(CurrentWire.version,List(CurrentWire.version))))
        case _: wire.Command.GetCapabilities =>
          F.pure(wire.Result.CapabilityInfo(wire.Capabilities(if config.contentMode == "path" then wire.ContentMode.Path else wire.ContentMode.Subdomain,
            search.modes,true,limits.chunkBytes,limits.maxListLimit,limits.maxRequestBodyBytes,
            limits.maxFileBytes,limits.maxArtifactBytes,limits.maxFilesPerArtifact,maxExpirySeconds,CataloguePolicy.Id)))
        case _: wire.Command.Whoami => read(i => F.pure(wire.Result.Identity(CurrentWire.principal(i))))
        case _: wire.Command.Login => legacyLogin(r)
        case _: wire.Command.Logout => admitted(r,caller).flatMap(logout).as(wire.Result.Ok())
        case wire.Command.ListArtifacts(q) => read(i => catalogue.list(i,q).map { (items,next) =>
          wire.Result.Catalogue(wire.CataloguePage(items.map(summary).toList,next))
        })
        case wire.Command.InitUpload(name,kind,visibility,expiry,files,tags,hostname,projectPath) => mutate { i =>
          artifacts.init(i,InitUpload(name,CurrentWire.kind(kind),CurrentWire.visibility(visibility),CurrentWire.manifest(files),expiry.map(_.toLong),tags.toVector,hostname,projectPath))
            .map(a => wire.Result.UploadInitialized(a.artifact.id,limits.chunkBytes,url(a.artifact.id),a.externalPassword))
        }
        case wire.Command.GetArtifact(id) => read(i => artifacts.info(i,id).map(a => wire.Result.ArtifactInfo(summary(a))))
        case wire.Command.GetManifest(id) =>
          val visible = caller match
            case Some(c) => artifacts.info(c.identity,id)
            case None => artifacts.contentInfo(id,None,None,None)
          visible.map(a => wire.Result.ArtifactManifest(CurrentWire.manifest(a)))
        case wire.Command.GetUploadStatus(id) => read(i => artifacts.status(i,id).map { p =>
          wire.Result.UploadProgress(wire.UploadStatus(id,CurrentWire.state(p.state),limits.chunkBytes,p.files.map(f =>
            wire.FileProgress(f.path,f.size,f.receivedBytes,f.ranges.map((s,e) => wire.ByteRange(s,e)).toList)).toList))
        })
        case wire.Command.PatchArtifact(id,patch) => mutate { i =>
          val expiry = patch.expiry match
            case _: wire.ExpiryChange.Keep => TtlPatch.Unchanged
            case _: wire.ExpiryChange.Clear => TtlPatch.Never
            case wire.ExpiryChange.Set(seconds) => TtlPatch.After(seconds.toLong)
          artifacts.patch(i,id,ArtifactPatch(patch.name,patch.visibility.map(CurrentWire.visibility),expiry))
            .map(a => wire.Result.ArtifactPatched(summary(a.artifact),a.externalPassword))
        }
        case wire.Command.DeleteArtifact(id) => mutate(i => artifacts.delete(i,id).as(wire.Result.Ok()))
        case wire.Command.GetExternalPassword(id) => mutate(i => artifacts.externalPassword(i,id).map(wire.Result.ExternalPasswordRetrieved.apply))
        case wire.Command.RotateExternalPassword(id) => mutate(i => artifacts.rotate(i,id).map(wire.Result.PasswordRotated.apply))
        case wire.Command.FinishUpload(id) => mutate(i => artifacts.finish(i,id).map(a => wire.Result.UploadFinished(id,CurrentWire.state(a.state),url(id))))
        case wire.Command.CreateGrant(id) => mutate(i => artifacts.createGrant(i,id).map(g => wire.Result.GrantCreated(g,limits.oneTimeGrantTtl.toInt)))
        case wire.Command.Search(q) => read(i => search.query(i,q,r.origin).map(wire.Result.SearchResults.apply))
        case wire.Command.GetValues(id) => read(i => artifacts.values(i,id).map(v => wire.Result.ValuesInfo(CurrentWire.values(v))))
        case wire.Command.PutValues(id,change) => mutate(i => artifacts.putValues(i,id,CurrentWire.change(change)).map(v => wire.Result.ValuesInfo(CurrentWire.values(v))))
        case wire.Command.SetEditable(id,editable) => mutate(i => artifacts.setEditable(i,id,editable).map(v => wire.Result.ValuesInfo(CurrentWire.values(v))))
        case wire.Command.ListEdits(id,before,limit) => read(i => artifacts.edits(i,id,before,limit).map { (page,next) =>
          wire.Result.EditHistory(wire.EditPage(page.map(CurrentWire.edit).toList,next))
        })
