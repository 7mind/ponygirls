package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import scala.util.Using

class MemoryPublicationFenceTest extends PublicationFenceTest with OnMemory
class PostgresPublicationFenceTest extends PublicationFenceTest with OnPostgres {
  import ControlledFixtures.*
  // PostgreSQL only: the library's own schema migrations.
  test("M1: a v1-initialized database holding a Failed job: initialize requeues it, idempotently") {
    val f=new PgFixture(Some(profile)); val schema="retrieval_v1_"+UUID.randomUUID().toString.replace("-","")
    def v1[A](run: Connection => A): A = f.tx { c => Jdbc.exec(c,s"SET LOCAL search_path TO $schema,public"); run(c) }
    f.tx(c => Jdbc.exec(c,s"CREATE SCHEMA $schema"))
    try {
      val index=new PostgresRetrieval("controlled-v1",Some(profile))
      v1 { c =>
        // The state a v1-only initialize left behind, with a job its claim had turned terminal.
        Jdbc.exec(c,"CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
        Using.resource(c.createStatement())(_.execute(Schema.v1))
        Jdbc.exec(c,"INSERT INTO pony_retrieval_migrations VALUES(1,?)",RetrievalChecks.hash(Schema.v1))
        val ns=Jdbc.key(index.namespace); val id=Jdbc.key("one")
        Jdbc.exec(c,"INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,epoch,head_generation) VALUES(?,?,?,?,?,1,?)",ns,id,Jdbc.key("version-1"),RetrievalChecks.hash("[]"),profile.id,"legacy-head")
        Jdbc.exec(c,"INSERT INTO pony_retrieval_jobs(namespace,id,source_id,epoch,profile,run_id,state,attempts) VALUES(?,?,?,1,?,?,'Failed',5)",ns,"legacy-job",id,profile.id,"legacy-run")
      }
      def state: (List[(Int,String)],List[(String,Long)]) = v1 { c =>
        (Jdbc.rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => (r.getInt(1),r.getString(2))),
          Jdbc.rows(c,"SELECT state,fence FROM pony_retrieval_jobs")(r => (r.getString(1),r.getLong(2))))
      }
      v1(PostgresRetrieval.migrate)
      val migrated=state
      assertEquals(migrated,(List(1 -> RetrievalChecks.hash(Schema.v1),2 -> RetrievalChecks.hash(Schema.v2),3 -> RetrievalChecks.hash(Schema.v3),4 -> RetrievalChecks.hash(Schema.v4),5 -> RetrievalChecks.hash(Schema.v5),6 -> RetrievalChecks.hash(Schema.v6),7 -> RetrievalChecks.hash(Schema.v7),8 -> RetrievalChecks.hash(Schema.v8),9 -> RetrievalChecks.hash(Schema.v9),10 -> RetrievalChecks.hash(Schema.v10)),List("Queued" -> 1L)))
      v1(PostgresRetrieval.migrate)
      assertEquals(state,migrated)
      assertEquals(intercept[RetrievalError](v1(index.initialize)).code,"config")
      assertEquals(intercept[RetrievalError](v1(c => index.claim(c,30,Instant.now()))).code,"config")
      // There are no chunks in this legacy fixture: its entire offline rebuild is binding the empty dictionary
      // generation. The old requeued job, its epoch and attempt history survive that conversion.
      val rule=ponygirls.retrieval.lexical.LexicalRule.id
      v1(c => Jdbc.exec(c,"INSERT INTO pony_retrieval_lex_rules(namespace,name,revision,spec_sha256) VALUES(?,?,?,?)",Jdbc.key(index.namespace),rule.name,rule.revision,rule.specSha256))
      v1(index.initialize)
      assertEquals(v1(c => index.claim(c,30,Instant.now())).map(claim => (claim.sourceId,claim.attempt)),Some(("one",6)))
    } finally f.tx(c => Jdbc.exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  // PostgreSQL only: the lease ends while one publication statement runs (a trigger that sleeps), and the rows of the
  // interrupted publication are counted. In memory a call takes no time.
  test("Effectual-GoodCommunication: lease expiry DURING publication restores old generation even when caller catches failure and commits") {
    val f=new PgFixture(Some(profile)); val old=source("one","alpha old",Set("reader")); f.store.put(old); f.store.publishAll()
    val before=f.store.search(query(RetrievalMode.Semantic)).hits.head
    f.store.put(old.copy(version="version-2",chunks=List(InputChunk("new","alpha new",provenance))))
    val claim=f.tx(c => f.index.claim(c,1,Instant.now())).get
    f.tx(c => f.index.accept(c,claim,0,List(List(0.0,1.0,0.0))))
    f.tx { c =>
      Jdbc.exec(c,"CREATE FUNCTION pg_temp.controlled_publication_delay() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM pg_sleep(1.2); RETURN NEW; END $$")
      Jdbc.exec(c,"CREATE TRIGGER controlled_publication_delay BEFORE INSERT ON pony_retrieval_chunks FOR EACH ROW EXECUTE FUNCTION pg_temp.controlled_publication_delay()")
      try {
        assertEquals(intercept[RetrievalError](f.index.publish(c,claim)).code,"stale-claim")
        // The caller intentionally swallows the error and commits this transaction.
        assertEquals(Jdbc.one(c,"SELECT count(*) FROM pony_retrieval_generations WHERE namespace=?",Jdbc.key(f.index.namespace))(_.getInt(1)),Some(1))
      } finally Jdbc.exec(c,"DROP TRIGGER controlled_publication_delay ON pony_retrieval_chunks")
    }
    val after=f.store.search(query(RetrievalMode.Semantic)).hits.head
    assertEquals(after,before)
  }
}
