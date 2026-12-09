package ponygirls.mongodb

import com.mongodb.client.model.{Filters, Indexes, Updates}
import org.bson.BsonDocument
import ponygirls.storage.{StorageFailure, StorageFailureClass}

class MongoAttemptSuite extends ServerSuite {
  private object Refused extends RuntimeException
  private def row(id: String, n: Int): BsonDocument = Doc("_id" -> Doc.text(id), "n" -> Doc.int(n))
  private def rows(unit: ReadUnit): Vector[BsonDocument] = unit.in("t").all(Query.all.sorted(Indexes.ascending("_id")))
  private val original = Vector(row("a", 1).append("extra", Doc.texts(List("kept"))), row("b", 2))
  private val all = Filters.empty()
  private def id(key: String) = Filters.eq("_id", key)

  private def refused(name: String)(write: Writes => Unit)(during: Writes => Unit): Unit = database.test(name) { db =>
    val store = db.store()
    store.write { unit =>
      val view = unit.in("t") // a view obtained before the attempt participates too
      view.insertAll(original)
      val answer = unit.attempt[Int] { write(view); during(unit.in("t")); throw Refused } { case Refused => assertEquals(rows(unit), original); 19 }
      assertEquals(answer, 19)
      view.insert(row("later", 3))
    }
    assertEquals(store.read(rows), original :+ row("later", 3))
  }
  refused("insert undoes the inserted id, independent of the caller's mutable BSON") { view =>
    val key = Doc("part" -> Doc.bytes(Array[Byte](1, 2)))
    view.insert(Doc("_id" -> key)); key.getBinary("part").getData()(0) = 9
  }(view => assertEquals(view.count(all, None), 3L))
  refused("insertAll undoes every inserted document")(_.insertAll(List(row("c", 3), row("d", 4))))(view => assertEquals(view.count(all, None), 4L))
  refused("put undoes replacements and creations") { view => view.put(row("a", 3)); view.put(row("c", 4)) } { view =>
    assertEquals(view.get("a"), Some(row("a", 3))); assertEquals(view.get("c"), Some(row("c", 4)))
  }
  refused("update undoes exactly the selected document") { view => assert(view.update(all, Updates.inc("n", 10))); assert(!view.update(id("none"), Updates.inc("n", 10))) } { view =>
    assertEquals(view.count(Filters.gt("n", 10), None), 1L)
  }
  refused("updateAll undoes all matches even when the update leaves its filter true") { view =>
    assertEquals(view.updateAll(all, Updates.inc("n", 10)), 2L); assertEquals(view.updateAll(id("none"), Updates.inc("n", 10)), 0L)
  }(view => assertEquals(view.all(Query.all.sorted(Indexes.ascending("_id"))).map(_.getInt32("n").getValue), Vector(11, 12)))
  refused("upsert undoes a change, an explicit id and a server-generated id") { view =>
    view.upsert(id("b"), Updates.set("n", 3)); view.upsert(id("c"), Updates.set("n", 4)); view.upsert(Filters.eq("n", 5), Updates.set("extra", true))
  } { view =>
    assertEquals(view.get("b"), Some(row("b", 3))); assertEquals(view.get("c"), Some(row("c", 4))); assert(view.first(Query(Filters.eq("n", 5))).get.get("_id").isObjectId)
  }
  refused("updated returns the changed document but restores its previous fields") { view =>
    assertEquals(view.updated(id("a"), Updates.unset("extra")), Some(row("a", 1))); assertEquals(view.updated(id("none"), Updates.unset("extra")), None)
  }(view => assertEquals(view.get("a"), Some(row("a", 1))))
  refused("delete restores the document it deleted") { view => assert(view.delete("b")); assert(!view.delete("none")) }(view => assertEquals(view.get("b"), None))
  refused("deleteAll restores every selected document") { view => assertEquals(view.deleteAll(all), 2L); assertEquals(view.deleteAll(all), 0L) }(view => assertEquals(view.count(all, None), 0L))

  database.test("undo reverses interleaved writes across collections, freeing a unique key for the refusal's own write") { db =>
    val store = db.store(); store.direct.ensure("t", Seq(Index("unique_n", Indexes.ascending("n"), true)))
    store.write { unit =>
      unit.in("t").insert(row("a", 1))
      unit.attempt[Unit] {
        unit.in("t").put(row("a", 2)); unit.in("t").insert(row("b", 1)); unit.in("u").insert(row("b", 2)); unit.in("t").delete("a"); unit.in("t").insert(row("a", 3)); throw Refused
      } { case Refused =>
        assertEquals(rows(unit), Vector(row("a", 1))); assertEquals(unit.in("u").get("b"), None); unit.in("t").insert(row("c", 2))
      }
    }
    assertEquals(store.read(rows), Vector(row("a", 1), row("c", 2)))
  }

  database.test("inner refusal undoes only the inner writes; keeping or propagating from an inner step leaves its writes for outer undo") { db =>
    val store = db.store()
    store.write { unit =>
      val view = unit.in("t")
      assertEquals(unit.attempt { view.insert(row("a", 1)); unit.attempt[Int] { view.put(row("a", 2)); throw Refused } { case Refused => 7 } }(PartialFunction.empty), 7)
      unit.attempt[Unit] {
        unit.attempt(view.put(row("a", 3)))(PartialFunction.empty)
        unit.attempt[Unit] { view.insert(row("b", 4)); throw Refused }(PartialFunction.empty)
      } { case Refused => assertEquals(rows(unit), Vector(row("a", 1))) }
    }
    assertEquals(store.read(rows), Vector(row("a", 1)))
  }

  database.test("a committed step whose only write was undone still moves the head") { db =>
    val store = db.store(); val other = db.store()
    store.write { unit =>
      unit.attempt[Unit] { unit.in("t").insert(row("a", 1)); throw Refused } { case Refused => () }
      assert(unit.wrote)
    }
    assertEquals(other.read(unit => (unit.head, rows(unit))), (1L, Vector.empty[BsonDocument]))
  }

  database.test("a failure nobody named aborts the whole unit") { db =>
    val store = db.store()
    val failure = intercept[IllegalArgumentException] { store.write { unit =>
      unit.in("t").insert(row("a", 1)); unit.attempt[Unit] { unit.in("t").insert(row("b", 2)); throw new IllegalArgumentException("unnamed") } { case Refused => () }
    } }
    assertEquals(failure.getMessage, "unnamed"); assertEquals(store.read(rows), Vector.empty)
  }

  database.test("a caller can name its own argument errors, never the runtime's") { db =>
    val store = db.store()
    val error = intercept[IllegalArgumentException] { store.write { unit =>
      assertEquals(unit.attempt[Int](throw new IllegalArgumentException("domain")) { case _: IllegalArgumentException => 1 }, 1)
      unit.attempt[Unit] { unit.in("t").insert(row("a", 1)); unit.in(MongoStore.StoreCollection); () } { case _ => fail("runtime error treated as refusal") }
    } }
    assert(error.getMessage.contains("store's own collection")); assertEquals(store.read(_.head), 0L)
  }

  database.test("updateAll keeps positional matches and visits ids of different BSON types once each") { db =>
    val store = db.store()
    val docs = Vector(Doc.int(1), Doc.text("$field"), Doc("part" -> Doc.int(2))).map(key => Doc("_id" -> key, "items" -> Doc.array(List(Doc.int(0), Doc.int(1)))))
    store.write { unit =>
      val view = unit.in("t"); view.insertAll(docs)
      unit.attempt[Unit] {
        assertEquals(view.updateAll(Filters.eq("items", 1), Updates.set("items.$", 2)), docs.size.toLong)
        assertEquals(view.count(Filters.eq("items.1", 2), None), docs.size.toLong); throw Refused
      } { case Refused => () }
    }
    assertEquals(store.read(rows), docs)
  }

  database.test("a server write conflict inside an attempt bypasses even a catch-all refusal") { db =>
    val store = db.store(); val other = db.store(); store.write(_.in("t").insert(row("a", 1)))
    var handled = false
    val failure = intercept[StorageFailure] { store.write { unit =>
      assertEquals(unit.in("t").get("a"), Some(row("a", 1))); other.write(_.in("t").put(row("a", 2)))
      unit.attempt { unit.in("t").insert(row("b", 3)); unit.in("t").put(row("a", 4)) } { case _ => handled = true }
    } }
    assert(!handled); assertEquals(failure.failureClass, StorageFailureClass.ConflictWithWriter); assertEquals(store.read(rows), Vector(row("a", 2)))
  }

  database.test("the journal is bounded even without declarations and unit-too-large is no refusal") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 2)); store.direct.prepare()
    store.write(_.in("t").insertAll(original :+ row("c", 3)))
    val failure = intercept[StorageFailure] { store.write { unit => unit.attempt(unit.in("t").deleteAll(all)) { case _ => fail("bound treated as refusal") } } }
    assertEquals(failure.failureClass, StorageFailureClass.UnitTooLarge); assertEquals(store.read(rows), original :+ row("c", 3))
  }

  database.test("forward and inverse consume the unit's document and declared index budgets once each, including across nested refusals") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 4, unitIndexEntries = 8)); store.direct.prepare()
    store.write { unit =>
      def add(id: String): Unit = { unit.admit(1, 2); unit.in("t").insert(row(id, 1)) }
      unit.attempt[Unit] { add("a"); unit.attempt[Unit] { add("b"); throw Refused } { case Refused => () }; throw Refused } { case Refused => () }
      assertEquals(intercept[StorageFailure](unit.admit(1, 0)).failureClass, StorageFailureClass.UnitTooLarge)
      assertEquals(intercept[StorageFailure](unit.admit(0, 1)).failureClass, StorageFailureClass.UnitTooLarge)
    }
    assertEquals(store.read(unit => (unit.head, rows(unit))), (1L, Vector.empty[BsonDocument]))
  }

  database.test("a bound exhausted at undo dooms the transaction, even if the caller catches that failure") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 2, unitIndexEntries = 3)); store.direct.prepare()
    val failure = intercept[StorageFailure] { store.write { unit =>
      unit.in("u").insert(row("before", 1))
      intercept[StorageFailure] { unit.attempt[Unit] { unit.admit(1, 2); unit.in("t").insert(row("a", 1)); throw Refused } { case _ => fail("undo failed") } }
    } }
    assertEquals(failure.failureClass, StorageFailureClass.UnitTooLarge); assertEquals(store.read(_.head), 0L); assertEquals(db.rows("u") ++ db.rows("t"), Vector.empty)
  }

  database.test("work that catches an unnamed failure keeps its writes") { db =>
    val store = db.store()
    store.write { unit =>
      val problem = new IllegalArgumentException("unnamed")
      val caught = intercept[IllegalArgumentException] { unit.attempt[Unit] { unit.in("t").insert(row("a", 1)); throw problem }(PartialFunction.empty) }
      assert(caught eq problem)
    }
    assertEquals(store.read(unit => (unit.head, rows(unit))), (1L, Vector(row("a", 1))))
  }

  database.test("an enclosing step that catches an unnamed failure and raises its own refusal undoes the inner write") { db =>
    val store = db.store()
    store.write { unit =>
      unit.in("t").insert(row("before", 1))
      unit.attempt[Unit] {
        try unit.attempt[Unit] { unit.in("t").insert(row("inner", 2)); throw new IllegalArgumentException("inner") }(PartialFunction.empty)
        catch { case _: IllegalArgumentException => throw Refused }
      } { case Refused => () }
    }
    assertEquals(store.read(rows), Vector(row("before", 1)))
  }

  database.test("reentering the store is a runtime failure, not a catch-all refusal") { db =>
    val store = db.store()
    intercept[IllegalStateException] { store.write { unit =>
      unit.in("t").insert(row("a", 1)); unit.attempt(store.read(_.head)) { case _ => fail("reentry treated as refusal") }
    } }
    assertEquals(store.read(unit => (unit.head, rows(unit))), (0L, Vector.empty[BsonDocument]))
  }

  database.test("a parent's declaration covers a kept inner write once in each direction") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 2, unitIndexEntries = 2)); store.direct.prepare()
    store.write { unit => unit.attempt[Unit] {
      unit.admit(1, 1); unit.attempt(unit.in("t").insert(row("a", 1)))(PartialFunction.empty); throw Refused
    } { case Refused => () } }
    assertEquals(store.read(unit => (unit.head, rows(unit))), (1L, Vector.empty[BsonDocument]))
  }

  database.test("undeclared inserts and their inverses count ordinary and multikey secondary entries") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 2, unitIndexEntries = 3)); store.direct.prepare()
    store.direct.ensure("t", Seq(Index("by_n", Indexes.ascending("n"), false)))
    val failure = intercept[StorageFailure] { store.write { unit => unit.attempt[Unit] {
      unit.in("t").insert(row("a", 1)); throw Refused
    } { case _ => fail("the inverse did not count its secondary entry") } } }
    assertEquals(failure.failureClass, StorageFailureClass.UnitTooLarge)
    val beforeRefusal = intercept[StorageFailure] { store.write { unit => unit.attempt[Unit] {
      unit.in("t").insert(Doc("_id" -> Doc.text("a"), "n" -> Doc.texts(List("a", "b", "c"))))
    } { case _ => fail("multikey bound treated as refusal") } } }
    assertEquals(beforeRefusal.failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(store.read(unit => (unit.head, rows(unit))), (0L, Vector.empty[BsonDocument]))
  }

  database.test("a batch update can free a unique key before a later row takes it, also inside an attempt") { db =>
    val store = db.store(); store.direct.ensure("t", Seq(Index("unique_n", Indexes.ascending("n"), true)))
    val initial = List(row("b", 2), row("a", 1))
    def move(view: Writes): Long = view.updateAll(all, Updates.inc("n", 1))
    store.write(_.in("t").insertAll(initial)); assertEquals(store.write(unit => move(unit.in("t"))), 2L)
    val expected = store.read(rows)
    store.write { unit => unit.in("t").deleteAll(all); unit.in("t").insertAll(initial); assertEquals(unit.attempt(move(unit.in("t")))(PartialFunction.empty), 2L) }
    assertEquals(store.read(rows), expected)
    store.write { unit => unit.attempt[Unit] { assertEquals(move(unit.in("t")), 2L); throw Refused } { case Refused => () } }
    assertEquals(store.read(rows), expected)
  }

  database.test("a compound multikey replacement counts retained keys once and removed keys as well as added keys") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 2, unitIndexEntries = 8)); store.direct.prepare()
    store.direct.ensure("t", Seq(Index("items", Indexes.ascending("items.x", "items.y"), false)))
    def doc(values: String*) = Doc("_id" -> Doc.text("a"), "items" -> Doc.array(values.map(v => Doc("x" -> Doc.text(v), "y" -> Doc.int(1)))))
    val original = doc("x", "y"); store.write(_.in("t").insert(original))
    store.write { unit =>
      unit.attempt[Unit] { unit.in("t").put(doc("y", "z")); throw Refused } { case Refused => () }
      assertEquals(intercept[StorageFailure](unit.admit(0, 1)).failureClass, StorageFailureClass.UnitTooLarge)
    }
    assertEquals(store.read(rows), Vector(original))
  }

  database.test("a positional batch keeps its array binding alongside the captured-id restriction") { db =>
    val store = db.store(); val before = original.map(_.clone().append("items", Doc.texts(List("x", "y"))))
    store.write { unit =>
      val view = unit.in("t"); view.insertAll(before)
      unit.attempt[Unit] {
        val selected = Filters.and(Filters.eq("items", "y"), Doc("$sampleRate" -> Doc.double(1.0)))
        assertEquals(view.updateAll(selected, Updates.set("items.$", "z")), 2L)
        assertEquals(view.count(Filters.eq("items.1", "z"), None), 2L); throw Refused
      } { case Refused => () }
    }
    assertEquals(store.read(rows), before)
  }
  database.test("a clock-dependent batch changes all selected rows or none with one server write") { db =>
    val store = db.store(); val before = (1 to 12).map(n => row(n.toString, n)).toVector
    // Millisecond parity may change between selection and update, but $$NOW is identical for every row of
    // one statement. Either result is valid; neither a partial update nor many update statements is valid.
    val millis = Doc("$toLong" -> Doc.text("$$NOW"))
    val parity = Doc("$mod" -> Doc.array(List(millis, Doc.long(2))))
    val selected = Filters.expr(Doc("$eq" -> Doc.array(List(parity, Doc.long(0)))))
    val allByClock = Filters.expr(Doc("$gte" -> Doc.array(List(millis, Doc.long(Long.MinValue)))))
    store.write { unit =>
      val view = unit.in("t"); view.insertAll(before)
      val commands = db.ran("update")
      assertEquals(unit.attempt(view.updateAll(allByClock, Updates.set("eligible", true)))(PartialFunction.empty), before.size.toLong)
      assertEquals(db.ran("update") - commands, 1L)
      val n = unit.attempt(view.updateAll(selected, Updates.set("changed", true)))(PartialFunction.empty)
      assertEquals(db.ran("update") - commands, 2L)
      assert(n == 0 || n == before.size); assertEquals(view.count(Filters.eq("changed", true), None), n)
      val deletes = db.ran("delete")
      assertEquals(unit.attempt(view.deleteAll(allByClock))(PartialFunction.empty), before.size.toLong)
      assertEquals(db.ran("delete") - deletes, 1L)
    }
  }

  database.test("a native batch can report a modification even when the fields it leaves are unchanged") { db =>
    val store = db.store(); val before = Doc("_id" -> Doc.text("a"), "values" -> Doc.texts(List("a", "b")))
    store.write { unit =>
      unit.in("t").insert(before)
      val sort = Doc("$push" -> Doc("values" -> Doc("$each" -> Doc.array(Nil), "$sort" -> Doc.int(1))))
      assertEquals(unit.attempt(unit.in("t").updateAll(all, sort))(PartialFunction.empty), 1L)
    }
    assertEquals(store.read(rows), Vector(before))
  }
}
