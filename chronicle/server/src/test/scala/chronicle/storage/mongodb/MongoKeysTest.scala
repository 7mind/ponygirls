package chronicle.storage.mongodb

import chronicle.Fixtures
import java.util.{Locale, UUID}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Query, Stored}

/** The keys of the storage's documents ([[Keys]]) on the owned server: a key of several components has one reading,
  * the keys under some components are exactly those components' keys as the server compares them, numbers in keys
  * order as the numbers do, and the server orders text by its code points ([[Keys.textOrder]]), which is the order
  * of text that the ports state and that the queue's snapshot names for the owners. */
final class MongoKeysTest extends munit.FunSuite {
  private val config = Fixtures.config()
  /** Texts that hold the separator and its escape, begin one another, or are empty. */
  private val texts = List("", "a", "a/", "a/b", "a%2Fb", "a%", "%", "%25", "%2F", "/", "//", "a0", "a.", "ab", "b")
  private val collection = "keys"
  private def stored(fixture: MongoFixture, keys: Seq[String]): MongoStorage = {
    val storage = fixture.storage(config)
    storage.direct(_.prepare())
    storage.writing(_.in(collection).insertAll(keys.map(key => Doc("_id" -> Doc.text(key)))))
    storage
  }
  private def ids(storage: MongoStorage, query: Query): Vector[String] = storage.reading(_.in(collection).all(query).map(Stored(collection, _).id))
  private val ascending: Bson = Doc("_id" -> Doc.int(1))

  test("a key of several components has one reading: two keys are equal only when their components are, whatever the components hold") {
    val pairs = for (one <- texts; other <- texts) yield (one, other)
    assertEquals(pairs.map((one, other) => Keys.of(Keys.text(one), Keys.text(other))).distinct.size, pairs.size)
    val id = UUID.randomUUID()
    assertEquals(Keys.of(Keys.text("a/b"), Keys.id(id), Keys.number(7), Keys.number(7L)), s"a%2Fb/$id/0000000007/0000000000000000007")
    intercept[IllegalArgumentException](Keys.number(-1))
    intercept[IllegalArgumentException](Keys.number(-1L))
  }

  test("a number of a key is its ASCII digits whatever the locale of the process: under a locale whose own digits are others, a key is the key that every process writes and reads") {
    val (general, display, format) = (Locale.getDefault, Locale.getDefault(Locale.Category.DISPLAY), Locale.getDefault(Locale.Category.FORMAT))
    Locale.setDefault(Locale.forLanguageTag("ar-EG"))
    try {
      // What a number is formatted with under this locale where no locale is named: its own digits.
      assertEquals(String.format("%d", Integer.valueOf(7)), "\u0667")
      assertEquals(Keys.of(Keys.text("a"), Keys.number(7), Keys.number(7L)), "a/0000000007/0000000000000000007")
      assertEquals(Keys.of(Keys.number(Int.MaxValue), Keys.number(Long.MaxValue)), "2147483647/9223372036854775807")
    } finally { Locale.setDefault(general); Locale.setDefault(Locale.Category.DISPLAY, display); Locale.setDefault(Locale.Category.FORMAT, format) }
  }

  test("the keys under some components are exactly the keys of those components, as the server compares them") { MongoFixture { fixture =>
    val (id, another) = (UUID.randomUUID(), UUID.randomUUID())
    def key(owner: String, name: String): String = Keys.of(Keys.text(owner), Keys.id(id), Keys.text(name))
    val storage = stored(fixture, for (owner <- texts; name <- texts) yield key(owner, name))
    texts.foreach { owner =>
      val expected = texts.map(key(owner, _)).toSet
      assertEquals(ids(storage, Query(Keys.under(Keys.text(owner)))).toSet, expected, s"under the owner '$owner'")
      assertEquals(ids(storage, Query(Keys.under(Keys.text(owner), Keys.id(id)))).toSet, expected, s"under the owner '$owner' and the id")
      assertEquals(ids(storage, Query(Keys.under(Keys.text(owner), Keys.id(another)))), Vector.empty, s"under the owner '$owner' and another id")
    }
  }}

  test("numbers in a key order as the numbers do, up to the largest") { MongoFixture { fixture =>
    val ints = List(0, 1, 9, 10, 99, 100, 1000000000, Int.MaxValue)
    val longs = List(0L, 1L, 10L, Int.MaxValue.toLong, Int.MaxValue + 1L, 1000000000000000000L, Long.MaxValue)
    val storage = stored(fixture, scala.util.Random.shuffle(ints.map(value => Keys.of(Keys.text("int"), Keys.number(value))) ++ longs.map(value => Keys.of(Keys.text("long"), Keys.number(value)))))
    assertEquals(ids(storage, Query(Keys.under(Keys.text("int"))).sorted(ascending)), ints.map(value => Keys.of(Keys.text("int"), Keys.number(value))).toVector)
    assertEquals(ids(storage, Query(Keys.under(Keys.text("long"))).sorted(ascending)), longs.map(value => Keys.of(Keys.text("long"), Keys.number(value))).toVector)
  }}

  test("the server orders text as Keys.textOrder does, by its code points: a character beyond U+FFFF after one from U+E000 to U+FFFF, where the order of UTF-16 units has it before") { MongoFixture { fixture =>
    val beyond = new String(Character.toChars(0x1F600))
    val owners = List("", "A", "Z", "a", "ab", "b", "\u00e9", "\ud7ff", "\ue000", "\uffff", beyond, "a" + beyond, "a\ue000", "a\uffff")
    val storage = stored(fixture, scala.util.Random.shuffle(owners))
    assertEquals(ids(storage, Query.all.sorted(ascending)), owners.sorted(using Keys.textOrder).toVector)
    assertNotEquals(owners.sorted(using Keys.textOrder), owners.sorted)
  }}
}
