package manure

import izumi.functional.bio.{Error2,F}
import manure.{api => wire}
import ponygirls.auth.ClientBucket

private[manure] trait ContentInput[F[+_,+_]] extends RequestHead[F]:
  def id: String
  def contentOrigin: String
  def grant: F[DomainError,Option[String]]
  def password: F[DomainError,Option[String]]
  def continuation: F[DomainError,String]
  /** The dashboard's address that opens this navigation's page; none when it would pass its bound. */
  def openAddress: F[DomainError,Option[String]]

private[manure] final class Granted(val value: String,val expiry: Double)
private[manure] enum ContentAnswer:
  case Result(value: wire.Result)
  case SetGrant(grant: Granted)
  case ClearGrant

/** What a document navigation found before routing. Only the request's first authorisation can lead to the
  * unlock page or a session exchange. After Refused every authorisation is a later unit (Q379, Q383). */
private[manure] enum First:
  case Here, Locked, Refused
  case Authorised(artifact: Artifact)

private[manure] enum Navigation:
  case Serve(first: First)
  case Continue(location: String)
  case Redirect(location: String,grant: Granted,session: RequestSecret)
  case Dashboard(location: String)

private[manure] enum ContentEntry:
  case Unlock, UnlockAsset, Redirect
  case Directory(artifact: Artifact)
  case File(artifact: Artifact,path: String)

private[manure] trait ContentRequests[F[+_,+_]]:
  def command(r: ContentInput[F],command: wire.ContentCommand): F[ArtifactFailure,ContentAnswer]
  def navigate(r: ContentInput[F],document: Boolean): F[ArtifactFailure | AccountProblem,Navigation]
  def entry(r: ContentInput[F],first: First,path: String,trailing: Boolean): F[ArtifactFailure,ContentEntry]
  def viewer(r: ContentInput[F],first: First): F[ArtifactFailure,Artifact]
  def file(r: ContentInput[F],authorised: Artifact): F[ArtifactFailure,Artifact]
  def authorise(r: ContentInput[F]): F[ArtifactFailure,Artifact]
  def continued(r: ContentInput[F]): F[ArtifactFailure,Boolean]
  def passwordPage(id: String): F[ArtifactFailure,Unit]

private[manure] object ContentRequests:
  final class Impl[F[+_,+_]: Error2](access: RequestAccess[F],windows: RequestWindows[F],artifacts: ArtifactService[F],config: Config)
    extends ContentRequests[F]:
    /** Edits from content pages, per artifact, client (§5.8) and minute. A manager's edits count against the
      * manager's mutations instead. */
    private val contentEditsPerMinute = 60
    private def limited(r: ContentInput[F],operation: String,limit: Int): F[DomainError,Unit] =
      r.checkOrigin(r.contentOrigin,optional = false).flatMap(_ => windows.take(operation + ":" + r.id + ":" + ClientBucket.of(r.client),limit))
    private def setGrant(value: String,expiry: Double): ContentAnswer = ContentAnswer.SetGrant(new Granted(value,expiry))
    def command(r: ContentInput[F],command: wire.ContentCommand): F[ArtifactFailure,ContentAnswer] = command match
      case wire.ContentCommand.Unlock(password) =>
        limited(r,"unlock",config.unlockRatePerMinute) *> artifacts.unlock(r.id,password).map(setGrant)
      case wire.ContentCommand.RedeemGrant(value) =>
        r.checkOrigin(r.origin.value,optional = false) *> artifacts.redeem(r.id,value).map(setGrant)
      case _: wire.ContentCommand.Logout =>
        for
          grant <- r.grant
          _ <- r.checkOrigin(r.contentOrigin,optional = false)
          _ <- F.traverse_(grant)(artifacts.logoutContent)
        yield ContentAnswer.ClearGrant
      case _: wire.ContentCommand.GetManifest =>
        authorise(r).map(a => ContentAnswer.Result(wire.Result.ArtifactManifest(CurrentWire.manifest(a))))
      case _: wire.ContentCommand.GetValues =>
        for
          grant <- r.grant
          password <- r.password
          values <- artifacts.contentValues(r.id,grant,password)
        yield ContentAnswer.Result(wire.Result.ValuesInfo(CurrentWire.values(values)))
      case wire.ContentCommand.PutValues(change) =>
        for
          grant <- r.grant
          password <- r.password
          _ <- limited(r,"edit",contentEditsPerMinute)
          values <- artifacts.putContentValues(r.id,grant,password,CurrentWire.change(change))
        yield ContentAnswer.Result(wire.Result.ValuesInfo(CurrentWire.values(values)))

    private def byGrant(r: ContentInput[F]): F[ArtifactFailure,Artifact] = r.grant.flatMap(artifacts.contentInfo(r.id,_,None,None))

    /** Path hosting alone can exchange a human session for a scoped grant, and only for a document. Management
      * credentials never authorise raw bytes or content commands. A later refusal cannot start another exchange.
      *
      * On an artifact's own host no credential is read: a document that needs a grant is sent to the dashboard, which
      * hands one over. The address is made before the authorisation, so a path that is none is refused first; where
      * the address would pass its bound, or no dashboard is served, the refusal stands. */
    def navigate(r: ContentInput[F],document: Boolean): F[ArtifactFailure | AccountProblem,Navigation] =
      if !document then F.pure(Navigation.Serve(First.Here))
      else if config.contentMode == "path" then first(r)(_ => exchange(r))
      else if config.dashboardDir.isEmpty then F.pure(Navigation.Serve(First.Here))
      else r.openAddress.flatMap(address => first(r)(refusal => F.fromOption(refusal)(address.map(Navigation.Dashboard(_)))))
    private def first(r: ContentInput[F])(ungranted: DomainError => F[ArtifactFailure | AccountProblem,Navigation]): F[ArtifactFailure | AccountProblem,Navigation] =
      byGrant(r).attempt.flatMap {
        case Right(a) => F.pure(Navigation.Serve(First.Authorised(a)))
        case Left(d: DomainError) if d.code == "password-required" => F.pure(Navigation.Serve(First.Locked))
        case Left(d: DomainError) if d.code == "grant-required" => ungranted(d)
        case Left(error) => F.fail(error)
      }
    private def exchange(r: ContentInput[F]): F[ArtifactFailure | AccountProblem,Navigation] = for
      _ <- r.checkOrigin(r.origin.value,optional = true)
      // Validate the redirect before either the inert continuation or any credential or grant effects.
      location <- r.continuation
      caller <- access.caller(r,false)
      result <- caller match
        case None => F.pure(Navigation.Continue(location))
        case Some(c) if !c.secret.cookie => F.pure(Navigation.Serve(First.Refused))
        case Some(c) =>
          for
            _ <- access.navigation(c)
            oneTime <- artifacts.createGrant(c.identity,r.id)
            grant <- artifacts.redeem(r.id,oneTime)
          yield Navigation.Redirect(location,new Granted(grant._1,grant._2),c.secret)
    yield result

    def authorise(r: ContentInput[F]): F[ArtifactFailure,Artifact] = for
      grant <- r.grant
      password <- r.password
      a <- artifacts.contentInfo(r.id,grant,password,None)
    yield a
    /** Whether the continuation route may lead on: `false` where only a grant is missing. */
    def continued(r: ContentInput[F]): F[ArtifactFailure,Boolean] = authorise(r).as(true).catchSome {
      case d: DomainError if d.code == "grant-required" => F.pure(false)
    }
    def passwordPage(id: String): F[ArtifactFailure,Unit] = artifacts.externalInfo(id).void
    /** A grant-only authorisation is reusable unless this file request also offers a password. */
    def file(r: ContentInput[F],authorised: Artifact): F[ArtifactFailure,Artifact] = r.password.flatMap {
      case None => F.pure(authorised)
      case password => r.grant.flatMap(artifacts.contentInfo(r.id,_,password,None))
    }
    def viewer(r: ContentInput[F],first: First): F[ArtifactFailure,Artifact] = first match
      case First.Authorised(a) => file(r,a)
      case _ => r.password.flatMap(password => r.grant.flatMap(artifacts.contentInfo(r.id,_,password,None)))

    def entry(r: ContentInput[F],first: First,path: String,trailing: Boolean): F[ArtifactFailure,ContentEntry] =
      // Only the external entry point prompts. A locked path can serve a trusted shell sibling, never user bytes.
      def locked: F[DomainError,ContentEntry] =
        if path.isEmpty then F.pure(ContentEntry.Unlock)
        else if !trailing && Set("styles.css","unlock.js","index.html")(path) then F.pure(ContentEntry.UnlockAsset)
        else F.fail(DomainError("not-found"))
      def found(a: Artifact): ContentEntry =
        val directory = a.kind == ArtifactKind.Directory && (path.isEmpty ||
          a.manifest.exists(e => e.path.startsWith(path + "/") || e.directory && e.path == path))
        if directory && path.nonEmpty && !trailing then ContentEntry.Redirect
        else if directory then
          val prefix = if path.isEmpty then "" else path + "/"
          Vector("index.html","index.htm").map(prefix + _).find(p => a.manifest.exists(e => !e.directory && e.path == p)) match
            case Some(index) => ContentEntry.File(a,index)
            case None => ContentEntry.Directory(a)
        else
          val target = if path.isEmpty && a.kind == ArtifactKind.File then a.manifest.find(!_.directory).map(_.path).getOrElse("")
            else if trailing then path + "/index.html" else path
          ContentEntry.File(a,target)
      first match
        case First.Authorised(a) => F.pure(found(a))
        case First.Locked => locked
        case First.Refused => byGrant(r).map(found)
        case First.Here => byGrant(r).map(found).catchSome {
          case d: DomainError if d.code == "password-required" => locked
        }
