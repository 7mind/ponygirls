package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.retrieval.{EmbeddingSpace, Incarnation, ManifestMode, ManifestPin, ManifestVectorForm, ProjectionAttribute, RetrievalChecks, RetrievalProfile, RetrievalUnit, StageProgress}
import ponygirls.retrieval.postgres.{ManifestTransferReverse as Reverse, ManifestTransferSearch as Library}
import PostgresFrozenTransferSearchNative.*
import PostgresFrozenTransferSearchEvidence.Installed
import PostgresFrozenTransferPublicationSql.Budget as PublicationBudget
import PostgresFrozenTransferPublicationValues.PieceScratch
import PostgresTransferPreparation.RootBorrow

private[chronicle] object PostgresTransferClosureSearch {
  /** Sealing must lend the published preparation of exactly `frozen`, and its held root borrow for Files
    * placement (None for Store). Carried as stored, not verified:
    *  - the `parent_first` and donor digest of a carried append whose donor stage was legitimately collected (the
    *    donor's registry row must still name that donor; the child's own positions and content are proved in full);
    *  - an `installed` flag flipped to true on an abandoned, collected version of a real Chronicle generation: what
    *    survives cannot tell it from a replaced installation. The product reads a historical registry row only when
    *    the same version is begun again (`ManifestWrite.beginAttempt`), where it refuses with a conflict.
    *  - the predecessor a child declares: it is compared with the one Chronicle recorded (`expected_version` and
    *    `carry_parent_pin` of the preparation row that installed it) by VERSION only, and only while that row
    *    survives; the evidence exposes no native token of Chronicle's pin, so the declared token is authenticated by
    *    the registry row of that version alone. The journal row of a replaced publication is prunable at any time
    *    (`PostgresPiecesSweep.seed`, `PostgresPiecesPreparation.removePrunable`) while the index still holds its
    *    stage: then the child's own registry row (installed flag, same token) is the only stored fact that tells it
    *    from abandoned scratch, and a child that declares another installed predecessor whose stage was collected is
    *    not detected. The child's own ranges, parts and pieces are still proved in every case;
    *  - the donor of a retired child of an ENDED epoch: the detached chain deletes registry rows apart from the
    *    stage chain, so a receipted append can outlive its donor's registry row; it is collectable residue.
    * The part set is capped at `MaxParts` distinct parts a namespace; the second form takes a smaller cap. */
  def check(fence: PostgresTransferFence, frozen: Frozen, prepared: PostgresTransferPreparation, root: Option[RootBorrow],
    bounds: Bounds, catalog: IndexProfileCatalog, defaultIndexing: Boolean): IO[Unit] =
    check(fence,frozen,prepared,root,bounds,catalog,defaultIndexing,MaxParts)

  /** The production cap of distinct parts one namespace may hold in the closure's one retained set. Beyond it the
    * closure refuses `Limit` before it certifies anything. A measured limit, not a page: see `PartSetMeasurement`. */
  private[chronicle] val MaxParts = 2000000
  // `PartSetMeasurement` at the cap (13 December, 32 GB heap): 132,506,920 bytes retained for 2,000,000 random ids and
  // 132,343,880 for consecutive ids; the charge `Parts.chargeFor` reserves is 133,204,112 bytes. A first measurement
  // retained 132,507,400 bytes, above the then charge of 132,453,008, so the allowance per page of 4096 parts for
  // object and array headers went from 512 to 2048 bytes.

  /** The same entrance with the cap of the part set as a parameter (1 to `MaxParts`; a larger one is refused `Limit`).
    * `Manifest.Bounds` is shared and frozen, so the cap travels beside it, not inside it. */
  def check(fence: PostgresTransferFence, frozen: Frozen, prepared: PostgresTransferPreparation, root: Option[RootBorrow],
    bounds: Bounds, catalog: IndexProfileCatalog, defaultIndexing: Boolean, partLimit: Int): IO[Unit] =
    IO.defer {
      if (prepared.frozen != frozen) IO.raiseError(TransferFailure(Refusal.SourceChanged))
      else if (partLimit < 1 || partLimit > MaxParts) IO.raiseError(TransferFailure(Refusal.Limit,Some(Kind.IndexPiece)))
      else new Closure(fence,frozen,prepared,root,bounds,catalog,defaultIndexing,partLimit).run
    }

  /** A Patricia trie keeps ids unboxed and takes at most 128 decisions even for intentionally
    * colliding ids. Positive links name leaves; negative links name branch nodes.
    * Pages are allocated on demand; at the cap: 6 longs + 2 ints + 1 byte per leaf,
    * 2 ints + 1 byte per branch, rounded to the page grid (plus arrays and the page table). */
  private[chronicle] final class Parts(limit: Int) {
    private val Grid = 4096
    private final class Leaf {
      val high = new Array[Long](Grid)
      val low = new Array[Long](Grid)
      val originCount = new Array[Int](Grid)
      val marker = new Array[Byte](Grid)
      val best = new Array[Int](Grid)
      val commitments = Array.fill(4)(new Array[Long](Grid))
    }
    private final class Branch {
      val zero = new Array[Int](Grid)
      val one = new Array[Int](Grid)
      val bit = new Array[Byte](Grid)
    }
    /** The allocation charge once `groups` pages of 4096 parts exist: the slab arrays plus 2048 bytes of object and array headers
      * a page. `PartSetMeasurement` shows the retained heap of the full set stays below it. Not a measurement itself. */
    def chargeFor(groups: Int): Long = groups.toLong*(Grid.toLong*(6*java.lang.Long.BYTES+4*java.lang.Integer.BYTES+2)+2048L)+16L*((limit+Grid-1)/Grid)+512L
    private val leaves = new Array[Leaf]((limit+Grid-1)/Grid)
    private val branches = new Array[Branch](leaves.length)
    private var root = 0
    private var size = 0
    private var visited = 0
    private def at(n: Int): Int = (math.abs(n)-1)%Grid
    private def group(n: Int): Int = (math.abs(n)-1)/Grid
    private def leaf(n: Int): Leaf = leaves(group(n))
    private def branch(n: Int): Branch = branches(group(n))
    private def bit(n: Int): Int = branch(n).bit(at(n)).toInt & 0xff
    private def side(high: Long,low: Long,bit: Int): Boolean =
      if (bit < 64) ((high << bit) & Long.MinValue) != 0L else ((low << (bit-64)) & Long.MinValue) != 0L
    private def child(n: Int,right: Boolean): Int = (if (right) branch(n).one else branch(n).zero)(at(n))
    private def link(n: Int,right: Boolean,c: Int): Unit = {
      if (n == 0) root = c
      else (if (right) branch(n).one else branch(n).zero)(at(n)) = c
    }
    private def descend(high: Long,low: Long): Int = {
      var n = root
      while (n < 0) n = child(n,side(high,low,bit(n)))
      n
    }
    private def same(n: Int,high: Long,low: Long): Boolean =
      n != 0 && leaf(n).high(at(n)) == high && leaf(n).low(at(n)) == low
    private def add(high: Long,low: Long,n: Int): Int = {
      if (same(n,high,low)) return n
      if (size == limit) throw TransferFailure(Refusal.Limit,Some(Kind.IndexPiece))
      size += 1
      val t = size
      if (leaves(group(t)) == null) {
        // Both primitive slabs, their headers and the page tables, before either slab is allocated.
        PostgresTransferFrozenBudget.reserve(Kind.IndexPiece,chargeFor(group(t)+1))
        leaves(group(t)) = new Leaf
      }
      leaf(t).high(at(t)) = high; leaf(t).low(at(t)) = low
      if (n == 0) root = t
      else {
        val x = leaf(n).high(at(n)) ^ high
        val y = leaf(n).low(at(n)) ^ low
        val split = if (x != 0L) java.lang.Long.numberOfLeadingZeros(x) else 64+java.lang.Long.numberOfLeadingZeros(y)
        var parent = 0
        var right = false
        var current = root
        while (current < 0 && bit(current) < split) {
          parent = current; right = side(high,low,bit(current)); current = child(current,right)
        }
        val b = 1-t
        if (branches(group(b)) == null) branches(group(b)) = new Branch
        branch(b).bit(at(b)) = split.toByte
        val s = side(high,low,split)
        link(b,s,t); link(b,!s,current); link(parent,right,b)
      }
      t
    }
    private def words(d: String): Array[Long] = Array.tabulate(4)(i => java.lang.Long.parseUnsignedLong(d.substring(i*16,i*16+16),16))
    /** False when a second origin range names the same part. */
    def addRange(id: UUID,first: Int,count: Int,isOrigin: Boolean,commitment: Option[String]): Boolean = {
      val high = id.getMostSignificantBits; val low = id.getLeastSignificantBits
      val n = add(high,low,descend(high,low)); val l = leaf(n); val i = at(n)
      if (isOrigin) {
        if (l.originCount(i) != 0) return false
        l.originCount(i) = count
      }
      // Only a prefix that *also* reaches the physical end has a stored whole-part donor digest.
      if (first == 0) commitment.foreach { d =>
        if (count >= l.best(i)) {
          val bits = words(d)
          if (count > l.best(i)) {
            l.best(i) = count
            (0 until 4).foreach(j => l.commitments(j)(i) = bits(j))
            l.marker(i) = 0
          } else if (!(0 until 4).forall(j => l.commitments(j)(i) == bits(j))) l.marker(i) = 1
        }
      }
      true
    }
    def visit(id: UUID,count: Int,digest: String): Unit = {
      val kind = Kind.IndexPiece
      val high = id.getMostSignificantBits; val low = id.getLeastSignificantBits
      val n = descend(high,low)
      PostgresFrozenTransferRead.requireRead(same(n,high,low),Refusal.MissingLink,kind)
      val l = leaf(n); val i = at(n)
      PostgresFrozenTransferRead.requireRead(l.originCount(i) == 0 || l.originCount(i) == count,Refusal.InvalidDensity,kind)
      if (l.best(i) == count) {
        val bits = words(digest)
        PostgresFrozenTransferRead.requireRead(l.marker(i) == 0 && (0 until 4).forall(j => l.commitments(j)(i) == bits(j)),Refusal.ManifestMismatch,kind)
      }
      visited += 1
    }
    def exhausted: Boolean = visited == size
  }

  private final class Closure(fence: PostgresTransferFence, frozen: Frozen, prepared: PostgresTransferPreparation,
    root: Option[RootBorrow], bounds: Bounds, catalog: IndexProfileCatalog, defaultIndexing: Boolean, partLimit: Int) {
    private val renderer = PostgresTransferDatumRenderer
    private val evidence = new PostgresFrozenTransferSearchEvidence(catalog,defaultIndexing)
    private val publication = new PostgresFrozenTransferPublicationValues(renderer)
    private val width = Reverse.MaxPage
    private def countAdd(a: Long,b: Long): Long = Math.addExact(a,b)
    private def check(ok: Boolean,code: Refusal,k: Kind): Unit = PostgresFrozenTransferRead.requireRead(ok,code,k)
    private def digest(d: String): Boolean = d.matches("[0-9a-f]{64}")
    private def canonicalId(id: String): Boolean = scala.util.Try(UUID.fromString(id)).toOption.exists(_.toString == id)

    private def unit[A](kind: Kind)(f: (Read,Reverse.Reader) => A): IO[A] =
      PostgresTransferClosureRead.checked(fence,frozen,root) { s => boundary(kind) {
        val w = new Read(s,kind,renderer)
        f(w,new Reverse.Reader(s.connection,s.table,w.budget))
      }}

    private type Seek[K,A] = (Reverse.Reader,Option[Reverse.Cursor[K]],Int) => Vector[A]
    private type At[K,A] = A => Reverse.Cursor[K]
    /** Every walk consumes the stored keys, including pages that contribute no evidence, then seeks once more. */
    private def fold[K,A,B](kind: Kind,seek: Seek[K,A],at: At[K,A],initial: B)
      (step: (Read,B,A) => B): IO[B] = {
      def loop(after: Option[Reverse.Cursor[K]],before: B): IO[B] = unit(kind) { (w,r) =>
        val page = seek(r,after,width)
        (page.lastOption.map(at),page.foldLeft(before)((b,a) => step(w,b,a)))
      }.flatMap { (next,b) => next.fold(IO.pure(b))(n => loop(Some(n),b)) }
      loop(None,initial)
    }

    /** One admitted buffer per sorted stream. A prefetched but unconsumed key is never a continuation. */
    private final class Stream[K,A](kind: Kind,seek: Seek[K,A],at: At[K,A]) {
      private var after = Option.empty[Reverse.Cursor[K]]
      private var page = Vector.empty[A]
      private var offset = 0
      private var end = false
      def peek: IO[Option[A]] = IO.defer {
        if (offset < page.size) IO.pure(Some(page(offset)))
        else if (end) IO.pure(None)
        else {
          page = Vector.empty; offset = 0
          unit(kind)((_,r) => seek(r,after,width)).flatMap { p =>
            page = p; end = p.isEmpty
            IO.pure(p.headOption)
          }
        }
      }
      def next: IO[Option[A]] = peek.map { row => row.foreach { a => after = Some(at(a)); offset += 1 }; row }
    }

    private def reverse(w: Read): Reverse.Reader = new Reverse.Reader(w.s.connection,w.s.table,w.budget)

    private def stage(w: Read,ns: String,token: String): Library.Stage = {
      w.orders(Library.Stages -> Vector("namespace","token"))
      w.need(w.lib.stage(ns,token))
    }
    private def life(w: Read,ns: String,id: UUID): Incarnation = {
      w.orders(Library.Lives -> Vector("namespace","source_id"))
      w.lib.life(ns,id)
    }
    private def address(w: Read,ns: String,token: String,n: Int): Option[Library.Address] = {
      w.orders(Library.Ranges -> Vector("namespace","token","first"),Library.Parts -> Vector("namespace","part"))
      w.lib.address(ns,token,n)
    }

    private def bindStage(w: Read,reverse: Reverse.Reader,ns: String,row: Reverse.Stage): Boolean = {
      val p = stage(w,ns,row.at.key)
      val s = p.spec
      val source = w.need(w.source(row.source))
      val current = life(w,ns,source.id)
      val h = w.head(ns,source.id)
      val isHead = h.exists(_.pin.id == p.token)
      w.orders(Library.Rules -> Vector("namespace"))
      w.check(s.source == source.id.toString && s.incarnation.epoch == row.epoch && s.incarnation.live &&
        row.epoch <= current.epoch && (row.retired || current == s.incarnation || row.epoch < current.epoch) &&
        s.owners == Set(source.owner) && s.admissionOwner.contains(source.owner) && s.rule == w.lib.rule(ns) &&
        s.description.namespace == ns && s.description.source == s.source && s.description.incarnation == s.incarnation &&
        p.root == row.root && p.parent == row.parent && p.retired == row.retired && p.sealedVersion == row.sealedVersion &&
        p.appended == row.appended && p.checked == row.checked && canonicalId(p.token) && canonicalId(p.root),Refusal.MissingLink)
      w.check(if (ns == heads) s.mode == ManifestMode.WordsOnly && s.version.toIntOption.exists(n => n > 0 && n <= source.revision)
        else s.mode.isInstanceOf[ManifestMode.Vectors],Refusal.ManifestMismatch)
      w.check(s.chunkCount >= 0 && s.chunkCount <= RetrievalUnit.MaxManifestPieces &&
        p.checked.next >= 0 && p.checked.next <= p.appended.next && p.appended.next <= s.chunkCount &&
        digest(p.checked.digest) && digest(p.appended.digest) && digest(s.contentDigest) &&
        (p.checked.next != 0 || p.checked == StageProgress.Empty) && (p.appended.next != 0 || p.appended == StageProgress.Empty) &&
        (!p.sealedVersion || (p.parent.isEmpty && p.checked == p.appended && p.appended == StageProgress(s.chunkCount,s.contentDigest))),Refusal.InvalidDensity)
      w.check(p.parent == s.parent.map(_.id).filter(_ => !p.sealedVersion),Refusal.MissingLink)
      p.parent.foreach { token =>
        val donor = stage(w,ns,token)
        w.check(token != p.token && donor.sealedVersion && donor.spec.source == s.source && donor.spec.incarnation == s.incarnation &&
          donor.spec.owners == s.owners && donor.spec.admissionOwner == s.admissionOwner && donor.mode == p.mode && donor.spec.rule == s.rule &&
          s.parent.exists(_.version == donor.spec.version) && s.expected.exists(_.pin.id == token),Refusal.MissingLink)
        // A pin excludes collection of the donor's prefix. Its independently walked suffix
        // must therefore begin at zero, even if the donor is retired and this child carries nothing yet.
        w.check(donor.appended.next == 0 || reverse.rangeAt(ns,token,0).exists(_.at.key == 0),Refusal.MissingLink)
      }
      s.replaces.foreach { old =>
        w.check(old.namespace == ns && old.source == s.source && old.incarnation == s.incarnation &&
          old.version == s.version && old.id != p.token && canonicalId(old.id),Refusal.MissingLink)
        w.lib.stage(ns,old.id).foreach { prior =>
          w.check(prior.retired && prior.spec.source == s.source && prior.spec.incarnation == s.incarnation &&
            prior.spec.version == s.version,Refusal.MissingLink)
        }
      }
      w.orders(Library.Descriptions -> Vector("namespace","root"))
      val d = w.lib.description(ns,p.root)
      w.check(d.forall(x => x.source == source.id && x.epoch == row.epoch) &&
        (d.nonEmpty || row.retired && !isHead),Refusal.MissingLink)
      // The draft is found by its request key: the stage's token must name the request that backs this very root.
      if (d.nonEmpty) w.check(reverse.requestKey(ns,p.root).contains(Some(RetrievalChecks.hash(s.description.request))),Refusal.MissingLink)
      if (isHead) { evidence.atHead(w,ns,h.get); () }
      val refreshed = isHead && h.exists(_.root != p.root)
      w.check(d.forall(!_.retired) || row.retired || row.epoch < current.epoch || refreshed,Refusal.MissingLink)
      val ownsActiveRoot = d.exists(!_.retired)
      w.check(!ownsActiveRoot || !row.retired,Refusal.MissingLink)
      ownsActiveRoot
    }

    private def bindVersion(w: Read,ns: String,row: Reverse.Version): Boolean = {
      val (_,epoch,key) = row.at.key
      val source = w.need(w.source(row.source))
      val current = life(w,ns,source.id)
      w.check(epoch >= 0 && epoch <= current.epoch && canonicalId(row.latest),Refusal.MissingLink)
      // A version binding is the stage's nine-member binding or, for a restore, that binding with the held
      // publication. Which one it is comes from the stage's own restore binding, never from the array's shape.
      val raw = UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(row.binding.toArray)).toString
      val json = w.need(io.circe.parser.parse(raw).toOption.flatMap(_.asArray),Refusal.InvalidRecord)
      val wrapped = json.size == 2
      val b = if (wrapped) w.need(json.head.asArray,Refusal.InvalidRecord) else json
      w.check((wrapped || json.size == 9) && b.size == 9 && b.head.asString.exists(v => RetrievalChecks.hash(v) == key),Refusal.ManifestMismatch)
      val version = w.need(b.head.asString,Refusal.InvalidRecord)
      w.orders(Library.Rules -> Vector("namespace"))
      val rule = w.lib.rule(ns)
      w.check(b(1).asString.contains(rule.name) && b(2).asNumber.flatMap(_.toInt).contains(rule.revision) &&
        b(3).asString.contains(rule.specSha256) && b(5).asNumber.flatMap(_.toInt).exists(n => n >= 0 && n <= RetrievalUnit.MaxManifestPieces) &&
        b(6).asString.exists(digest) && b(7).asArray.exists(_.map(_.asString) == Vector(Some(source.owner))) &&
        b(8).asString.contains(source.owner),Refusal.ManifestMismatch)
      if (ns == heads) w.check(version.toIntOption.exists(n => n > 0 && n <= source.revision && n.toString == version) && b(4).isNull,Refusal.ManifestMismatch)
      else {
        val name = version.split("\\.",-1)
        w.check(name.length == 2 && canonicalId(name(0)) && digest(name(1)) && b(4).asArray.exists(_.size == 3),Refusal.ManifestMismatch)
        // A scratch attempt can lose its generation; a surviving candidate cannot name another source.
        w.check(w.generation(UUID.fromString(name(0))).forall(_.session == source.id),Refusal.MissingLink)
      }
      // The held publication of a restore binding: its shape, and the facts it shares with the target.
      def heldShape(held: Vector[io.circe.Json],stored: ManifestMode): Boolean = {
        import io.circe.Json
        val expectedMode = stored match {
          case ManifestMode.WordsOnly => Json.Null
          case ManifestMode.Vectors(profile,form) => Json.arr(profile.space.json,Json.fromString(profile.policy),Json.fromString(form.toString))
        }
        held.size == 12 && held(0).isString && held(1).isString && held(2).isNumber &&
          held(3).asArray.exists(pin => pin.size == 2 && pin.forall(_.isString)) &&
          held(4) == b(7) && held(5) == b(8) && held(6) == b(1) && held(7) == b(2) && held(8) == b(3) &&
          held(9) == expectedMode && held(10).asNumber.flatMap(_.toInt).exists(n => n >= 0 && n <= RetrievalUnit.MaxManifestPieces) &&
          held(11).asString.exists(digest)
      }
      val h = w.head(ns,source.id)
      val liveVersion = h.filter(x => x.incarnation.epoch == epoch && RetrievalChecks.hash(x.pin.version) == key)
      if (ns == pieces && row.installed && current == Incarnation(epoch,true) && source.published.exists(g => version.startsWith(s"$g.")))
        w.check(h.nonEmpty,Refusal.MissingLink)
      w.check(liveVersion.forall(x => row.installed && x.pin.id == row.latest && !wrapped),Refusal.MissingLink)
      w.orders(Library.Stages -> Vector("namespace","token"))
      val present = w.lib.stage(ns,row.latest)
      if (present.isEmpty) {
        // The serving head's own version always has its stage. Any other registry row that names a
        // collected stage is history, and only a stored fact outside the row explains it.
        w.check(liveVersion.isEmpty,Refusal.MissingLink)
        w.check(!wrapped || json(1).asArray.exists(_.size == 12),Refusal.ManifestMismatch)
        if (ns == pieces && row.installed) {
          val pin = ManifestPin(version,row.latest)
          val successor = h.flatMap(x => w.lib.stage(ns,x.pin.id)).exists(_.spec.expected.exists(_.pin == pin))
          val candidate = UUID.fromString(version.takeWhile(_ != '.'))
          w.check(epoch < current.epoch || successor ||
            !source.tombstone && w.generation(candidate).exists(_.session == source.id),Refusal.MissingLink)
        }
      }
      present.exists { p =>
        val s = p.spec
        val mode = s.mode match {
          case ManifestMode.WordsOnly => io.circe.Json.Null
          case ManifestMode.Vectors(profile,form) => io.circe.Json.arr(profile.space.json,io.circe.Json.fromString(profile.policy),io.circe.Json.fromString(form.toString))
        }
        import io.circe.Json.{fromInt,fromString,fromValues}
        val expected = Vector(fromString(s.version),fromString(s.rule.name),fromInt(s.rule.revision),fromString(s.rule.specSha256),
          mode,fromInt(s.chunkCount),fromString(s.contentDigest),fromValues(s.owners.toVector.sorted.map(fromString)),s.admissionOwner.fold(io.circe.Json.Null)(fromString))
        val restore = w.need(reverse(w).restoreBound(ns,row.latest),Refusal.MissingLink)
        w.check(s.source == source.id.toString && s.incarnation.epoch == epoch && b == expected &&
          (!row.installed || p.sealedVersion && (p.retired || liveVersion.nonEmpty || epoch < current.epoch)),Refusal.ManifestMismatch)
        w.check(if (restore) wrapped && heldShape(json(1).asArray.get,p.mode) else !wrapped,Refusal.ManifestMismatch)
        !p.retired
      }
    }

    private final case class RangeCut(seen: Boolean, end: Int, verified: Long)
    private def cuts(ns: String,p: Reverse.Stage,allowCleanup: Boolean): IO[Long] = {
      val kind = Kind.IndexPiece
      val seek: Seek[Int,Reverse.Range[Int]] = (r,a,n) => r.rangesForToken(ns,p.at.key,a,n)
      fold(kind,seek,_.at,RangeCut(false,0,0)) { (w,prev,r) =>
        val first = r.at.key
        val end = first.toLong+r.count
        w.check(first >= 0 && (prev.seen && first == prev.end || !prev.seen && (first == 0 || allowCleanup)) &&
          r.count > 0 && end <= p.appended.next && (p.checked.next <= first || p.checked.next >= end),Refusal.InvalidDensity)
        if (end == p.appended.next) w.check(r.endDigest == p.appended.digest,Refusal.ManifestMismatch)
        if (end == p.checked.next) w.check(r.endDigest == p.checked.digest,Refusal.ManifestMismatch)
        RangeCut(true,end.toInt,countAdd(prev.verified,if (end <= p.checked.next) r.count.toLong else 0L))
      }.map { last =>
        check(if (last.seen) last.end == p.appended.next else allowCleanup || p.appended.next == 0,Refusal.InvalidDensity,kind)
        last.verified
      }
    }

    private final case class StageTotals(verified: Long,latest: Long,assigned: Long)
    private def stageCuts(ns: String): IO[StageTotals] = {
      val kind = Kind.IndexInstallation
      val stages = new Stream[String,Reverse.Stage](kind,_.stages(ns,_,_),_.at)
      def loop(total: StageTotals): IO[StageTotals] = stages.next.flatMap {
        case None => IO.pure(total)
        case Some(p) =>
          unit(kind)((w,r) => bindStage(w,r,ns,p)).flatMap { ownsActiveRoot =>
            // An unretired description that the stage names requires the converse assignment edge.
            cuts(ns,p,p.retired).flatMap(n => loop(StageTotals(countAdd(total.verified,n),
              countAdd(total.latest,if (p.retired) 0L else 1L),countAdd(total.assigned,if (ownsActiveRoot) 1L else 0L))))
          }
      }
      loop(StageTotals(0L,0L,0L))
    }

    private def ranges(ns: String,parts: Parts): IO[Unit] = {
      val kind = Kind.IndexPiece
      val seek: Seek[Reverse.PositionKey,Reverse.Range[Reverse.PositionKey]] = _.ranges(ns,_,_)
      fold(kind,seek,_.at,()) { (w,_,r) =>
        val (token,first) = r.at.key
        val p = stage(w,ns,token)
        val end = first.toLong+r.count
        w.check(first >= 0 && r.count > 0 && end <= p.appended.next && r.partFirst >= 0 && canonicalId(r.part) &&
          digest(r.endDigest) && r.carryDigest.forall(digest),Refusal.InvalidDensity)
        val a = w.need(address(w,ns,token,first),Refusal.InvalidDensity)
        w.check(a == Library.Address(r.part,r.partFirst,first,r.count),Refusal.InvalidDensity)
        if (r.carryDigest.isEmpty) {
          val origin = UUID.nameUUIDFromBytes(s"$token:$first".getBytes(UTF_8)).toString
          w.check(r.partFirst == 0 && r.part == origin,Refusal.ManifestMismatch)
        } else w.check(p.spec.parent.nonEmpty,Refusal.MissingLink)
        // At the child's logical zero the end commitment and the carry commitment cover the same slots from Empty.
        if (first == 0) r.carryDigest.foreach(d => w.check(d == r.endDigest,Refusal.ManifestMismatch))
        w.check(parts.addRange(UUID.fromString(r.part),r.partFirst,r.count,r.carryDigest.isEmpty,
          r.carryDigest.orElse(Option.when(first == 0)(r.endDigest))),Refusal.Duplicate)
      }
    }

    private def verification(ns: String,total: Long): IO[Unit] = {
      val kind = Kind.IndexPiece
      val seek: Seek[Reverse.PositionKey,Reverse.Verification[Reverse.PositionKey]] = _.verified(ns,_,_)
      fold(kind,seek,_.at,0L) { (w,n,row) =>
        val (token,slot) = row.at.key
        w.orders(Library.Verified -> Vector("namespace","token","chunk_id"))
        w.check(slot >= 0 && slot < stage(w,ns,token).checked.next,Refusal.InvalidDensity)
        val a = w.need(address(w,ns,token,slot),Refusal.InvalidDensity)
        w.orders(Library.Pieces -> Vector("namespace","part","slot"))
        w.check(w.lib.chunkId(ns,a).contains(row.id),Refusal.InvalidDensity)
        countAdd(n,1L)
      }.map(n => check(n == total,Refusal.InvalidDensity,kind))
    }

    private def partsAndPieces(ns: String,ledger: Parts): IO[Unit] = {
      val kind = Kind.IndexPiece
      val pieces = new Stream[Reverse.PositionKey,Reverse.Piece](kind,_.pieces(ns,_,_),_.at)
      def slots(p: Reverse.Part,slot: Int): IO[Unit] = if (slot == p.count) IO.unit
        else pieces.next.flatMap { row =>
          check(row.exists(x => x.at.key == (p.at.key,slot) && x.id.nonEmpty && x.tieOrdinal.forall(n => x.legacyTie && n >= 0)),Refusal.InvalidDensity,kind)
          slots(p,slot+1)
        }
      def page(after: Option[Reverse.Cursor[String]]): IO[Unit] = unit(kind)((_,r) => r.parts(ns,after,width)).flatMap { ps =>
        if (ps.isEmpty) pieces.next.map(x => check(x.isEmpty && ledger.exhausted,Refusal.InvalidDensity,kind))
        else {
          ps.foreach { p =>
            check(p.count > 0 && digest(p.digest) && canonicalId(p.at.key),Refusal.InvalidDensity,kind)
            ledger.visit(UUID.fromString(p.at.key),p.count,p.digest)
          }
          ps.traverse_(p => slots(p,0)) *> IO.defer(page(Some(ps.last.at)))
        }
      }
      page(None)
    }

    private def wasInstalled(w: Read,ns: String,p: Library.Stage): Boolean = {
      val source = UUID.fromString(p.spec.source)
      w.head(ns,source) match {
        case Some(h) if h.pin.id == p.token => evidence.atHead(w,ns,h).stage == p
        case _ if ns == pieces =>
          val candidate = p.spec.version.takeWhile(_ != '.')
          canonicalId(candidate) && evidence.latest(w,source,UUID.fromString(candidate)).exists { a =>
            a.stage.contains(p.token) && a.installed.contains(p.token) && a.binding.indexed.exists(v =>
              v.version == p.spec.version && v.life == IndexLife(p.spec.incarnation.epoch,true))
          }
        case _ => false
      }
    }

    private def carried(ns: String): IO[Unit] = {
      val kind = Kind.IndexPiece
      val appends = new Stream[Reverse.PositionKey,Reverse.CarriedAppend](kind,_.carriedAppends(ns,_,_),_.at)
      val ranges = new Stream[Reverse.PositionKey,Reverse.Range[Reverse.PositionKey]](kind,_.ranges(ns,_,_),_.at)
      final case class Active(receipt: Reverse.CarriedAppend,next: Int,end: Int)
      def verify(a: Active,r: Reverse.Range[Reverse.PositionKey]): IO[Option[Active]] = unit(kind) { (w,reverse) =>
        val (token,first) = r.at.key
        val receipt = a.receipt
        val p = stage(w,ns,token)
        val donor = w.need(p.spec.parent)
        val end = first.toLong+r.count
        w.check(first == a.next && r.carryDigest.nonEmpty && end <= a.end && a.end <= p.appended.next &&
          (end != a.end || r.endDigest == receipt.endDigest),Refusal.InvalidDensity)
        w.check(ns == pieces && donor.id != token && p.spec.expected.exists(_.pin == donor),Refusal.MissingLink)
        val owner = UUID.fromString(p.spec.source)
        // Chronicle's own record of this child's predecessor, where the preparation row that installed it survives.
        // Only its version is exposed (the evidence drops the native token); the token is the registry's below.
        val candidate = p.spec.version.takeWhile(_ != '.')
        if (canonicalId(candidate)) evidence.latest(w,owner,UUID.fromString(candidate))
          .filter(a => a.stage.contains(p.token) && a.installed.contains(p.token)).foreach { a =>
            w.check(a.binding.indexed.exists(i => i.expected.exists(_.version == donor.version) && i.carryParent.exists(_.version == donor.version)),
              Refusal.ManifestMismatch)
          }
        val from = Math.toIntExact(receipt.parentFirst.toLong+first-receipt.at.key._2)
        val donorStage = w.lib.stage(ns,donor.id)
        val available = donorStage.flatMap { d =>
          w.check(d.spec.version == donor.version && d.spec.source == p.spec.source && d.spec.incarnation == p.spec.incarnation &&
            d.mode == p.mode && d.spec.rule == p.spec.rule && d.sealedVersion && from.toLong+r.count <= d.appended.next,Refusal.MissingLink)
          reverse.rangeAt(ns,donor.id,from).orElse {
            w.check(d.retired,Refusal.MissingLink)
            None
          }
        }
        // A missing donor after legal retirement cannot identify the original offset, even if another
        // slot once had identical payload. The child's own slot/part/publication proof still applies.
        available match {
          case Some(old) =>
            val expectedEnd = math.min(old.at.key.toLong+old.count,receipt.parentFirst.toLong+receipt.count)
            w.check(old.part == r.part && old.partFirst.toLong+from-old.at.key == r.partFirst &&
              from.toLong+r.count == expectedEnd,Refusal.ManifestMismatch)
            if (from == old.at.key && r.count == old.count)
              old.carryDigest.foreach(d => w.check(r.carryDigest.contains(d),Refusal.ManifestMismatch))
          case None =>
            w.check(p.sealedVersion && p.parent.isEmpty,Refusal.MissingLink)
            if (p.spec.incarnation.epoch < life(w,ns,owner).epoch) {
              // An ended epoch: its collector chains run apart. The detached chain (retire, descriptions, then one
              // registry row a turn) never waits for the stage chain (one range a turn), so a retired child can keep
              // a receipted append after its donor's registry row is gone. That is collectable residue; the child's
              // own ranges, parts and pieces are proved as for every stage.
              w.check(p.retired,Refusal.MissingLink)
            } else {
              // The donor is history only if the registry still records, for the declared predecessor version of
              // this source and epoch, exactly this donor as the installed stage. A pin that names any other
              // token (even in both copies of the spec) leaves a surviving mapping unchecked and refuses.
              val registry = reverse.versionAt(ns,owner,p.spec.incarnation.epoch,donor.version)
              w.check(registry.exists(x => x.latest == donor.id && x.installed),Refusal.MissingLink)
              // The child itself was installed: serving head, Chronicle's receipt, or (the journal row of a
              // replaced publication is prunable at any time) the registry's own installed flag for its token.
              val own = reverse.versionAt(ns,owner,p.spec.incarnation.epoch,p.spec.version).exists(x => x.latest == p.token && x.installed)
              w.check(!w.head(ns,owner).exists(_.pin.id == donor.id) && (own || wasInstalled(w,ns,p)),Refusal.MissingLink)
            }
        }
        Option.when(end < a.end)(a.copy(next=end.toInt))
      }
      // `lost` is true while the surviving ranges of one stage, from its first surviving range on, are carried
      // ranges without a receipt. Collection deletes a stage's ranges from the lowest first and each carried
      // receipt with the first range of its append, so only the unbroken start of a retired stage's surviving
      // suffix, and never a range at logical zero, can be the rest of an append whose start was collected.
      def loop(active: Option[Active],previous: Option[String],lost: Boolean): IO[Unit] = ranges.next.flatMap {
        case None => appends.peek.map(a => check(active.isEmpty && a.isEmpty,Refusal.MissingLink,kind))
        case Some(r) =>
          val token = r.at.key._1
          active match {
            case Some(a) =>
              check(a.receipt.at.key._1 == token,Refusal.InvalidDensity,kind)
              verify(a,r).flatMap(next => loop(next,Some(token),false))
            case None => appends.peek.flatMap {
              case Some(a) if a.at.key == r.at.key =>
                val first = r.at.key._2
                val end = first.toLong+a.count
                check(first >= 0 && a.count > 0 && end <= RetrievalUnit.MaxManifestPieces &&
                  a.parentFirst >= 0 && a.parentFirst.toLong+a.count <= RetrievalUnit.MaxManifestPieces && digest(a.endDigest),Refusal.InvalidDensity,kind)
                appends.next *> verify(Active(a,first,end.toInt),r).flatMap(next => loop(next,Some(token),false))
              case _ if r.carryDigest.nonEmpty =>
                val atStart = !previous.contains(token)
                unit(kind)((w,_) => w.check(stage(w,ns,token).retired && (if (atStart) r.at.key._2 > 0 else lost),Refusal.MissingLink)) *>
                  IO.defer(loop(None,Some(token),true))
              case _ => IO.defer(loop(None,Some(token),false))
            }
          }
      }
      loop(None,None,false)
    }

    private def descriptions(ns: String,assigned: Long): IO[Unit] = {
      val kind = Kind.IndexInstallation
      val d = new Stream[String,Reverse.Description](kind,_.descriptions(ns,_,_),_.at)
      val pages = new Stream[Reverse.PositionKey,Reverse.PairPage](kind,_.pairPages(ns,_,_),_.at)
      val pairs = new Stream[Reverse.PositionKey,Reverse.Pair](kind,_.pairs(ns,_,_),_.at)
      def take(root: String,next: Int,end: Int,last: Option[ProjectionAttribute]): IO[Option[ProjectionAttribute]] =
        if (next == end) IO.pure(last) else pairs.next.flatMap { row =>
          check(row.exists(x => x.at.key == (root,next) && last.forall(ProjectionAttribute.ordering.lt(_,x.value))),Refusal.InvalidDensity,kind)
          take(root,next+1,end,row.map(_.value))
        }
      def page(row: Reverse.Description,previous: Option[Int],last: Option[ProjectionAttribute]): IO[Unit] = pages.peek.flatMap {
        case Some(p) if p.at.key._1 == row.at.key =>
          val first = p.at.key._2
          val end = first.toLong+p.count
          check(!row.drained && first >= 0 && p.count > 0 && end <= row.appended &&
            previous.fold(row.retired || first == 0)(_ == first),Refusal.InvalidDensity,kind)
          pages.next *> take(row.at.key,first,end.toInt,last).flatMap(x => page(row,Some(end.toInt),x))
        case _ => IO(check(previous.fold(row.retired || row.appended == 0)(_ == row.appended),Refusal.InvalidDensity,kind))
      }
      def loop(bound: Long): IO[Unit] = d.next.flatMap {
        case None => (pages.next,pairs.next).mapN { (p,a) =>
          check(p.isEmpty && a.isEmpty && bound == assigned,Refusal.MissingLink,kind)
        }
        case Some(row) => unit(kind) { (w,_) =>
          val src = w.need(w.source(row.source))
          val actualLife = life(w,ns,src.id)
          w.check(canonicalId(row.at.key) && row.epoch >= 0 && row.epoch <= actualLife.epoch &&
            row.appended >= 0 && row.appended <= row.count && (!row.drained || row.retired && row.assigned.isEmpty),Refusal.InvalidDensity)
          w.head(ns,row.source).filter(_.root == row.at.key).foreach { head =>
            val p = stage(w,ns,head.pin.id)
            w.check(!row.retired && !row.drained && row.appended == row.count &&
              (if (p.root == row.at.key) row.assigned.contains(p.token) else row.assigned.isEmpty),Refusal.MissingLink)
          }
          row.assigned.foreach { token =>
            w.orders(Library.Stages -> Vector("namespace","token"))
            val stage = w.lib.stage(ns,token)
            w.check(stage.fold(row.retired)(p => p.root == row.at.key && p.spec.source == row.source.toString && p.spec.incarnation.epoch == row.epoch),Refusal.MissingLink)
          }
          if (!row.retired && row.assigned.nonEmpty) 1L else 0L
        }.flatMap { n =>
          // Each counted root points to one actual stage that names that same root. No stage can
          // satisfy a second root. Equality thus proves inclusion in the other direction as well.
          page(row,None,None) *> IO.defer(loop(countAdd(bound,n)))
        }
      }
      loop(0L)
    }

    private val RegistryProfiles = "ch_index_profiles"
    private val RegistrySpaces = "ch_embedding_spaces"
    private def profile(w: Read,g: Generation,found: ManifestMode): Unit = {
      w.orders(RegistryProfiles -> Vector("profile"),RegistrySpaces -> Vector("id"))
      val (space,policy) = w.need(w.sized(s"FROM ONLY ${w.s.table(RegistryProfiles)} WHERE profile=?",
        List(g.profile),1,s"(${w.len("embedding_space")}+${w.len("policy")})*8","embedding_space,policy") { r =>
        (r.getString(1),r.getString(2))
      }.headOption)
      w.check(chronicle.IndexPolicy.values.exists(_.toString == policy),Refusal.MissingLink)
      val tail = s"FROM ONLY ${w.s.table(RegistrySpaces)} WHERE id=?"
      val doc = PostgresFrozenTransferRead.Query(s"SELECT descriptor $tail",List(space))
      w.budget.visit(3)
      val admitted = renderer.admit(w.s,w.kind,doc)
      val n = admitted.nativeCharge
      w.budget.allocate(n.storedBytes + n.expandedBytes*24 + n.textBytes*8)
      val expected = RetrievalProfile(EmbeddingSpace.verified(space,admitted.prove().json),SessionProjection.retrievalPolicy)
      val form = w.need(w.one(s"SELECT vector_form $tail",space) { r => r.getString(1) }) match {
        case StoredVector.Piece.form => ManifestVectorForm.Float32
        case StoredVector.Text.form => ManifestVectorForm.Float16
        case _ => throw TransferFailure(Refusal.InvalidRecord,Some(w.kind))
      }
      w.check(found == ManifestMode.Vectors(expected,form),Refusal.ManifestMismatch)
    }

    private def installation(w: Read,ns: String,i: Installed): Record.IndexInstallation = {
      val found = evidence.installation(w,i)._1
      i.g.foreach(g => profile(w,g,i.stage.mode))
      w.check(if (ns == heads) w.headProjection(i.source).chunks.size == i.head.count
        else i.g.exists(w.publicationCount(_) == i.head.count),Refusal.InvalidDensity)
      found
    }

    /** B21: compare the ordered native pairs even when preparation carries a digest of those same rows.
      * Expected fixed fields come from the revision; the generated tags advance in their own native order. */
    private def publishedPairs(ns: String): IO[Unit] = {
      val kind = Kind.IndexInstallation
      val h = new Stream[String,Reverse.Head](kind,_.heads(ns,_,_),_.at)
      def verify(source: UUID,ordinal: Int,fixedAt: Int,tagAfter: Option[String]): IO[Unit] = unit(kind) { (w,_) =>
        val i = evidence.atHead(w,ns,w.need(w.head(ns,source)))
        val d = evidence.description(w,i)
        val projection = Option.when(ns == heads)(w.headProjection(i.source))
        // Chronicle writes every PIECES description with one header: eligible, unarchived, no expiry, no audience.
        if (projection.isEmpty) w.check(d.eligible && !d.archived && d.expiry.isEmpty && d.audience.isEmpty,Refusal.ManifestMismatch)
        projection.foreach { p =>
          w.check(d.eligible == p.eligible && d.archived == p.archived && d.expiry == p.expiresAt.map(_.value) &&
            d.audience.toSet == p.audience && d.audience.distinct.size == d.audience.size,Refusal.ManifestMismatch)
        }
        val fixed = projection.map(_.attributes).getOrElse {
          val g = w.need(i.g)
          SessionProjection.publishedAttributes(SessionProjection.Publication(g.id,g.revision,None,w.metadata(g.session,g.revision),Nil))
        }.distinct.sorted(using ProjectionAttribute.ordering)
        val tag = i.g.flatMap { g =>
          val (table,parent,_) = w.tagRelation(g)
          w.orders(table -> Vector(parent,"tag"))
          w.tags(g,tagAfter,1).headOption.map(t => t.value -> SessionProjection.Keys.publishedTag.pair(t.value))
        }
        val f = fixed.lift(fixedAt)
        val (expected,consumeFixed,consumeTag) = (f,tag.map(_._2)) match {
          case (Some(a),Some(b)) =>
            val order = ProjectionAttribute.ordering.compare(a,b)
            (Some(if (order <= 0) a else b),order <= 0,order >= 0)
          case (a,b) => (a.orElse(b),a.nonEmpty,b.nonEmpty)
        }
        w.orders(Library.Pairs -> Vector("namespace","root","ordinal"))
        val actual = w.lib.pairs(ns,d.root,ordinal,1)
        w.check(actual == expected.toVector.map(ordinal -> _),Refusal.ManifestMismatch)
        w.check(if (expected.isEmpty) ordinal == d.count else ordinal < d.count,Refusal.InvalidDensity)
        Option.when(expected.nonEmpty)((ordinal+1,fixedAt+(if (consumeFixed) 1 else 0),if (consumeTag) tag.map(_._1) else tagAfter))
      }.flatMap {
        case None => IO.unit
        case Some((n,f,t)) => verify(source,n,f,t)
      }
      def loop: IO[Unit] = h.next.flatMap {
        case None => IO.unit
        case Some(x) => verify(x.source,0,0,None) *> IO.defer(loop)
      }
      loop
    }

    private def headsAndLives(ns: String): IO[(Long,Long)] = {
      val h: Seek[String,Reverse.Head] = _.heads(ns,_,_)
      val l: Seek[String,Reverse.Life] = _.lives(ns,_,_)
      fold(Kind.IndexExpectation,l,_.at,()) { (w,_,row) =>
        val s = w.need(w.source(row.source))
        val got = row.incarnation
        w.check(got == life(w,ns,s.id) && got.epoch >= 0 && (!s.tombstone || !got.live),Refusal.MissingLink)
        // Creation writes live; a purge writes not-live only after it advanced the epoch. A stored row equal to the never-seen sentinel is no absence.
        w.check(got != Incarnation.Initial,Refusal.ManifestMismatch)
      } *> {
        // The page of heads only names its sources; each installation is read in its own checked unit with its own budget.
        val stream = new Stream[String,Reverse.Head](Kind.IndexInstallation,h,_.at)
        def loop(counts: (Long,Long)): IO[(Long,Long)] = stream.next.flatMap {
          case None => IO.pure(counts)
          case Some(row) => unit(Kind.IndexInstallation) { (w,_) =>
            val native = w.need(w.head(ns,row.source))
            w.check(native.incarnation.epoch == row.epoch,Refusal.ManifestMismatch)
            installation(w,ns,evidence.atHead(w,ns,native))
            native.count.toLong
          }.flatMap(n => loop((countAdd(counts._1,1L),countAdd(counts._2,n))))
        }
        loop(0L -> 0L)
      }
    }

    private def sourceCounts: IO[(Long,Long)] = {
      def go(after: Option[UUID],ex: Long,om: Long): IO[(Long,Long)] = unit(Kind.IndexExpectation) { (w,_) =>
        w.orders(Sources -> Vector("id"))
        w.sources(after,1).headOption.map { source =>
          val h = w.head(heads,source.id)
          val p = w.head(pieces,source.id)
          val hasRevision = !source.tombstone && w.revisionExists(source)
          w.check(h.nonEmpty == hasRevision,Refusal.MissingLink)
          val ordinary = if (source.tombstone) None else evidence.omission(w,source)
          val expectations = Vector(heads -> h,pieces -> p).count((n,x) => evidence.expectation(w,n,source,x).nonEmpty)
          // The converse of the installation census: a current publication whose latest preparation is installed
          // has its serving head at exactly that pin, version and life. A sealed but never installed preparation
          // (no receipt) and an actual detach (an omission receipt) leave no installed receipt to require.
          if (!source.tombstone) source.published.foreach { id =>
            val g = w.need(w.generation(id))
            w.check(g.session == source.id,Refusal.MissingLink)
            evidence.latest(w,source.id,g.id).foreach { a =>
              a.installed.foreach { token =>
                val index = w.need(a.binding.indexed,Refusal.InvalidRecord)
                w.check(p.exists(x => x.pin == ManifestPin(index.version,token) && x.incarnation == Incarnation(index.life.epoch,index.life.live)),Refusal.MissingLink)
              }
            }
          }
          (source.id,countAdd(ex,expectations.toLong),countAdd(om,ordinary.size.toLong))
        }
      }.flatMap {
        case Some((id,e,o)) => go(Some(id),e,o)
        case None => IO.pure(ex -> om)
      }
      go(None,0L,0L)
    }

    private val AdmissionWindows = 16
    private def memberId(w: Read,s: String): UUID = {
      w.check(canonicalId(s),Refusal.InvalidRecord)
      UUID.fromString(s)
    }
    private def admissionKind(member: Boolean): Kind = if (member) Kind.AdmissionMember else Kind.AdmissionAccount
    private def checkHeap(w: Read,r: Reverse.Reader,member: Boolean,heap: Reverse.Heap): Unit =
      w.check(r.captureAdmissionHeap(member) == heap,Refusal.SourceChanged)
    private def nativeAdmission(ns: String,member: Boolean,heap: Reverse.Heap): IO[Long] = {
      val kind = admissionKind(member)
      def go(after: Option[Reverse.PhysicalCursor],count: Long): IO[Long] = unit(kind) { (w,r) =>
        checkHeap(w,r,member,heap)
        var cursor = after
        var eof = false
        var total = count
        var i = 0
        while (i < AdmissionWindows && !eof) {
          val p = r.admissions(ns,member,heap,cursor,width)
          p.rows.foreach { row =>
            val account = w.need(row.account)
            if (member) w.check(w.groupMember(account,memberId(w,w.need(row.group))),Refusal.MissingLink)
            else w.check(row.group.isEmpty && w.ownerEnabled(account),Refusal.MissingLink)
            total = countAdd(total,1L)
          }
          cursor = Some(p.through); eof = p.eof; i += 1
        }
        (cursor,eof,total)
      }.flatMap { (at,eof,n) => if (eof) IO.pure(n) else go(at,n) }
      go(None,0L)
    }
    private def directoryAdmission(member: Boolean): IO[Long] = {
      val kind = admissionKind(member)
      def walk[K](read: (Read,Option[K]) => Vector[(K,Boolean)]): IO[Long] = {
        def go(after: Option[K],n: Long): IO[Long] = unit(kind) { (w,_) =>
          val page = read(w,after)
          (page.lastOption.map(_._1),countAdd(n,page.count(_._2).toLong))
        }.flatMap { (next,total) => next.fold(IO.pure(total))(x => go(Some(x),total)) }
        go(None,0L)
      }
      if (member) walk[(UUID,String)] { (w,after) =>
        w.orders(Members -> Vector("group_id","user_id"))
        w.directoryMembers(after,width).map(_ -> true)
      }
      else walk[String] { (w,after) =>
        w.orders(Users -> Vector("id"))
        w.directoryAccounts(after,width)
      }
    }
    private def admission(member: Boolean): IO[Reverse.Heap] = {
      val kind = admissionKind(member)
      for {
        heap <- unit(kind)((_,r) => r.captureAdmissionHeap(member))
        expected <- directoryAdmission(member)
        native <- namespaces.traverse(ns => nativeAdmission(ns,member,heap))
        _ <- native.traverse_(n => IO(check(n == expected,Refusal.MissingLink,kind)))
        // Preparation independently admits an exact native tuple for every directory key and namespace.
        // Its strict keyset gives injectivity at that grain; matching the physical count thus excludes
        // same-key duplicates as well as extra authorized keys, even if the native exclusion index is lost.
        _ <- preparedRecords(kind,Math.multiplyExact(expected,namespaces.size.toLong))
      } yield heap
    }

    private def comparePrepared(w: Read,row: Record): Unit = row match {
      case e: Record.IndexExpectation =>
        val s = w.need(w.source(e.session))
        w.check(evidence.expectation(w,e.namespace,s,w.head(e.namespace,e.session)).exists(_._1 == e),Refusal.ManifestMismatch)
      case o: Record.IndexOmission =>
        w.check(evidence.omission(w,w.need(w.source(o.session))).contains(o),Refusal.ManifestMismatch)
      case r: Record.IndexInstallation =>
        val i = evidence.atHead(w,r.id.namespace,w.need(w.head(r.id.namespace,r.id.session)))
        w.check(installation(w,r.id.namespace,i) == r,Refusal.ManifestMismatch)
      case r: Record.IndexPiece =>
        val ns = r.installation.namespace
        val i = evidence.atHead(w,ns,w.need(w.head(ns,r.installation.session)))
        w.check(evidence.piece(w,i,r.slot)._1 == r,Refusal.ManifestMismatch)
        r.piece.foreach { id =>
          val budget = new PublicationBudget(Kind.Piece,PostgresFrozenTransferRead.NativeBytes)
          val native = publication.batchPieceGroup(w.s,Vector(id),budget,new PieceScratch).headOption.map(_._1)
          val (bits,legacy) = native match {
            case Some(p: Record.Piece) =>
              w.check(p.id == id,Refusal.ManifestMismatch)
              p.vector -> p.legacySearch
            case None =>
              val k = Key(Kind.Piece,Vector(Part.Id(id.origin),Part.Num(id.ordinal),Part.Id(id.id)))
              w.orders(Chunks -> Vector("id"))
              val q = PostgresFrozenTransferRead.Query(s"SELECT value FROM ONLY ${w.s.table(Chunks)} WHERE id=?",List(id.id))
              val payload = publication.semantic(w.s,k,ValueField.Payload,q,budget)
              publication.pieceEvidence(w.s,k,id,payload,budget)
            case _ => throw TransferFailure(Refusal.InvalidRecord,Some(Kind.Piece))
          }
          w.check(r.vector == bits && (!r.legacyTie || i.g.exists(_.id != id.origin) && legacy.exists(_.rank == r.rank)),Refusal.ManifestMismatch)
        }
      case a: Record.AdmissionAccount => w.check(namespaces.contains(a.namespace) && w.ownerEnabled(a.account),Refusal.MissingLink)
      case a: Record.AdmissionMember => w.check(namespaces.contains(a.namespace) && w.groupMember(a.account,memberId(w,a.group)),Refusal.MissingLink)
      case _ => w.check(false,Refusal.InvalidRecord)
    }
    private def preparedRecords(kind: Kind,count: Long): IO[Unit] = {
      def go(after: Option[Cursor],seen: Long): IO[Unit] = prepared.page(kind,after,bounds).flatMap { p =>
        val n = countAdd(seen,p.records.size.toLong)
        check(n <= count,Refusal.ManifestMismatch,kind)
        p.records.traverse_(row => unit(kind)((w,_) => comparePrepared(w,row))) *> (p.next match {
          case Some(c) => IO.defer(go(Some(c),n))
          case None => IO(check(n == count,Refusal.MissingLink,kind))
        })
      }
      go(None,0L)
    }

    private def namespace(ns: String): IO[(Long,Long)] = {
      val seek: Seek[Reverse.VersionKey,Reverse.Version] = (r,a,n) => r.versions(ns,a,n)
      for {
        ledger <- IO(new Parts(partLimit))
        _ <- ranges(ns,ledger)
        _ <- partsAndPieces(ns,ledger)
        v <- stageCuts(ns)
        _ <- verification(ns,v.verified)
        _ <- carried(ns)
        _ <- descriptions(ns,v.assigned)
        _ <- publishedPairs(ns)
        latest <- fold(Kind.IndexInstallation,seek,_.at,0L)((w,n,row) => countAdd(n,if (bindVersion(w,ns,row)) 1L else 0L))
        _ <- IO(check(latest == v.latest,Refusal.MissingLink,Kind.IndexInstallation))
        found <- headsAndLives(ns)
      } yield found
    }

    def run: IO[Unit] = for {
      _ <- unit(Kind.IndexInstallation)((_,_) => ()) *> prepared.requireUnchanged
      native <- namespaces.traverse(namespace)
      sources <- sourceCounts
      _ <- preparedRecords(Kind.IndexExpectation,sources._1) *> preparedRecords(Kind.IndexOmission,sources._2)
      _ <- preparedRecords(Kind.IndexInstallation,native.map(_._1).sum) *> preparedRecords(Kind.IndexPiece,native.map(_._2).sum)
      accounts <- admission(false)
      members <- admission(true)
      _ <- prepared.requireUnchanged
      _ <- unit(Kind.AdmissionAccount) { (w,r) =>
        checkHeap(w,r,false,accounts)
        checkHeap(w,r,true,members)
      }
    } yield ()
  }
}
