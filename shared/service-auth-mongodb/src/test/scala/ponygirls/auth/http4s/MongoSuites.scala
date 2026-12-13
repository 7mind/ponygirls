package ponygirls.auth.http4s

import cats.effect.unsafe.IORuntime
import com.mongodb.client.MongoClients
import org.bson.BsonDocument
import ponygirls.auth.{AccountStorage, DeclaredDirectory, DeclaredInstallation, ImperativeSettings}
import ponygirls.auth.mongodb.{MongoAccounts, TestStores}
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}
import scala.util.Using

final class MongoAccountPlaneSuite extends AccountPlaneContract {
  protected def withStorage(body: (AccountStorage, () => Long) => Unit): Unit = TestStores.initialized { (db, store) =>
    Using.resource(MongoClients.create(db.server.uri)) { client =>
      val database = client.getDatabase(db.name)
      val namespace = s"${db.name}.${MongoAccounts.ImperativeUsers}"
      val filter = Doc("ns" -> Doc.text(namespace), "op" -> Doc("$in" -> Doc.texts(Vector("insert", "update", "remove"))))
      // The server counts statements against the imperative user collection, including a same-value replacement.
      database.runCommand(Doc("profile" -> Doc.int(1), "filter" -> filter))
      val profile = database.getCollection("system.profile", classOf[BsonDocument])
      body(TestStores.storage(store, FrozenTime.clock), () => profile.countDocuments(filter))
    }
  }
}

final class MongoServiceCallersSuite extends ServiceCallersContract {
  private given IORuntime = FrozenTime.runtime
  private val Records = "consumer_declared_id"
  private def records(view: ReadUnit): Map[String, Boolean] =
    view.in(Records).all(Query.all).map(Stored(Records, _)).map(row => row.id -> row.flag("removed")).toMap
  private def replace(view: WriteUnit, next: Map[String, Boolean]): Unit = {
    val removed = records(view).keySet.diff(next.keySet)
    val count = removed.size.toLong + next.size
    view.admit(count, count)
    removed.foreach(view.in(Records).delete)
    next.foreach((id, removed) => view.in(Records).put(Doc("_id" -> Doc.text(id), "removed" -> Doc.flag(removed))))
  }
  protected def withBackend(body: Backend => Unit): Unit = TestStores.initialized { (_, store) =>
    store.direct.ensure(Records, Nil)
    val accounts = TestStores.storage(store, FrozenTime.clock)
    body(new Backend {
      val storage: AccountStorage = accounts
      val installation: DeclaredInstallation[ChatSnapshot] = accounts.checked[ChatSnapshot]((view, s) => replace(view, DeclaredIdBinding.next(records(view), s)))
      def recorded(): Map[String, Boolean] = store.read(records)
      def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean =
        store.read(view => MongoAccounts.reading(view, FrozenTime.clock)(_.administrator(settings, declared, userId)))
    })
  }
}
