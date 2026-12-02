package chronicle.storage.clickhouse

import chronicle.{OwnerTarget, StorageFailure, StorageFailureClass}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row}

/** The declaration of Chronicle's kinds and tables on ClickHouse and the codec of the rows this storage writes: what
  * holds of every kind's keys, whoever fills the kind (ChronicleKinds, ChronicleTables, ChronicleRows). No server. */
final class ClickHouseKindsTest extends munit.FunSuite {
  import ChronicleKinds.*
  /** Texts a component can be: the separator, its escape and the escape's own character, the empty text, texts of which
    * one begins another, and characters beyond ASCII. */
  private val texts = List("a", "ab", "a/b", "a/", "/", "%", "%2F", "%25", "a%2Fb", "", " ", "é", "😀", "a\u0000b")
  private val ids = List(new UUID(0L, 0L), new UUID(0L, 1L), new UUID(-1L, -1L), UUID.fromString("11111111-2222-3333-4444-555555555555"))
  private def numbers(digits: Int): List[Long] = List(0L, 1L, 9L, 10L, 99L, 100L, if (digits == 19) Long.MaxValue else math.pow(10, digits).toLong - 1)
  private def values(part: KeyPart): List[KeyValue] = part match {
    case KeyPart.Text(_) => texts
    case KeyPart.Id(_) => ids
    case KeyPart.Number(_, digits) => numbers(digits)
    case KeyPart.Fixed(fixed) => fixed
  }
  /** Some keys' components of a kind: for each part each of its values once, the other parts at their first value. */
  private def samples(kind: Kind): List[List[KeyValue]] = {
    val first = kind.parts.map(part => values(part).head)
    (first :: kind.parts.indices.toList.flatMap(index => values(kind.parts(index)).tail.map(value => first.updated(index, value)))).distinct
  }
  private def bytes(one: String, other: String): Int = java.util.Arrays.compareUnsigned(one.getBytes(UTF_8), other.getBytes(UTF_8))

  test("every kind of the design is declared once, under a name of its own that begins with ch. and is no kind of the engine, the accounts or the index") {
    assertEquals(All.size, 49)
    assertEquals(All.map(_.name).distinct.size, All.size, s"two kinds under one name: ${All.groupBy(_.name).collect { case (name, kinds) if kinds.size > 1 => name }}")
    All.foreach { kind =>
      assert(kind.name.startsWith(Prefix) && kind.name.length > Prefix.length && kind.name != "commit", kind.name)
      assert(kind.parts.nonEmpty && kind.slice.nonEmpty && kind.replaces.nonEmpty && kind.body.nonEmpty, kind.name)
    }
    assertEquals((LayoutKey, SecurityKey, IndexingKey), ("chronicle", "security", "indexing"))
  }
  test("a text is written as a component without the separator, never empty, and read back as it was; two texts never share a component") {
    texts.foreach { text =>
      val component = Keys.text(text)
      assert(component.nonEmpty && !component.contains(Keys.Separator), s"$text as $component")
      assertEquals(Keys.textOf(component), text)
    }
    assertEquals(texts.map(Keys.text).distinct.size, texts.size)
    List("a/b", "%2", "%zz", "a%").foreach(component => intercept[IllegalArgumentException](Keys.textOf(component)))
  }
  test("of every kind, two keys are equal only when their components are, and the keys under a prefix are exactly those of its components") {
    All.foreach { kind =>
      val all = samples(kind)
      val keys = all.map(components => kind.key(components*))
      assertEquals(keys.distinct.size, all.size, kind.name)
      keys.foreach(key => assert(key.nonEmpty && key.split(Keys.Separator, -1).length == kind.parts.size, s"${kind.name}: $key"))
      for (leading <- 1 until kind.parts.size; of <- all; other <- all) {
        val under = kind.key(other*).startsWith(kind.prefix(of.take(leading)*))
        assertEquals(under, other.take(leading) == of.take(leading), s"${kind.name}: ${kind.key(other*)} under ${kind.prefix(of.take(leading)*)}")
      }
      assertEquals(kind.prefix(), "", kind.name)
    }
  }
  test("a number inside a key orders the keys as the numbers order, by the keys' bytes") {
    val source = ids.head
    val revisions = List(0, 1, 9, 10, 99, 100, 1000000, Int.MaxValue)
    val keys = revisions.map(revision => Rev.key(source, revision))
    assertEquals(keys.sortWith((one, other) => bytes(one, other) < 0), keys)
    assertEquals(Rev.key(source, 7), s"$source/0000000007")
    assertEquals(Att.key(source, Long.MaxValue, 0, 1), s"$source/${Long.MaxValue}/0000000000/0000000001")
    intercept[IllegalArgumentException](Rev.key(source, -1))
    intercept[IllegalArgumentException](Seg.key(source, source, 10000000000L))
  }
  test("a key is built from all components of its kind, each of what its part is written from") {
    intercept[IllegalArgumentException](User.key())
    intercept[IllegalArgumentException](User.key("a", "b"))
    intercept[IllegalArgumentException](User.key(ids.head))
    intercept[IllegalArgumentException](Src.key("not an id"))
    intercept[IllegalArgumentException](Rev.key(ids.head, "1"))
    intercept[IllegalArgumentException](Epoch.key("other"))
    intercept[IllegalArgumentException](User.prefix("a"))
    assertEquals(SrcBy.prefix("a/b"), "a%2Fb/")
    assertEquals(SrcBy.key("a/b", ids.head), s"a%2Fb/${ids.head}")
    assertEquals(SrcBy.page("a")(Some("a/x"), 5), ponygirls.clickhouse.KeyRange("ch.srcby", "a/", Some("a/x"), 5, reverse = false))
  }
  test("the staged tables are declared once each; a store's tables are the fixed ones and one of vectors for each dimension of its spaces") {
    assertEquals(ChronicleTables.Fixed.map(_.name), List("ch_messages", "ch_raw", "ch_records", "ch_fragments", "ch_passages", "ch_spans", "ch_context", "ch_pieces", "ch_values"))
    assertEquals(ChronicleTables.all(List(1024, 3, 1024)).map(_.name), ChronicleTables.Fixed.map(_.name) ++ List("ch_vectors_3", "ch_vectors_1024"))
    assert(ChronicleTables.Pieces.create.contains("INDEX words_text"), "the pieces' words are under the text index")
    assert(ChronicleTables.vectors(3).create.contains("length(embedding) = 3"))
  }
  test("a row is read back as the value it was written from, equal values are written as equal rows, and a typed column repeats what a statement filters by") {
    val users = for (id <- texts; login <- List("login", "a/b", ""); enabled <- List(true, false)) yield StoredUser(id, login, enabled, admin = !enabled, "pbkdf2$\"quoted\"\n")
    users.foreach { user =>
      val row = UserRow.row(user)
      assertEquals(UserRow.value(row), user)
      assertEquals((row.kind, row.key, row.columns), ("ch.user", User.key(user.id), Columns.empty.copy(s1 = user.login)))
      assertEquals(UserRow.row(user.copy()), row)
    }
    for (login <- texts; id <- texts) {
      val row = LoginRow.row(login -> id)
      assertEquals(LoginRow.value(row), login -> id)
      assertEquals((row.kind, row.key, row.body), ("ch.login", Login.key(login), User.key(id)))
    }
    texts.foreach { owner =>
      val row = TargetRow.row(owner -> OwnerTarget("profile/1", 7L))
      assertEquals(TargetRow.value(row), owner -> OwnerTarget("profile/1", 7L))
      assertEquals(row.columns, Columns.empty.copy(s1 = "profile/1", n1 = 7L))
    }
    assertEquals(EpochRow.value(EpochRow.row(SecurityKey, 41L)), 41L)
    assertEquals(EpochRow.row(IndexingKey, 0L), Row("ch.epoch", "indexing", "", Columns.empty))
    assertEquals(LayoutRow.row(LayoutVersion), Row("ch.layout", "chronicle", "1", Columns.empty.copy(n1 = 1L)))
    assertEquals(LayoutRow.version(LayoutRow.row(LayoutVersion)), Some(LayoutVersion))
  }
  test("a user's change is one the security epoch counts when its login, its credential or whether it is enabled differs, and not otherwise") {
    val user = StoredUser("a", "login", enabled = true, admin = false, "credential")
    assert(!user.changes(user) && !user.copy(admin = true).changes(user))
    List(user.copy(login = "other"), user.copy(enabled = false), user.copy(credential = "another")).foreach(changed => assert(changed.changes(user), changed.toString))
    assert(!user.toString.contains("credential"), "a stored user is printed without its credential")
  }
  test("a stored row that cannot be read is a storage failure of the class Fault, and a layout row that is no number of this form is no layout this code knows") {
    val unreadable = List[() => Any](
      () => UserRow.value(Row("ch.user", "a", "{}", Columns.empty)),
      () => UserRow.value(Row("ch.user", "a", "not json", Columns.empty)),
      () => UserRow.value(Row("ch.user", "a/b", UserRow.row(StoredUser("a", "a", true, false, "c")).body, Columns.empty)),
      () => TargetRow.value(Row("ch.target", "a", """{"profile":"p","epoch":"0"}""", Columns.empty)),
      () => LoginRow.value(Row("ch.login", "a", "a/b", Columns.empty)),
      () => EpochRow.value(Row("ch.epoch", "security", "", Columns.empty.copy(n1 = -1L))),
      () => EpochRow.value(Row("ch.epoch", "security", "7", Columns.empty)))
    unreadable.foreach { read =>
      val failure = intercept[StorageFailure](read())
      assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("stored-row")))
    }
    List("", "01", "1/importing", "-1", "one", "1.0", " 1").foreach(body => assertEquals(LayoutRow.version(Row("ch.layout", "chronicle", body, Columns.empty)), None, body))
    assertEquals(LayoutRow.version(Row("ch.layout", "chronicle", "2", Columns.empty)), Some(2))
  }
}
