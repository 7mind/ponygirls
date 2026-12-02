package chronicle

import chronicle.api.*
import java.nio.file.{Files,Path}
import java.util.UUID

/** The operator's count of stored start times outside the domain of search's time rule,
  * scripts/check-start-time-domain.sql (owner decision Q282), run exactly as the operator runs it (psql -f) against the
  * runner's database: emptied, and with starts of every kind planted as the releases before the rule stored them
  * (PostgresStore.ingestLegacy) or, for a text no release admitted, written into the stored row. */
final class StartTimeDomainCheckTest extends munit.FunSuite {
  private val check=Path.of("scripts","check-start-time-domain.sql")
  private final case class Checked(exit: Int,lines: List[String],err: String) {
    def counters: Map[String,String] = lines.map { line => val separator=line.indexOf('|'); line.take(separator) -> line.drop(separator+1) }.toMap
  }
  /** The script as the operator runs it, with a search path that does not reach the service's tables. */
  private def checked(config: Config,options: String="-c search_path=std_nowhere"): Checked = {
    Check(Files.isRegularFile(check),"test",s"missing check $check")
    val psql=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,
      "PGDATABASE"->config.jdbcUrl.drop(config.jdbcUrl.lastIndexOf('/')+1),"PGOPTIONS"->options)
    val ran=CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1","-f",check.toString),sys.env,connection,CheckChild.limit)
    Checked(ran.exit,ran.out.linesIterator.toList,ran.err)
  }
  private val keys=List("STD.database","STD.revisions","STD.revisions.without_projection","STD.revisions.with_start","STD.revisions.outside","STD.revisions.outside.year","STD.revisions.outside.offset",
    "STD.revisions.outside.second_60","STD.revisions.outside.other","STD.heads","STD.heads.with_start","STD.heads.outside","STD.heads.outside.year","STD.heads.outside.offset","STD.heads.outside.second_60",
    "STD.heads.outside.other","STD.published","STD.published.with_start","STD.published.outside","STD.published.outside.year","STD.published.outside.offset","STD.published.outside.second_60",
    "STD.published.outside.other","STD.owners.outside","STD.owners.outside.heads","STD.owners.outside.published","STD.uploads.open.outside","STD.info.revisions.second_60_placed","STD.result")
  private def request(started: Option[String],of: Option[IngestRequest]=None): IngestRequest = {
    val base=Fixtures.snapshot()
    base.copy(source=of.fold(base.source)(_.source),expectedRevision=of.fold(0)(_ => 1),metadata=base.metadata.copy(startedAt=started))
  }

  test("an empty database: every count is 0, the last line is STD.result|complete, exit 0") { PostgresAdapter.database(Fixtures.config()) { store =>
    val ran=checked(store.config)
    assertEquals((ran.exit,ran.lines.map(_.takeWhile(_!='|')),ran.lines.last),(0,keys,"STD.result|complete"),ran.err)
    assertEquals(ran.counters--List("STD.database","STD.result"),keys.filterNot(Set("STD.database","STD.result")).map(_ -> "0").toMap)
  }}

  test("planted starts of every kind are counted once each, by kind, among the revisions, the heads and the published revisions, with their owners and the open upload that declares one; nothing but counts is printed") { PostgresAdapter.database(Fixtures.config()) { store =>
    def published(owner: String,receipt: IngestReceipt): Unit = {
      val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get; assertEquals(claim.sessionId,receipt.sessionId)
      assert(store.archive.publish(claim,List(IndexedChunk(Fragments.split(claim.messages.decoded).head.copy(sessionId=receipt.sessionId),List(1.0,0.0,0.0)))))
    }
    // Inside the domain: a published session, one without a start, and a second 60 that the rule places. Outside it,
    // as the earlier releases stored them: the year 0000 (published; an owner's publications are made before her
    // other ingests here, since a claim takes the job that waits longest), and a year of each sign.
    published("a",store.archive.ingest("a",request(Some("2026-02-03T00:00:00Z"))))
    published("a",store.ingestLegacy("a",request(Some("0000-01-01T00:00:00Z"))))
    // An offset of 16 hours behind, published, and then replaced by a placed head: the publication stays the first
    // revision's, so the published revision and the head of this source differ in what the script counts.
    val replaced=request(Some("2026-01-01T00:00:00-16:00")); published("b",store.ingestLegacy("b",replaced)); store.archive.ingest("b",request(Some("2026-03-01T00:00:00Z"),Some(replaced)))
    store.archive.ingest("a",request(None)); store.archive.ingest("a",request(Some("2026-02-03T23:59:60Z")))
    store.ingestLegacy("a",request(Some("+10000-01-01T00:00:00Z"))); store.ingestLegacy("b",request(Some("-0001-01-01T00:00:00Z")))
    // An offset of 17 hours, a head.
    store.ingestLegacy("a",request(Some("2026-01-01T00:00:00+17:00")))
    // A second 60 with a fraction, published; and a text of two kinds, counted under the first (the year).
    published("c",store.ingestLegacy("c",request(Some("2026-02-03T23:59:60.5Z"))))
    store.ingestLegacy("c",request(Some("0000-01-01T00:00:00+17:00")))
    // Texts that no release admitted, written into stored rows: three the cast reads (a date alone; an unsigned year
    // of five digits and a second 60 that is not 23:59:60, which have an instant's shape and are none) and one it
    // does not.
    List("2026-01-01","10000-01-01T00:00:00Z","2026-01-01T12:34:60Z","not a time").foreach { text =>
      val receipt=store.archive.ingest("a",request(Some("2026-04-01T00:00:00Z")))
      store.db.transaction { c => Sql.exec(c,"UPDATE ch_revision_info SET metadata=jsonb_set(metadata,'{startedAt}',to_jsonb(?::text)) WHERE session_id=? AND revision=?",text,receipt.sessionId,receipt.revision); () }
    }
    // Upload attempts of an earlier release with such a declared start: one open, one whose lease has ended, one aborted.
    val uploads=store.uploads(store.config,UploadPolicy.production)
    val attempts=List.fill(3)(uploads.open("a",UploadFixtures.declaration(UploadFixtures.source(),0,UploadFixtures.header(3),None)).uploadId)
    store.db.transaction { c =>
      attempts.foreach(id => Sql.exec(c,"UPDATE ch_uploads SET declaration=jsonb_set(declaration,'{metadata,startedAt}',to_jsonb(?::text)) WHERE id=?","+10000-01-01T00:00:00Z",id))
      Sql.exec(c,"UPDATE ch_uploads SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?",attempts(1)); ()
    }
    uploads.abort("a",attempts(2))
    val ran=checked(store.config)
    assertEquals((ran.exit,ran.lines.map(_.takeWhile(_!='|')),ran.lines.last),(0,keys,"STD.result|complete"),ran.err)
    assertEquals(ran.counters--List("STD.database","STD.result"),Map(
      "STD.revisions"->"15","STD.revisions.without_projection"->"0","STD.revisions.with_start"->"14","STD.revisions.outside"->"11",
      "STD.revisions.outside.year"->"4","STD.revisions.outside.offset"->"2","STD.revisions.outside.second_60"->"1","STD.revisions.outside.other"->"4",
      "STD.heads"->"14","STD.heads.with_start"->"13","STD.heads.outside"->"10",
      "STD.heads.outside.year"->"4","STD.heads.outside.offset"->"1","STD.heads.outside.second_60"->"1","STD.heads.outside.other"->"4",
      "STD.published"->"4","STD.published.with_start"->"4","STD.published.outside"->"3",
      "STD.published.outside.year"->"1","STD.published.outside.offset"->"1","STD.published.outside.second_60"->"1","STD.published.outside.other"->"0",
      "STD.owners.outside"->"3","STD.owners.outside.heads"->"3","STD.owners.outside.published"->"3",
      "STD.uploads.open.outside"->"1","STD.info.revisions.second_60_placed"->"1"))
    // Counts only: no id of a session or an upload, no owner and no stored start.
    val printed=ran.lines.mkString("\n")
    assert(!"[0-9a-f]{8}-[0-9a-f]{4}-".r.findFirstIn(printed).isDefined && !printed.contains("0000-01-01") && !printed.contains("not a time"),printed)
    assertEquals(ran.lines.filterNot(_.startsWith("STD.database|")).map(_.dropWhile(_!='|').drop(1)).filterNot(value => value.matches("[0-9]+") || value=="complete"),Nil)
    // The same counts whatever the session's search path.
    assertEquals(checked(store.config,"-c search_path=public").counters,ran.counters)
  }}

  test("a database without the service's tables is refused, and nothing is counted: STD.result|refused-missing-objects, exit 3") {
    PostgresAdapter.required()
    val config=Fixtures.config()
    val ran=checked(config.copy(jdbcUrl=config.jdbcUrl.take(config.jdbcUrl.lastIndexOf('/')+1)+"postgres"))
    assertEquals((ran.exit,ran.lines.last),(3,"STD.result|refused-missing-objects"),ran.err)
    assert(ran.lines.head.startsWith("STD.missing|") && ran.lines.size==2,ran.lines.toString)
  }
}
