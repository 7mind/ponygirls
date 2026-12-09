package chronicle.storage.clickhouse

import chronicle.{StorageFailure, StorageFailureClass}
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreference, IndexingService}
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, Row, SnapshotTable}

private[clickhouse] object OwnerAccess {
  import ChronicleKinds.{Member, MemberOf, User}
  private val service = IndexingService.Chronicle
  def preference(owner: String): (String, String) =
    IndexingPreferenceLayout.Kind -> (IndexingPreferenceLayout.prefix(service) + IndexingPreferenceLayout.key(owner))
  def indexing(row: Option[Row], policy: IndexingPolicy): Ingest.Indexing = {
    def invalid: Nothing = throw StorageFailure(StorageFailureClass.Fault, Some("stored-row"), new IllegalStateException("invalid stored indexing preference"))
    def choice(text: String): IndexingChoice = text match {
      case "inherit" => IndexingChoice.Inherit
      case "enabled" => IndexingChoice.Enable
      case "disabled" => IndexingChoice.Disable
      case _ => invalid
    }
    val value = row.fold(IndexingPreference.inherited) { row =>
      val c = row.columns
      if (c.n1 < 0L) invalid
      IndexingPreference(choice(c.s1), choice(c.s2), c.n1)
    }
    Ingest.Indexing(value.enabled(policy), value.epoch)
  }
  def indexing(view: ReadView, owner: String, policy: IndexingPolicy): Ingest.Indexing = {
    val (kind, key) = preference(owner)
    indexing(view.get(kind, key), policy)
  }
  def preferences(view: ReadView, owners: Vector[String], policy: IndexingPolicy): Map[String, Ingest.Indexing] =
    owners.grouped(ReadLimits.MaxKeys).flatMap(group => group.zip(Reads.all(view, group.map(preference)).rows.map(indexing(_, policy)))).toMap

  def preferenceRows(beyond: Option[String]): ponygirls.clickhouse.KeyRange =
    ponygirls.clickhouse.KeyRange(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(service), beyond, Users.PageRows, reverse = false)
  def byPreference(view: ReadView, first: Vector[Row], policy: IndexingPolicy): String => Ingest.Indexing = {
    val preferences = Iterator.iterate(first)(last => if (last.size < Users.PageRows) Vector.empty else view.range(preferenceRows(Some(last.last.key))))
      .takeWhile(_.nonEmpty).flatten.map(row => row.key -> indexing(Some(row), policy)).toMap
    owner => preferences.getOrElse(preference(owner)._2, indexing(None, policy))
  }

  def groups(view: ReadView, user: String, first: Vector[Row]): Iterator[UUID] =
    paged(view, MemberOf, user, first).map(row => Stored.id(MemberOf, Stored.parts(MemberOf, row.key)(1)))
  def firstGroups(reader: String): ponygirls.clickhouse.KeyRange = MemberOf.page(reader)(None, Users.PageRows)
  private def paged(view: ReadView, kind: Kind, prefix: KeyValue, first: Vector[Row]): Iterator[Row] =
    Iterator.iterate(first)(last => if (last.size < Users.PageRows) Vector.empty else view.range(kind.page(prefix)(Some(last.last.key), Users.PageRows)))
      .takeWhile(_.nonEmpty).flatten
  def readable(view: ReadView, reader: String, first: Vector[Row]): Vector[String] = {
    val peers = groups(view, reader, first).iterator.flatMap { group =>
      paged(view, Member, group, view.range(Member.page(group)(None, Users.PageRows))).map(row => Stored.text(Member, Stored.parts(Member, row.key)(1)))
    }.filterNot(_ == reader).toVector.distinct
    reader +: peers.grouped(ReadLimits.MaxKeys).flatMap(group => Reads.all(view, group.map(user => User.name -> User.key(user))).rows.flatten
      .map(UserRow.value).filter(_.enabled).map(_.id)).toVector
  }
  def canRead(view: ReadView, reader: String, owner: String, first: Vector[Row]): Boolean = reader == owner || {
    first.nonEmpty && Users.get(view, owner).exists(_.enabled) && groups(view, reader, first)
      .exists(group => view.get(Member.name, Member.key(group, owner)).nonEmpty)
  }

  /** Admission as a relation, not a list of request parameters. The owner-only path still prunes by its prefix. */
  final case class Relation(reader: String, shared: Boolean, own: Ingest.Indexing, policy: IndexingPolicy) {
    def table(alias: String, kind: Kind): SnapshotTable = SnapshotTable(alias, kind.name, if (shared) "" else kind.prefix(reader))
    def encoded(key: String): String = s"splitByChar('/', $key)[1]"
    def raw(key: String): String = s"if($key = '%', '', replaceAll(replaceAll($key, '%2F', '/'), '%25', '%'))"
    private val readerKey = "{reader_key:String}"
    private val membership = s"($readerKey = key OR key IN (SELECT splitByChar('/', key)[2] FROM acl_members WHERE splitByChar('/', key)[1] IN (SELECT splitByChar('/', key)[2] FROM acl_groups)))"
    def parameters: List[(String, Parameter)] = if (!shared) Nil else List("reader_key" -> Parameter.Text(Keys.text(reader)))
    def tables(indexed: Boolean): List[SnapshotTable] = if (!shared) Nil else List(
      SnapshotTable("acl_groups", MemberOf.name, MemberOf.prefix(reader)), SnapshotTable("acl_members", Member.name, ""),
      SnapshotTable("acl_users", User.name, "")) ++ Option.when(indexed)(SnapshotTable("acl_preferences", IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(service)))
    def admission(key: String, indexed: Boolean): String =
      if (!shared) { if (!indexed || own.allowed) "1" else "0" }
      else {
        val preference = preferenceKey("key")
        val opposite = if (policy.defaultEnabled) "0" else "1"
        val condition = if (!indexed) "" else s" AND $preference ${if (policy.defaultEnabled) "NOT " else ""}IN (SELECT key FROM acl_preferences WHERE (${IndexingPreferenceLayout.Enabled}) = $opposite)"
        s"${encoded(key)} IN (SELECT key FROM acl_users WHERE JSONExtractBool(body, 'enabled') AND $membership$condition)"
      }
    private def preferenceKey(encoded: String): String = s"concat('${IndexingPreferenceLayout.prefix(service)}', lower(hex(SHA256(${raw(encoded)}))))"
    def preferenceEpoch(key: String): String = preferenceKey(encoded(key))
  }
}
