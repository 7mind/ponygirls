package ponygirls.retrieval.postgres

import java.sql.Connection

/** A v3/v4 head, written using the former columns: never use the new writer to plant pre-migration rows. */
private[postgres] object LegacyLexicalFixture {
  import Jdbc.*
  def plant(c: Connection,namespace: String): Unit = {
    val ns=key(namespace); val id=key("one")
    exec(c,"INSERT INTO pony_retrieval_sources(namespace,id,version,input_digest,target_profile,epoch,head_generation) VALUES(?,?,?,?,?,1,?)",
      ns,id,key("version-1"),"legacy-digest","","legacy-generation")
    exec(c,"INSERT INTO pony_retrieval_head_chunks VALUES(?,?,0,?,?,?,'alpha'::tsvector)",ns,id,key("first"),bytes("alpha"),bytes("[\"metadata\",null,null,null]"))
  }
  def body(c: Connection,namespace: String): String =
    one(c,"SELECT convert_from(body,'UTF8') FROM pony_retrieval_head_chunks WHERE namespace=? AND source_id=?",key(namespace),key("one"))(_.getString(1)).get
}
