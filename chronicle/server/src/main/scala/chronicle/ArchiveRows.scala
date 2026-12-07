package chronicle

import chronicle.api.*
import java.time.Instant

/** What the storage port fixes of an archive page (owner decision Q254), stated over the rows a page returns, so that
  * it holds of every backend's answer and can be checked on the answer alone: what a field of an archive expression
  * means ([[holds]]), the order of a session's tags ([[tags]]) and how many of them a row carries ([[shown]]), the key
  * by which a column orders a row ([[key]]), the order of a column-ordered page ([[ordering]]) and where a page
  * continues after a cursor's position ([[after]]). PostgreSQL computes each in SQL (PostgresArchiveIndex); the
  * in-memory index applies this object; ArchiveIndexContract checks every page of both against it, and
  * SearchRulesPostgresTest holds PostgreSQL's answers over generated values to it.
  *
  * One rule is not of the returned row alone (owner decision Q111): a row shows the first [[shownTags]] of its
  * session's tags, while the field `tag:` and the order by Tags are decided by the session's whole list. The order's
  * key is the session's first tag, which every row shows, so [[key]], [[ordering]] and [[after]] hold of a returned
  * row as of the whole one; `tag:` may select a row by a tag the row does not show, so [[holds]] of a tag is exact of
  * a returned row only while the row carries fewer than [[shownTags]] tags: such a row carries all its session has. */
object ArchiveRows {
  private val byFoldThenText: Ordering[(String,String)] = Ordering.Tuple2(using TextOrder.codePoints,TextOrder.codePoints)
  /** The tags of a session: the tags of the head's metadata and, of its published generation, the generated ones, each
    * once as it is stored, ordered by their folds and then by themselves, both by code point (`Tag` before `tag`). A
    * page's field `tag:` and its order by Tags read this whole list; a row carries its start ([[shown]]). */
  def tags(values: Iterable[String]): List[String] = values.toList.distinct.sortBy(tag => (TextFold.fold(tag),tag))(using byFoldThenText)
  /** How many of its session's tags a row carries (owner decision Q111): one value for every backend. */
  val shownTags=32
  /** The tags a row carries of its session's, `all` in the order of [[tags]]: the first [[shownTags]] of them. */
  def shown(all: List[String]): List[String] = all.take(shownTags)

  private def time(row: ArchiveRow): Option[Instant] = row.lastTimestamp.map(Instant.parse)
  /** Whether a row is one a field of an archive expression selects. A text value is compared under the fold
    * ([[TextFold.same]]); the owner and a recorded yolo profile exactly; the status is the state of the head's job as
    * the row shows it, `unscheduled` a head without one; `after` holds from its instant on and `before` up to its
    * instant, both of the row's last timestamp, and neither of a row without one. A value the row does not have (no
    * project, no model) is equal to nothing. A tag is one of the session's tags: `row` is to carry all of them
    * ([[tags]]), as a returned row does that carries fewer than [[shownTags]]. */
  def holds(predicate: ArchivePredicate,row: ArchiveRow): Boolean = {
    val metadata=row.head.metadata
    predicate match {
      case ArchivePredicate.User(user) => row.head.ownerId==user
      case ArchivePredicate.Tag(tag) => row.tags.exists(TextFold.same(_,tag))
      case ArchivePredicate.Project(project) => metadata.project.exists(TextFold.same(_,project))
      case ArchivePredicate.Branch(branch) => metadata.gitBranch.exists(TextFold.same(_,branch))
      case ArchivePredicate.Producer(producer) => TextFold.same(metadata.producer,producer)
      case ArchivePredicate.Model(model) => metadata.model.exists(TextFold.same(_,model))
      case ArchivePredicate.YoloProfile(profile) => RecordedYoloProfile.fromRootId(row.head.source.discoveryRootId).contains(profile)
      case ArchivePredicate.Format(format) => TextFold.same(row.head.source.format.toString,format.toString)
      case ArchivePredicate.Agent(kind) => AgentKind.classify(row.head.source)==kind
      case ArchivePredicate.Status(ArchiveStatus.Unscheduled) => row.headJob.isEmpty
      case ArchivePredicate.Status(status) => row.headJob.exists(_.state.toString==status.toString)
      case ArchivePredicate.After(instant) => time(row).exists(!_.isBefore(instant))
      case ArchivePredicate.Before(instant) => time(row).exists(_.isBefore(instant))
    }
  }

  /** The key of a row under a column, and its text in a cursor. A number is compared as a number; a text by code point
    * ([[TextOrder.codePoints]]). */
  enum Key {
    /** `text`: the decimal text a cursor carries, with the fraction digits the store keeps (nine for a timestamp). */
    case Number(text: String)
    case Text(text: String)
    def text: String
  }
  /** The key by which `sort` orders a row, None for a row that has no value there (its place is after every row that
    * has one, in both directions): the seconds of the last timestamp since the epoch with nine fraction digits, the
    * message count, the fold of the title, the owner, the project, the branch, the producer, the source format or the
    * model, the state of the head's job, the fold of the row's first tag, which is its session's first. */
  def key(sort: ArchiveSort,row: ArchiveRow): Option[Key] = {
    val metadata=row.head.metadata
    def folded(value: Option[String]): Option[Key] = value.map(text => Key.Text(TextFold.fold(text)))
    sort match {
      case ArchiveSort.LastTimestamp => time(row).map(instant => Key.Number(ArchiveProjection.timestampOrder(instant)))
      case ArchiveSort.MessageCount => Some(Key.Number(row.messageCount.toString))
      case ArchiveSort.Title => folded(Some(metadata.title))
      case ArchiveSort.Owner => folded(Some(row.head.ownerId))
      case ArchiveSort.Project => folded(metadata.project)
      case ArchiveSort.Branch => folded(metadata.gitBranch)
      case ArchiveSort.Producer => folded(Some(metadata.producer))
      case ArchiveSort.Format => folded(Some(row.head.source.format.toString))
      case ArchiveSort.Model => folded(metadata.model)
      case ArchiveSort.Status => row.headJob.map(job => Key.Text(job.state.toString))
      case ArchiveSort.Tags => folded(row.tags.headOption)
    }
  }
  /** Whether `sort`'s keys are numbers. */
  def numeric(sort: ArchiveSort): Boolean = sort==ArchiveSort.LastTimestamp || sort==ArchiveSort.MessageCount
  private def compare(numeric: Boolean,left: String,right: String): Int =
    if(numeric) new java.math.BigDecimal(left).compareTo(new java.math.BigDecimal(right)) else TextOrder.codePoints.compare(left,right)
  /** The order of two session ids: by their bytes, which is the order of their texts. */
  private def later(left: java.util.UUID,right: java.util.UUID): Int = left.toString.compareTo(right.toString)

  /** The order of a column-ordered page: by the column's key in `direction`, a row without a key after every row with
    * one in both directions, rows of one key (and the rows without one) by session id ascending. */
  def ordering(sort: ArchiveSort,direction: SortDirection): Ordering[ArchiveRow] = new Ordering[ArchiveRow] {
    def compare(left: ArchiveRow,right: ArchiveRow): Int = {
      val keys=(key(sort,left),key(sort,right)) match {
        case (Some(a),Some(b)) => val ascending=ArchiveRows.compare(numeric(sort),a.text,b.text); if(direction==SortDirection.Asc) ascending else -ascending
        case (Some(_),None) => -1
        case (None,Some(_)) => 1
        case (None,None) => 0
      }
      if(keys!=0) keys else later(left.head.id,right.head.id)
    }
  }
  /** Whether `row` comes after a cursor's position under [[ordering]]: the position is the key text `last` (None: a row
    * without a key) and the session id `id` of the last row of the page before. */
  def after(sort: ArchiveSort,direction: SortDirection,last: Option[String],id: java.util.UUID)(row: ArchiveRow): Boolean = (key(sort,row),last) match {
    case (None,None) => later(row.head.id,id)>0
    case (None,Some(_)) => true
    case (Some(_),None) => false
    case (Some(value),Some(position)) =>
      val ascending=compare(numeric(sort),value.text,position)
      val compared=if(direction==SortDirection.Asc) ascending else -ascending
      compared>0 || (compared==0 && later(row.head.id,id)>0)
  }
}
