package ponygirls.retrieval.postgres

import java.nio.charset.StandardCharsets.UTF_8
import java.sql.Connection
import ponygirls.retrieval.*

private[postgres] object AdmissionRead {
  import Jdbc.*

  // PostgreSQL can seek to the cursor's hash using the leading part of the row comparison.
  // Retain the full bytea comparisons to break hash ties, including all groups of the same account.
  def accountsPlan(ns: String,after: Option[String],limit: Int): RetrievalPlan = {
    AdmissionPage.checkLimit(limit)
    val key=after.map { account => SourceAdmission.checkKey(account); bytes(account) }
    val seek=key.fold("")(_ => " AND (sha256(account),account)>(sha256(?::bytea),?::bytea)")
    RetrievalPlan(s"""SELECT account FROM pony_retrieval_enabled_accounts WHERE namespace=?$seek
      ORDER BY sha256(account),account LIMIT ?""",List[Value](ns)++key.toList.flatMap(raw => List(raw,raw)):+(limit+1))
  }
  def membershipsPlan(ns: String,after: Option[AdmissionEdge],limit: Int): RetrievalPlan = {
    AdmissionPage.checkLimit(limit)
    val keys=after.toList.flatMap { edge =>
      SourceAdmission.checkKey(edge.account); SourceAdmission.checkKey(edge.group)
      val account=bytes(edge.account)
      List(account,account,bytes(edge.group))
    }
    val seek=after.fold("")(_ => " AND (sha256(account),account,group_key)>(sha256(?::bytea),?::bytea,?::bytea)")
    RetrievalPlan(s"""SELECT account,group_key FROM pony_retrieval_memberships WHERE namespace=?$seek
      ORDER BY sha256(account),account,group_key LIMIT ?""",List[Value](ns)++keys:+(limit+1))
  }
  def accounts(c: Connection,ns: String,after: Option[String],limit: Int): AdmissionPage[String] = {
    val plan=accountsPlan(ns,after,limit)
    val candidates=rows(c,plan.sql,plan.args*)(_.getBytes(1))
    AdmissionPage.bounded(candidates.iterator.map(raw => (new String(raw,UTF_8),raw.length)),limit)
  }
  def memberships(c: Connection,ns: String,after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] = {
    val plan=membershipsPlan(ns,after,limit)
    val candidates=rows(c,plan.sql,plan.args*)(r => (r.getBytes(1),r.getBytes(2)))
    AdmissionPage.bounded(candidates.iterator.map { (account,group) =>
      (AdmissionEdge(new String(account,UTF_8),new String(group,UTF_8)),account.length+group.length)
    },limit)
  }
}
