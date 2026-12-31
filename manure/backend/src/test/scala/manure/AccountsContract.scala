package manure

import cats.effect.IO
import cats.effect.std.Semaphore
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import java.nio.file.Files
import manure.storage.memory.MemoryChoices
import ponygirls.auth.{AccountFailure,AccountRequest,CredentialGate,DerivationRequired,Derived,FastPasswordHasher,LoginAttempt,Password,Secrets,Totp,UnitsOpen}
import ponygirls.storage.{Files as PayloadFiles,Store}
import scala.compiletime.testing.typeCheckErrors as compileErrors

/** Specified-origin behavioral blackbox contract; same cases against the
  * handwritten metadata dummy and production PostgreSQL/root/FS adapter.
  */
abstract class AccountsContract(store: Store.AxisChoiceDef) extends FixtureContract[BackendFixture](store,PayloadFiles.Filesystem):
  // The synchronous observer must stay installed through the last derivation, including during fixture teardown.
  override protected def guarded(operation: IO[Unit])(using IORuntime): IO[Unit] =
    IO.blocking(UnitsOpen.guarded(operation.unsafeRunSync()))

  private def code(error: Throwable): String = error match
    case e: DomainError => e.code
    case e: AccountFailure => e.code
    case e => throw e
  private def rejected[A](work: IO[A],expected: String): IO[Unit] = work.attempt.map { result =>
    assertEquals(result.left.map(code),Left(expected))
  }
  private def changed(f: BackendFixture,users: Vector[UserConfig]): Accounts = AccountFixture.accounts(f.metadata,new Auth(users))
  /** The test hasher the cases give their account planes, as the guard sees it (`UnitsOpen.hasher`): a hash or a check
    * it makes on a thread that is running a metadata transaction fails the case. The cases name it as they did. */
  private val FastPasswordHasher: ponygirls.auth.PasswordHasher = ponygirls.auth.UnitsOpen.hasher(ponygirls.auth.FastPasswordHasher)

  check("a store refusal is a checked result, a defect is not; neither is retried as a directory change and the Cats edge preserves the cause") { f =>
    val faults = new StoreFaults
    val accounts = AccountFixture.accounts(faults.metadata(f.metadata),f.auth)
    val refused = StoreFaults.unknown
    val defect = new IllegalStateException("unclassified failure of the fixture")
    def failNext(cause: Throwable): IO[Unit] = faults.fail("metadata",cause,FaultPoint.Refused,0)
    for
      checked <- failNext(refused) *> accounts.service.bearer(f.token)
      raised <- failNext(refused) *> accounts.bearer(f.token).attempt
      unhandled <- failNext(defect) *> accounts.service.bearer(f.token).attempt
      units <- faults.units
      _ <- IO {
        assert(checked.left.exists(_ eq refused))
        assert(raised.left.exists(_ eq refused))
        assert(unhandled.left.exists(_ eq defect))
        assertEquals(units.size,3)
      }
    yield ()
  }

  check("a checked actor refusal rolls back the directory changes made before the token issue; an authorised issue commits them") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    val other = f.config.users.find(_.login.exists(_ != "owner")).get
    val without = changed(f,f.config.users.filterNot(_.id == other.id)).service
    for
      (_,owner) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      (_,removed) <- SignInAdmission.run(accounts.login(_,other.login.get,"fixture-password",None))
      refused <- without.issue(owner.secret,"refused",Vector(ponygirls.auth.AccountJson.actor(other.id)))
      before <- accounts.browser(removed.secret)
      issued <- without.issue(owner.secret,"authorised",Vector(ponygirls.auth.AccountJson.actor(owner.credential.userId)))
      after <- accounts.browser(removed.secret)
      _ <- IO {
        assertEquals(refused.left.toOption.map(code),Some("conflict"))
        assertEquals(before.map(_.userId),Some(other.id))
        assert(issued.isRight)
        assertEquals(after,None)
      }
    yield ()
  }

  check("password sessions are independent durable credentials, never bearer tokens, with no clock deadline") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    for
      (_,first) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      (_,second) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      _ <- IO { assert(first.secret != second.secret); assert(first.secret != f.token) }
      cookie <- accounts.browser(first.secret)
      _ <- IO(assertEquals(cookie.map(_.userId),Some(f.identity.userId)))
      sessionBearer <- accounts.bearer(first.secret)
      bearerCookie <- accounts.browser(f.token)
      _ <- IO { assertEquals(sessionBearer,None); assertEquals(bearerCookie,None) }
      _ <- IO { f.clock.now += 1000.0*366*86400 }
      restart = changed(f,f.config.users)
      _ <- restart.initialize()
      persistent <- restart.browser(first.secret)
      _ <- IO(assert(persistent.nonEmpty))
      _ <- restart.logout(first.secret)
      replay <- restart.browser(first.secret)
      independent <- restart.browser(second.secret)
      configured <- restart.bearer(f.token)
      _ <- IO { assertEquals(replay,None); assert(independent.nonEmpty); assertEquals(configured,Some(f.identity)) }
      _ <- rejected(restart.logout(first.secret),"unauthorized")
    yield ()
  }
  check("password reauthentication replaces only a live prior session and failed login leaves it valid") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    for
      (_,prior) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      _ <- rejected(SignInAdmission.run(accounts.login(_,"owner","wrong-password",Some(prior.secret))),"unauthorized")
      preserved <- accounts.browser(prior.secret)
      _ <- IO(assert(preserved.nonEmpty))
      (_,replacement) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(prior.secret)))
      old <- accounts.browser(prior.secret)
      current <- accounts.browser(replacement.secret)
      _ <- IO { assertEquals(old,None); assert(current.nonEmpty) }
      (_,staleRecovery) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(prior.secret)))
      recovered <- accounts.browser(staleRecovery.secret)
      _ <- IO(assert(recovered.nonEmpty))
      _ <- Vector("invalid-cookie",SecretCodec.token(),f.token).traverse_ { previous => for
        (_,ignored) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(previous)))
        valid <- accounts.browser(ignored.secret)
        independent <- accounts.browser(staleRecovery.secret)
        bearer <- accounts.bearer(f.token)
        _ <- IO { assert(valid.nonEmpty); assert(independent.nonEmpty); assertEquals(bearer,Some(f.identity)) }
      yield () }
    yield ()
  }
  check("cross-owner password replacement preserves public identities and deletes only the prior session grants") { f =>
    val original = f.config.users.find(_.id == f.identity.userId).get
    val target = original.copy(id="replacement-owner\u0000馬",tokens=Vector.empty,login=Some("replacement-owner"))
    val auth = new Auth(f.config.users :+ target)
    val accounts = AccountFixture.accounts(f.metadata,auth)
    for
      _ <- accounts.initialize()
      gate <- Semaphore[IO](1L)
      service = TestArtifacts(f.metadata,f.payloads,f.config.limits,f.clock,auth,f.lease,gate,f.faults)
      (_,prior) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      priorIdentity <- accounts.browser(prior.secret).map(_.get)
      initialized <- service.init(priorIdentity,InitUpload("replacement grants",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      id = initialized.artifact.id
      _ <- service.finish(priorIdentity,id)
      pending <- service.createGrant(priorIdentity,id)
      handoff <- service.createGrant(priorIdentity,id)
      (content,_) <- service.redeem(id,handoff)
      (_,independent) <- SignInAdmission.run(accounts.login(_,"replacement-owner","fixture-password",None))
      independentIdentity <- accounts.browser(independent.secret).map(_.get)
      independentHandoff <- service.createGrant(independentIdentity,id)
      (independentContent,_) <- service.redeem(id,independentHandoff)
      _ <- rejected(SignInAdmission.run(accounts.login(_,"replacement-owner","wrong-password",Some(prior.secret))),"unauthorized")
      preserved <- accounts.browser(prior.secret)
      _ <- service.contentInfo(id,Some(content),None,None)
      _ <- f.metadata.transaction { tx =>
        assertEquals(preserved,Some(priorIdentity))
        assertEquals(tx.oneTime(SecretCodec.sha256(pending)).flatMap(_.userId),Some(original.id))
        assertEquals(tx.content(SecretCodec.sha256(content)).flatMap(_.userId),Some(original.id))
      }
      (user,replacement) <- SignInAdmission.run(accounts.login(_,"replacement-owner","fixture-password",Some(prior.secret)))
      current <- accounts.browser(replacement.secret)
      old <- accounts.browser(prior.secret)
      other <- accounts.browser(independent.secret)
      _ <- IO {
        assertEquals(user.id,target.id)
        assertEquals(replacement.credential.userId,target.id)
        assertEquals(current.map(_.userId),Some(target.id))
        assertEquals(old,None)
        assertEquals(other,Some(independentIdentity))
      }
      _ <- f.metadata.transaction { tx =>
        assertEquals(tx.oneTime(SecretCodec.sha256(pending)),None)
        assertEquals(tx.oneTime(SecretCodec.sha256(handoff)),None)
        assertEquals(tx.content(SecretCodec.sha256(content)),None)
        assertEquals(tx.content(SecretCodec.sha256(independentContent)).flatMap(_.userId),Some(target.id))
      }
      _ <- rejected(service.redeem(id,pending),"grant-invalid")
      _ <- rejected(service.contentInfo(id,Some(content),None,None),"grant-required")
      _ <- service.contentInfo(id,Some(independentContent),None,None)
      grant <- service.createGrant(current.get,id)
      _ <- IO(assert(SecretCodec.canonical(grant)))
    yield ()
  }
  check("cookie-only issue/list/revoke preserve configured tokens, ownership, and one-time disclosure") { f =>
    val owner = f.config.users.find(_.id == f.identity.userId).get
    val users = f.config.users :+ owner.copy(id="second-human",tokens=Vector.empty,login=Some("second-human"))
    val accounts = changed(f,users)
    val other = changed(f,users)
    for
      _ <- other.initialize()
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      (_,otherSession) <- SignInAdmission.run(other.login(_,"second-human","fixture-password",None))
      issued <- accounts.issue(session.secret,"terminal",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      before <- accounts.read(session.secret)
      _ <- IO {
        assertEquals(before._2.filter(_.source == "configured").map(_.id),Vector("primary"))
        assertEquals(before._2.find(_.id == issued.token.id),Some(issued.token))
        assert(!before.toString.contains(issued.secret))
      }
      principal <- accounts.bearer(issued.secret)
      _ <- IO { assertEquals(principal.map(_.tokenId),Some(issued.token.id)); assertEquals(issued.token.scopes,Vector("api")) }
      cookie <- accounts.browser(issued.secret)
      _ <- IO(assertEquals(cookie,None))
      _ <- rejected(accounts.read(issued.secret),"unauthorized")
      _ <- rejected(accounts.revoke(session.secret,"primary",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId))),"forbidden")
      _ <- rejected(other.revoke(otherSession.secret,issued.token.id,Vector(ponygirls.auth.AccountJson.actor(otherSession.credential.userId))),"not-found")
      stillLive <- accounts.bearer(issued.secret)
      _ <- IO(assert(stillLive.nonEmpty))
      _ <- accounts.revoke(session.secret,issued.token.id,Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      replay <- accounts.bearer(issued.secret)
      after <- accounts.read(session.secret)
      configured <- accounts.bearer(f.token)
      _ <- IO { assertEquals(replay,None); assert(after._2.find(_.id == issued.token.id).get.revoked); assertEquals(configured,Some(f.identity)) }
    yield ()
  }
  check("disabled/removed owners invalidate sessions and issued tokens durably across reenable") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      issued <- accounts.issue(session.secret,"revoked-by-disable",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      disabled = changed(f,f.config.users.map(u => if u.id == f.identity.userId then u.copy(enabled=false) else u))
      _ <- disabled.initialize()
      deniedSession <- disabled.browser(session.secret)
      deniedToken <- disabled.bearer(issued.secret)
      _ <- IO { assertEquals(deniedSession,None); assertEquals(deniedToken,None) }
      restored = changed(f,f.config.users)
      _ <- restored.initialize()
      sessionReplay <- restored.browser(session.secret)
      tokenReplay <- restored.bearer(issued.secret)
      _ <- IO { assertEquals(sessionReplay,None); assertEquals(tokenReplay,None) }
      (_,fresh) <- SignInAdmission.run(restored.login(_,"owner","fixture-password",None))
      freshToken <- restored.issue(fresh.secret,"revoked-by-remove",Vector(ponygirls.auth.AccountJson.actor(fresh.credential.userId)))
      removed = changed(f,f.config.users.filterNot(_.id == f.identity.userId))
      _ <- removed.initialize()
      _ <- restored.initialize()
      removedSession <- restored.browser(fresh.secret)
      removedToken <- restored.bearer(freshToken.secret)
      _ <- IO { assertEquals(removedSession,None); assertEquals(removedToken,None) }
    yield ()
  }
  check("password replacement invalidates sessions, not API tokens; malformed password files fail unavailable") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    val file = f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      issued <- accounts.issue(session.secret,"survives-password-change",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      original <- IO.blocking(Files.readString(file))
      _ <- IO.blocking(Files.writeString(file,Password.hash("replacement-password".toCharArray)+"\n"))
      expired <- accounts.browser(session.secret)
      token <- accounts.bearer(issued.secret)
      _ <- IO { assertEquals(expired,None); assert(token.nonEmpty) }
      _ <- rejected(SignInAdmission.run(accounts.login(_,"owner","fixture-password",None)),"unauthorized")
      (_,fresh) <- SignInAdmission.run(accounts.login(_,"owner","replacement-password",None))
      _ <- IO.blocking(Files.writeString(file,original))
      replay <- accounts.browser(session.secret)
      _ <- IO(assertEquals(replay,None))
      _ <- IO.blocking(Files.writeString(file,"malformed\n"))
      _ <- rejected(accounts.browser(fresh.secret),"unavailable")
    yield ()
  }
  check("a session or an issued token is judged against the directory presented with it: a changed password file refuses both before any reconciliation, which then ends the session and keeps the token") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    val file = f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
    /** What the store answers for the directory as the files now give it, without reconciling it: the session by its
      * secret, the session by its credential, the token by its secret. */
    def judged(session: ponygirls.auth.AccountSession,token: String): IO[(Boolean,Boolean,Boolean)] = f.metadata.transaction { tx =>
      val users = f.auth.accountUsers
      (tx.accounts.browser(users,session.secret).nonEmpty,
        tx.accounts.live(users,session.credential.userId,session.credential.tokenId,session.credential.digest),
        tx.accounts.bearer(users,token).nonEmpty)
    }
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      issued <- accounts.issue(session.secret,"judged",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      original <- IO.blocking(Files.readString(file))
      before <- judged(session,issued.secret)
      _ <- IO.blocking(Files.writeString(file,Password.hash("replacement-password".toCharArray)+"\n"))
      changed <- judged(session,issued.secret)
      token <- accounts.bearer(issued.secret)
      reconciled <- judged(session,issued.secret)
      _ <- IO.blocking(Files.writeString(file,original))
      _ <- IO {
        assertEquals(before,(true,true,true))
        assertEquals(changed,(false,false,false))
        assert(token.nonEmpty)
        assertEquals(reconciled,(false,false,true))
      }
    yield ()
  }
  check("publication intent revalidates credentials revoked after the initial finish lookup") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      issued <- accounts.issue(session.secret,"publication",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      principal <- accounts.bearer(issued.secret).map(_.get)
      initialized <- f.artifacts.init(principal,InitUpload("publication race",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      fired = new java.util.concurrent.atomic.AtomicBoolean(false)
      metadata = new Metadata:
        def transaction[A](body: MetadataTxn => A): IO[A] = f.metadata.transaction(body).flatTap { _ =>
          if fired.compareAndSet(false,true) then accounts.revoke(session.secret,issued.token.id,Vector(ponygirls.auth.AccountJson.actor(session.credential.userId))) else IO.unit
        }
        def read[A](body: MetadataReads => A): IO[A] = transaction(body)
      gate <- Semaphore[IO](1L)
      service = TestArtifacts(metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,gate,f.faults)
      _ <- rejected(service.finish(principal,initialized.artifact.id),"unauthorized")
      current <- f.artifacts.info(f.identity,initialized.artifact.id)
      _ <- IO(assertEquals(current.state,UploadState.Uploading))
    yield ()
  }
  check("runtime token revocation prevents grant redemption, metadata access and content reopening") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      issued <- accounts.issue(session.secret,"content-authority",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      principal <- accounts.bearer(issued.secret).map(_.get)
      initialized <- f.artifacts.init(principal,InitUpload("runtime grant",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      id = initialized.artifact.id
      _ <- f.artifacts.finish(principal,id)
      pending <- f.artifacts.createGrant(principal,id)
      handoff <- f.artifacts.createGrant(principal,id)
      (content,_) <- f.artifacts.redeem(id,handoff)
      _ <- f.artifacts.contentInfo(id,Some(content),None,None)
      _ <- accounts.revoke(session.secret,issued.token.id,Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      _ <- rejected(f.artifacts.redeem(id,pending),"grant-invalid")
      _ <- rejected(f.artifacts.info(principal,id),"unauthorized")
      _ <- rejected(f.artifacts.contentInfo(id,Some(content),None,None),"grant-required")
      _ <- rejected(f.artifacts.openContent(id,"index.html",Some(content),None,None).use(_ => IO.unit),"grant-required")
    yield ()
  }

  check("imperative names exclude artifact creators, the authors of edits and retired ids; a declaration colliding with an account fails startup") { f =>
    val key = Files.writeString(f.rootPath.resolveSibling("accounts.key"),Secrets.generate())
    val settings = AccountsConfig(true,Some(key),AccountSignupConfig(true,false,100),AccountsConfig.defaultEnrollment,"Manure (fixture)",Vector.empty)
    val users = f.config.users.filterNot(_.id == "other").map(u => if u.id == "loginonly" then u.copy(admin=true) else u)
    val auth = new Auth(users,Some(settings))
    val accounts = AccountFixture.accounts(f.metadata,auth)
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    def signup(plane: AccountPlane,name: String): IO[Int] = plane.handle(AccountRequest("POST","/signup",Some(io.circe.parser.parse(
      s"""{"username":"$name","email":"$name@example.test","password":"synthetic account password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""").toOption.get),
      Vector.empty,None,None,"192.0.2.1")).map(_.status)
    CredentialGate.resource.use { gate =>
      val plane = AccountFixture.plane(f.metadata,auth,accounts,gate,FastPasswordHasher,f.clock,f.config.loginRatePerMinutePerIp)
      for
        initialized <- f.artifacts.init(f.identity,InitUpload("creator",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
        _ <- f.metadata.transaction(_.put(initialized.artifact.copy(id=SecretCodec.artifactId(),createdByUser="carol")))
        _ <- f.metadata.transaction(_.putEdit(Edit(initialized.artifact.id,1L,f.clock.now,Some("erin"),ValueChange(Vector(ValueEntry("k","1")),Vector.empty))))
        _ <- accounts.initialize()
        statuses <- Vector("carol","erin","other","dave").traverse(signup(plane,_))
        _ <- IO(assertEquals(statuses,Vector(409,409,409,200)))
        dave = UserConfig("dave","human",Vector.empty,"",login=Some("dave-login"),passwordHashFile=users.head.passwordHashFile)
        _ <- rejected(AccountFixture.accounts(f.metadata,new Auth(users :+ dave,Some(settings))).initialize(),"config")
        _ <- rejected(AccountFixture.accounts(f.metadata,new Auth(users :+ dave)).initialize(),"config")
      yield ()
    }
  }

  check("a declared password is verified for a caller without a session only through Accounts.login and the dispatcher's sign-in, each consuming its admission first: no member hands out a verifier, and a second use of one admission verifies nothing") { f =>
    assert(compileErrors("(accounts: Accounts,attempt: LoginAttempt) => accounts.declarative(attempt)").nonEmpty,"Accounts hands out a declared verifier")
    assert(compileErrors("(accounts: Accounts,attempt: LoginAttempt) => accounts.login(attempt,\"owner\",\"fixture-password\",None)").isEmpty,
      "the control expression does not compile")
    val transactions = new java.util.concurrent.atomic.AtomicInteger
    val metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = IO(transactions.incrementAndGet()) *> f.metadata.transaction(body)
      def read[A](body: MetadataReads => A): IO[A] = transaction(body)
    val key = Files.writeString(f.rootPath.resolveSibling("accounts.key"),Secrets.generate())
    val settings = AccountsConfig(true,Some(key),AccountSignupConfig(true,false,100),AccountsConfig.defaultEnrollment,"Manure (fixture)",Vector.empty)
    val auth = new Auth(f.config.users,Some(settings))
    val accounts = AccountFixture.accounts(metadata,auth)
    val request = AccountRequest("POST","/login",io.circe.parser.parse("""{"login":"owner","password":"fixture-password"}""").toOption,
      Vector.empty,None,None,"192.0.2.1")
    /** The transactions of the second use of one admission, and its outcome. */
    def twice[A](entry: LoginAttempt => IO[A]): IO[(Int,Either[Throwable,A])] = SignInAdmission.run { attempt =>
      entry(attempt) *> IO(transactions.get).flatMap(before => entry(attempt).attempt.map(second => (transactions.get - before,second)))
    }
    CredentialGate.resource.use { gate =>
      val plane = AccountFixture.plane(metadata,auth,accounts,gate,FastPasswordHasher,f.clock,f.config.loginRatePerMinutePerIp)
      for
        _ <- accounts.initialize()
        declared <- twice(accounts.login(_,"owner","fixture-password",None))
        dispatched <- twice(plane.login(_,auth.imperative.get,request))
        _ <- IO {
          Vector("Accounts.login" -> declared,"AccountPlane.login" -> dispatched).foreach { case (entry,(count,second)) =>
            assertEquals(count,0,s"$entry: transactions of the second use")
            assert(second.left.exists(_.isInstanceOf[IllegalStateException]),s"$entry: the second use was not refused as a violated invariant")
          }
        }
      yield ()
    }
  }

  check("a metadata transaction whose account work lacks a password derivation fails with the account storage's DerivationRequired itself and keeps none of its changes") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    val endedInside = new java.util.concurrent.atomic.AtomicBoolean(false)
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      // The transaction ends the session, then asks for a sign-in whose password nobody verified before it began.
      outcome <- f.metadata.transaction { tx =>
        val users = f.auth.current(tx.accounts)
        tx.accounts.logout(users,session.secret)
        endedInside.set(tx.accounts.browser(users,session.secret).isEmpty)
        tx.accounts.loginReplacing(users,"owner","fixture-password",Derived.none,None)
      }.attempt
      after <- accounts.browser(session.secret)
      _ <- IO {
        assert(endedInside.get,"the transaction did not end the session before it asked for the derivation")
        // What `PasswordDerivations` waits for: neither the root lease nor the store makes another failure of it.
        assert(outcome.left.exists(_.isInstanceOf[DerivationRequired]),"the transaction did not fail with DerivationRequired")
        assertEquals(after.map(_.userId),Some(f.identity.userId),"the session the transaction ended")
      }
    yield ()
  }

  check("an issued token's credential is judged by its owner, its id and its digest against the directory presented with it: another owner under its digest is not live, a changed password file refuses it before any reconciliation, and the reconciliation keeps it") { f =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    val file = f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
    /** What the store answers for the directory as the files now give it, without reconciling it. */
    def judged(owner: String,id: String,secret: String): IO[Boolean] =
      f.metadata.transaction(tx => tx.accounts.live(f.auth.accountUsers,owner,id,SecretCodec.sha256(secret)))
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      issued <- accounts.issue(session.secret,"judged by its digest",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      original <- IO.blocking(Files.readString(file))
      before <- judged(session.credential.userId,issued.token.id,issued.secret)
      other <- judged("loginonly",issued.token.id,issued.secret)
      _ <- IO.blocking(Files.writeString(file,Password.hash("replacement-password".toCharArray)+"\n"))
      changed <- judged(session.credential.userId,issued.token.id,issued.secret)
      token <- accounts.bearer(issued.secret)
      reconciled <- judged(session.credential.userId,issued.token.id,issued.secret)
      _ <- IO.blocking(Files.writeString(file,original))
      _ <- IO {
        assert(token.nonEmpty)
        assertEquals((before,other,changed,reconciled),(true,false,false,true))
      }
    yield ()
  }

  check("a declared sign-in reconciles the declared directory in the transaction that decides and not in the one that holds no derivation, which reads what names the hash and nothing else (owner decision Q304): a right and a wrong password alike") { f =>
    /** What each metadata transaction asked of the accounts about the directory, in the order of the transactions. */
    val asked = new java.util.concurrent.ConcurrentLinkedQueue[Vector[String]]
    val metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = f.metadata.transaction { tx =>
        val calls = Vector.newBuilder[String]
        val inner = tx.accounts
        val observed = new AuthTxn:
          export inner.{reconcile as _,directory as _,*}
          def reconcile(users: Vector[ponygirls.auth.AccountUser]): Unit = { calls += "reconcile"; inner.reconcile(users) }
          def directory(settings: Option[ponygirls.auth.ImperativeSettings],declared: ponygirls.auth.DeclaredDirectory): Vector[ponygirls.auth.AccountUser] =
            calls += "directory"
            inner.directory(settings,declared)
        val view = new MetadataTxn:
          export tx.{accounts as _,*}
          val accounts: AuthTxn = observed
        try body(view) finally asked.add(calls.result())
      }
      def read[A](body: MetadataReads => A): IO[A] = transaction(body)
    val accounts = AccountFixture.accounts(metadata,f.auth)
    def units[A](signIn: IO[A]): IO[Vector[Vector[String]]] = IO(asked.clear()) *> signIn.attempt *> IO(asked.toArray(Array.empty[Vector[String]]).toVector)
    for
      right <- units(SignInAdmission.run(accounts.login(_,"owner","fixture-password",None)))
      wrong <- units(SignInAdmission.run(accounts.login(_,"owner","wrong-password",None)))
      unknown <- units(SignInAdmission.run(accounts.login(_,"nobody","fixture-password",None)))
      _ <- IO {
        val twoUnits = Vector(Vector("directory"),Vector("reconcile","directory"))
        assertEquals(right,twoUnits,"a sign-in that ends signed in")
        assertEquals(wrong,twoUnits,"a wrong password")
        assertEquals(unknown,twoUnits,"a login that selects nobody")
      }
    yield ()
  }

  check("a declaration that holds both an id UTF-8 cannot encode and an id an imperative account holds fails startup config, whichever comes first: the collision is judged under the directory's exclusion, before any id is given its owner key") { f =>
    val key = Files.writeString(f.rootPath.resolveSibling("accounts.key"),Secrets.generate())
    val settings = AccountsConfig(true,Some(key),AccountSignupConfig(true,false,100),AccountsConfig.defaultEnrollment,"Manure (fixture)",Vector.empty)
    val users = f.config.users.map(u => if u.id == "loginonly" then u.copy(admin=true) else u)
    val auth = new Auth(users,Some(settings))
    val accounts = AccountFixture.accounts(f.metadata,auth)
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    // An unpaired surrogate has no UTF-8 encoding, so the id has no owner key.
    val unencodable = UserConfig("unencodable-\ud800","human",Vector.empty,"",login=Some("unencodable-login"),passwordHashFile=users.head.passwordHashFile)
    val dave = UserConfig("dave","human",Vector.empty,"",login=Some("dave-login"),passwordHashFile=users.head.passwordHashFile)
    CredentialGate.resource.use { gate =>
      val plane = AccountFixture.plane(f.metadata,auth,accounts,gate,FastPasswordHasher,f.clock,f.config.loginRatePerMinutePerIp)
      for
        _ <- accounts.initialize()
        signedUp <- plane.handle(AccountRequest("POST","/signup",Some(io.circe.parser.parse(
          s"""{"username":"dave","email":"dave@example.test","password":"synthetic account password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""").toOption.get),
          Vector.empty,None,None,"192.0.2.1")).map(_.status)
        _ <- IO(assertEquals(signedUp,200))
        _ <- rejected(AccountFixture.accounts(f.metadata,new Auth(users :+ unencodable :+ dave,Some(settings))).initialize(),"config")
        _ <- rejected(AccountFixture.accounts(f.metadata,new Auth(users :+ dave :+ unencodable,Some(settings))).initialize(),"config")
        _ <- accounts.initialize()
      yield ()
    }
  }

  check("a start installs the declared directory in one unit of work; while imperative accounts are on it then ends the accounts that nobody can sign in to, in units of work of their own: one, which finds none, on a store that has none, and no unit while the accounts are off; a unit of them that the store fails fails the start with that failure") { f =>
    val faults = new StoreFaults
    val key = Files.writeString(f.rootPath.resolveSibling("accounts.key"),Secrets.generate())
    val settings = AccountsConfig(true,Some(key),AccountSignupConfig(true,false,100),AccountsConfig.defaultEnrollment,"Manure (fixture)",Vector.empty)
    /** A start of the accounts under `auth`: how it ended, and the units of work it began. */
    def start(auth: Auth): IO[(Either[Throwable,Unit],Vector[String])] =
      faults.units *> AccountFixture.accounts(faults.metadata(f.metadata),auth).initialize().attempt.flatMap(ended => faults.units.map(ended -> _))
    val installation = Vector("metadata.transaction")
    for
      off <- start(new Auth(f.config.users))
      on <- start(new Auth(f.config.users,Some(settings)))
      _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.Refused,1)
      failed <- start(new Auth(f.config.users,Some(settings)))
      _ <- IO {
        assertEquals(off,(Right(()),installation),"imperative accounts off")
        assertEquals(on,(Right(()),installation ++ installation),"imperative accounts on")
        assert(failed._1.left.exists(_ eq StoreFaults.unknown),"the start did not end with the failure of its second unit")
        assertEquals(failed._2,installation ++ installation,"the units of the start that failed")
      }
    yield ()
  }

  // ---- Units of work that only read (slice S2-PM, design 2.2). ----

  check("a credential whose password file changed is refused in a unit that only reads as in one that may write: the read finds the directory changed, judges and writes nothing, and the same work as a unit that may write reconciles, ends the session and keeps the token; while the directory is unchanged a credential costs one unit that only reads") { f =>
    val faults = new StoreFaults
    val accounts = AccountFixture.accounts(faults.metadata(f.metadata),f.auth)
    val file = f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
    /** The kinds of the units `work` takes, and its answer. */
    def units[A](work: IO[A]): IO[(Vector[String],A)] = faults.units *> work.flatMap(answer => faults.units.map(_ -> answer))
    /** At the port: whether a unit that only reads honours the session, or the failure it ends with. */
    def reads(secret: String): IO[Either[Throwable,Boolean]] = f.metadata.read(tx => f.auth.browser(tx.accounts,secret).nonEmpty).attempt
    val one = Vector("metadata.read")
    val two = Vector("metadata.read","metadata.transaction")
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      issued <- accounts.issue(session.secret,"read-or-write",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      unchanged <- (units(accounts.browser(session.secret)),units(accounts.bearer(issued.secret)),units(accounts.session(session.secret)),units(accounts.read(session.secret))).tupled
      _ <- IO {
        assertEquals((unchanged._1._1,unchanged._2._1,unchanged._3._1,unchanged._4._1),(one,one,one,one))
        assert(unchanged._1._2.nonEmpty && unchanged._2._2.nonEmpty && unchanged._3._2.nonEmpty)
      }
      original <- IO.blocking(Files.readString(file))
      _ <- IO.blocking(Files.writeString(file,Password.hash("replacement-password".toCharArray)+"\n"))
      // The read judges nothing by fingerprints that are not those of the files, and leaves them as they were.
      first <- reads(session.secret)
      again <- reads(session.secret)
      _ <- IO(assert(Vector(first,again).forall(_.left.exists(_.isInstanceOf[DirectoryChanged])),s"a read on a changed directory: $first, $again"))
      refused <- units(accounts.browser(session.secret))
      // Reconciled by that unit: a read now answers, as a unit that may write does; the token is live again.
      after <- reads(session.secret)
      writing <- f.metadata.transaction(tx => f.auth.browser(tx.accounts,session.secret).nonEmpty)
      token <- units(accounts.bearer(issued.secret))
      _ <- IO {
        assertEquals(refused,(two,None))
        assertEquals((after,writing),(Right(false),false))
        assertEquals(token._1,one); assert(token._2.nonEmpty)
      }
      // The file as it was is a change again: the session stays ended, the token is judged after the reconciliation.
      _ <- IO.blocking(Files.writeString(file,original))
      restored <- units(accounts.bearer(issued.secret))
      ended <- units(accounts.browser(session.secret))
      _ <- IO { assertEquals(restored._1,two); assert(restored._2.nonEmpty); assertEquals(ended,(one,None)) }
    yield ()
  }

  // ---- The four operations in parts (slice S2-PM, design 2.5). ----

  private val twoACall = MemoryChoices(dueOnly=false,part=Some(2))

  withFixtures("a sign-out, a token's revocation and a sign-in that replaces a session end the credential in their first unit of work: on a store that removes grants in parts a grant that is still stored is refused from then on, and what is left is asked for again; a store that removes everything takes no later unit") { fixtures =>
    /** What the three operations leave: the sign-out interrupted after its first unit, the revocation whole, the
      * replacing sign-in interrupted after the unit that decides. */
    def scenario(f: BackendFixture) =
      val calls = new StoreCalls(f.metadata)
      val faults = new StoreFaults
      val accounts = AccountFixture.accounts(faults.metadata(calls.metadata),f.auth)
      /** Six grants of the artifact made by the credential: three one-time grants, used, and their content grants. */
      def granted(identity: Identity,id: String): IO[(Vector[String],Vector[String])] = (1 to 3).toVector.traverse { _ =>
        f.artifacts.createGrant(identity,id).flatMap(once => f.artifacts.redeem(id,once).map(content => (once,content._1)))
      }.map(pairs => (pairs.map(_._1),pairs.map(_._2)))
      /** How many of the grants are stored, and whether a content grant among them is. */
      def left(values: (Vector[String],Vector[String])): IO[(Int,Boolean)] = f.metadata.read { tx =>
        val content = values._2.count(v => tx.content(SecretCodec.sha256(v)).nonEmpty)
        (values._1.count(v => tx.oneTime(SecretCodec.sha256(v)).nonEmpty) + content,content > 0)
      }
      /** What each content grant is answered with, by the service that judges it. */
      def answered(id: String,values: (Vector[String],Vector[String])): IO[Vector[String]] =
        values._2.traverse(v => f.artifacts.contentInfo(id,Some(v),None,None).attempt.map(_.fold(code,_ => "honoured"))).map(_.distinct)
      /** `work` with the unit of work `skip` units on failed by the store, if it takes one. */
      def interrupted[A](skip: Int)(work: IO[A]): IO[Either[Throwable,A]] =
        faults.fail("metadata",ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.OutcomeUnknown,None),FaultPoint.Refused,skip) *> work.attempt <* faults.disarm
      def actor(session: ponygirls.auth.AccountSession) = Vector(ponygirls.auth.AccountJson.actor(session.credential.userId))
      for
        initialized <- f.artifacts.init(f.identity,InitUpload("in parts",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
        a <- f.artifacts.finish(f.identity,initialized.artifact.id)
        // A sign-out whose second unit fails: the session is ended, whatever is left of its grants.
        (_,first) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
        signedIn <- accounts.browser(first.secret).map(_.get)
        ofSession <- granted(signedIn,a.id)
        honoured <- answered(a.id,ofSession)
        out <- interrupted(1)(accounts.logout(first.secret))
        ended <- (accounts.browser(first.secret).map(_.isEmpty),left(ofSession),answered(a.id,ofSession)).tupled
        // A token's revocation, whole: its units, and how often the store was asked.
        (_,second) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
        issued <- accounts.issue(second.secret,"in-parts",actor(second))
        bearer <- accounts.bearer(issued.secret).map(_.get)
        ofToken <- granted(bearer,a.id)
        _ <- calls.units
        _ <- accounts.revoke(second.secret,issued.token.id,actor(second))
        revocation <- calls.units.map(seen => (seen.count(_.kind == "transaction"),seen.map(_.calls.count(_ == "revokeCredential")).sum))
        revoked <- (accounts.bearer(issued.secret).map(_.isEmpty),left(ofToken)).tupled
        // A sign-in that replaces the session, with the unit after the one that decides failed.
        replacedBy <- accounts.browser(second.secret).map(_.get)
        ofReplaced <- granted(replacedBy,a.id)
        again <- interrupted(2)(SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(second.secret))))
        replaced <- (accounts.browser(second.secret).map(_.isEmpty),again.toOption.traverse((_,third) => accounts.browser(third.secret)).map(_.flatten.nonEmpty),
          left(ofReplaced),answered(a.id,ofReplaced)).tupled
      yield (honoured,out.isRight,ended,revocation,revoked,again.isRight,replaced)
    val refused = Vector("grant-required")
    fixtures.resource.use(scenario).flatMap { whole =>
      assertEquals(whole,(Vector("honoured"),true,(true,(0,false),refused),(1,1),(true,(0,false)),true,(true,true,(0,false),refused)))
      fixtures.chooseMemory.traverse_ { memory => memory(twoACall).use(scenario).map { parts =>
        // Six grants a credential, two a call: the first unit ends the credential and removes two; two more units
        // remove the rest, unless the case fails the second.
        assertEquals(parts,(Vector("honoured"),true,(true,(4,true),refused),(3,3),(true,(0,false)),true,(true,true,(4,true),refused)))
      }}
    }
  }

  // On the in-memory legs alone: PostgreSQL removes everything in one unit and has no later part to fail.
  memoryCase("a token's revocation and a sign-out in parts: a later unit that fails, refused or behind a lost answer, leaves the credential ended and the operation answered, and is not made again in place; a grant that is left is refused, since its credential is asked; the revocation made again removes what is left, and a sign-out made again is refused",
    twoACall) { f =>
      val faults = new StoreFaults
      val accounts = AccountFixture.accounts(faults.metadata(f.metadata),f.auth)
      /** Six grants of the artifact made by the credential: the one-time grants, used, and their content grants. */
      def granted(identity: Identity,id: String): IO[(Vector[String],Vector[String])] = (1 to 3).toVector.traverse { _ =>
        f.artifacts.createGrant(identity,id).flatMap(once => f.artifacts.redeem(id,once).map(content => (once,content._1)))
      }.map(pairs => (pairs.map(_._1),pairs.map(_._2)))
      /** How many of the grants are stored, and what each content grant that is stored is answered with. */
      def left(id: String,values: (Vector[String],Vector[String])): IO[(Int,Vector[String])] = f.metadata.read { tx =>
        val content = values._2.filter(v => tx.content(SecretCodec.sha256(v)).nonEmpty)
        (values._1.count(v => tx.oneTime(SecretCodec.sha256(v)).nonEmpty) + content.size,content)
      }.flatMap((stored,content) => content.traverse(v => f.artifacts.contentInfo(id,Some(v),None,None).attempt.map(_.fold(code,_ => "honoured"))).map(stored -> _))
      /** `work` with the unit `skip` units on failed at `point`: the failure it ended with, and the units it began. */
      def failedAt[A](skip: Int,point: FaultPoint)(work: IO[A]): IO[(Option[Throwable],Int)] =
        faults.units *> faults.fail("metadata",ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.OutcomeUnknown,None),point,skip) *>
          work.attempt.flatMap(result => faults.disarm *> faults.units.map(begun => (result.left.toOption,begun.size)))
      /** Three one-time grants of the artifact that the credential makes and nobody redeems. */
      def pending(identity: Identity,id: String): IO[Vector[String]] = (1 to 3).toVector.traverse(_ => f.artifacts.createGrant(identity,id))
      /** Of these one-time grants, how many are stored, unused and not expired; what the redemption of each of those
        * is answered with; and how many of them are stored and unused after that. */
      def unredeemed(id: String,values: Vector[String]): IO[(Int,Vector[String],Int)] = for
        usable <- f.metadata.read(tx => values.filter(v => tx.oneTime(SecretCodec.sha256(v)).exists(g => !g.used && f.clock.now < g.expiresAt)))
        answers <- usable.traverse(v => f.artifacts.redeem(id,v).attempt.map(_.fold(code,_ => "redeemed")))
        after <- f.metadata.read(tx => usable.count(v => tx.oneTime(SecretCodec.sha256(v)).exists(!_.used)))
      yield (usable.size,answers,after)
      for
        initialized <- f.artifacts.init(f.identity,InitUpload("later parts",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
        a <- f.artifacts.finish(f.identity,initialized.artifact.id)
        // Six grants, two a call: the unit that ends the credential removes two, the two after it the rest.
        _ <- Vector((1,FaultPoint.Refused,4),(1,FaultPoint.AfterCommit,2),(2,FaultPoint.Refused,2),(2,FaultPoint.AfterCommit,0)).zipWithIndex.traverse_ { case ((skip,point,stored),index) => for
          (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
          actor = Vector(ponygirls.auth.AccountJson.actor(session.credential.userId))
          issued <- accounts.issue(session.secret,s"later-parts-$index",actor)
          bearer <- accounts.bearer(issued.secret).map(_.get)
          ofToken <- granted(bearer,a.id)
          revocation <- failedAt(skip,point)(accounts.revoke(session.secret,issued.token.id,actor))
          revoked <- (accounts.bearer(issued.secret).map(_.isEmpty),left(a.id,ofToken)).tupled
          again <- accounts.revoke(session.secret,issued.token.id,actor).attempt
          removed <- left(a.id,ofToken)
          signedIn <- accounts.browser(session.secret).map(_.get)
          ofSession <- granted(signedIn,a.id)
          signOut <- failedAt(skip,point)(accounts.logout(session.secret))
          ended <- (accounts.browser(session.secret).map(_.isEmpty),left(a.id,ofSession)).tupled
          refusedAgain <- accounts.logout(session.secret).attempt.map(_.left.toOption.map(code))
          // A sign-in that replaces a session: the unit without a derivation, the unit that decides and ends the
          // prior session with the first part, then the later parts, one unit further on than the other two.
          (_,prior) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
          priorIdentity <- accounts.browser(prior.secret).map(_.get)
          ofPrior <- granted(priorIdentity,a.id)
          made <- cats.effect.Deferred[IO,ponygirls.auth.AccountSession]
          (replacingFailure,replacingBegun) <- failedAt(skip+1,point)(SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(prior.secret))).flatMap((_,next) => made.complete(next)))
          replacement <- made.tryGet.map { session => assertEquals((replacingFailure,session.nonEmpty),(Option.empty[Throwable],true),s"sign-in, unit $skip, $point: the replacing sign-in answered with its new session"); session.get }
          replaced <- (accounts.browser(prior.secret).map(_.isEmpty),left(a.id,ofPrior)).tupled
          live <- accounts.browser(replacement.secret).map(_.nonEmpty)
          replacedAgain <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(replacement.secret))).attempt
          _ <- IO {
            val label = s"unit $skip, $point"
            assertEquals((live,replacedAgain.isRight),(true,true),s"sign-in, $label")
            Vector("revocation" -> (revocation,revoked),"sign-out" -> (signOut,ended),"sign-in" -> ((replacingFailure,replacingBegun-1),replaced)).foreach { case (operation,((failure,begun),(credentialEnded,(count,answers)))) =>
              assertEquals((failure,begun,credentialEnded,count),(Option.empty[Throwable],skip+1,true,stored),s"$operation, $label")
              assert(answers.forall(_ == "grant-required") && (stored < 4 || answers.nonEmpty),s"$operation, $label: a grant that is left: $answers")
            }
            assertEquals((again.isRight,removed._1,refusedAgain),(true,0,Option("unauthorized")),label)
          }
        yield () }
        // With no unit failed, a replacing sign-in's later parts run to their end: every grant of the prior session
        // is removed, and those of another credential and of the new session are kept.
        (_,prior) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
        priorIdentity <- accounts.browser(prior.secret).map(_.get)
        ofPrior <- granted(priorIdentity,a.id)
        ofToken <- granted(f.identity,a.id)
        _ <- faults.units
        (_,next) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(prior.secret)))
        begun <- faults.units.map(_.size)
        nextIdentity <- accounts.browser(next.secret).map(_.get)
        ofNext <- granted(nextIdentity,a.id)
        kept <- (left(a.id,ofPrior),left(a.id,ofToken),left(a.id,ofNext)).tupled
        _ <- IO {
          assertEquals(begun,4,"the unit without a derivation, the unit that decides, and two later parts")
          assertEquals((kept._1._1,kept._2,kept._3),(0,(6,Vector.fill(3)("honoured")),(6,Vector.fill(3)("honoured"))))
        }
        // A one-time grant that the credential made and nobody redeemed: three of each credential, two a call. The
        // unit that ends the credential removes two, and the store refuses the unit that would have removed the
        // third. That one is stored, unused and not expired, and its redemption is refused: it asks for the
        // credential, as a fetch with a content grant does. A refused redemption leaves the grant as it was.
        (_,holder) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
        holderActor = Vector(ponygirls.auth.AccountJson.actor(holder.credential.userId))
        unusedToken <- accounts.issue(holder.secret,"unredeemed",holderActor)
        unusedBearer <- accounts.bearer(unusedToken.secret).map(_.get)
        pendingOfToken <- pending(unusedBearer,a.id)
        (revocationFailure,_) <- failedAt(1,FaultPoint.Refused)(accounts.revoke(holder.secret,unusedToken.token.id,holderActor))
        ofRevoked <- (accounts.bearer(unusedToken.secret).map(_.isEmpty),unredeemed(a.id,pendingOfToken)).tupled
        holderIdentity <- accounts.browser(holder.secret).map(_.get)
        pendingOfSession <- pending(holderIdentity,a.id)
        (signOutFailure,_) <- failedAt(1,FaultPoint.Refused)(accounts.logout(holder.secret))
        ofSignedOut <- (accounts.browser(holder.secret).map(_.isEmpty),unredeemed(a.id,pendingOfSession)).tupled
        (_,replacedSession) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
        replacedIdentity <- accounts.browser(replacedSession.secret).map(_.get)
        pendingOfReplaced <- pending(replacedIdentity,a.id)
        (replacementFailure,_) <- failedAt(2,FaultPoint.Refused)(SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(replacedSession.secret))))
        ofReplaced <- (accounts.browser(replacedSession.secret).map(_.isEmpty),unredeemed(a.id,pendingOfReplaced)).tupled
        _ <- IO {
          Vector("revocation" -> (revocationFailure,ofRevoked),"sign-out" -> (signOutFailure,ofSignedOut),"sign-in" -> (replacementFailure,ofReplaced)).foreach { case (operation,(failure,(credentialEnded,grants))) =>
            assertEquals((failure,credentialEnded,grants),(Option.empty[Throwable],true,(1,Vector("grant-invalid"),1)),s"$operation: a one-time grant that nobody redeemed and that is still stored")
          }
        }
      yield ()
  }

  memoryCase("a later part that fails after a credential was ended: a failure of the store, of each class or of the wiring's own failure type, is discarded with one line that says the operation and the failure's code and nothing of the credential; anything else is raised, the credential ended all the same",
    twoACall) { f =>
      val faults = new StoreFaults
      val lines = new java.util.concurrent.ConcurrentLinkedQueue[String]
      // The service as the wiring gives it its word on the store's failures, with the lines kept for the case.
      val accounts = AccountFixture.accounts(faults.metadata(f.metadata),f.auth,manure.plugins.StorageWiring.laterParts(line => { lines.add(line); () }))
      val written: IO[Vector[String]] = IO { val out = lines.toArray(Array.empty[String]).toVector; lines.clear(); out }
      def granted(identity: Identity,id: String): IO[Unit] = (1 to 3).toVector.traverse_(_ => f.artifacts.createGrant(identity,id).flatMap(f.artifacts.redeem(id,_)))
      val signIn = SignInAdmission.run(accounts.login(_,"owner","fixture-password",None)).map(_._2)
      def actor(session: ponygirls.auth.AccountSession) = Vector(ponygirls.auth.AccountJson.actor(session.credential.userId))
      val stores: Vector[(Throwable,String)] = StoreFaults.classes.map(failure => (failure: Throwable) -> failure.failureClass.code) :+
        (new ponygirls.runtime.JdbcFailure("database-unavailable",Some("08006")) -> "jdbc-08006")
      for
        initialized <- f.artifacts.init(f.identity,InitUpload("later lines",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
        a <- f.artifacts.finish(f.identity,initialized.artifact.id)
        _ <- stores.traverse_ { (cause,code) => for
          session <- signIn
          signedIn <- accounts.browser(session.secret).map(_.get)
          _ <- granted(signedIn,a.id)
          _ <- written
          _ <- faults.fail("metadata",cause,FaultPoint.Refused,1)
          out <- accounts.logout(session.secret).attempt
          ended <- accounts.browser(session.secret).map(_.isEmpty)
          said <- written
          _ <- IO {
            assertEquals((out.isRight,ended,said),(true,true,Vector(s"manure warning operation=sign-out later-part=failed code=$code")),code)
            assert(!said.exists(line => line.contains(session.secret) || line.contains(session.credential.tokenId) || line.contains(session.credential.digest)),code)
          }
        yield () }
        // The other two operations that end a credential say their own names.
        session <- signIn
        issued <- accounts.issue(session.secret,"later-lines",actor(session))
        bearer <- accounts.bearer(issued.secret).map(_.get)
        _ <- granted(bearer,a.id)
        _ <- written *> faults.fail("metadata",StoreFaults.unknown,FaultPoint.Refused,1)
        _ <- accounts.revoke(session.secret,issued.token.id,actor(session))
        revocation <- written
        prior <- accounts.browser(session.secret).map(_.get)
        _ <- granted(prior,a.id)
        _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.Refused,2)
        replacing <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",Some(session.secret))).map(_._2)
        replaced <- written
        // A failure that is not the store's is a defect: it is raised, and no line is written for it.
        signedIn <- accounts.browser(replacing.secret).map(_.get)
        _ <- granted(signedIn,a.id)
        defect = new IllegalStateException("a defect in a later part")
        _ <- faults.fail("metadata",defect,FaultPoint.Refused,1)
        raised <- accounts.logout(replacing.secret).attempt
        ended <- accounts.browser(replacing.secret).map(_.isEmpty)
        silent <- written
        _ <- IO {
          assertEquals(revocation,Vector("manure warning operation=token-revocation later-part=failed code=outcome-unknown"))
          assertEquals(replaced,Vector("manure warning operation=sign-in later-part=failed code=outcome-unknown"))
          assertEquals((raised.left.toOption,ended,silent),(Option[Throwable](defect),true,Vector.empty[String]))
        }
      yield ()
  }

final class AccountsMemorySuite extends AccountsContract(Store.Memory)
final class AccountsPostgresSuite extends AccountsContract(Store.Postgres)
