package blabber.storage.clickhouse

import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What a storage on ClickHouse remembers of retention ([[ExpiryMemory]]), by its rules alone: no server. How much a
  * part of a room names after a unit of it was refused, and where a part's range of what is due begins. What the
  * storage does with them through the engine is `ClickHouseSearchSuite`'s. */
final class RetentionPartSuite extends munit.FunSuite {
  private val Whole = 256

  test("a room's part is the store's until a unit of it is refused; each refusal halves what the refused unit named, down to one message; a part that ended well with something left changes nothing, and one that left nothing makes the room's part the store's again; another room's part is not touched") {
    val memory = new ExpiryMemory
    assertEquals(memory.part("a-room", Whole), Whole)
    memory.refused("a-room", Whole)
    assertEquals((memory.part("a-room", Whole), memory.part("b-room", Whole)), (128, Whole))
    // A part that named fewer than it might, because fewer were due: half of what it named.
    memory.refused("a-room", 100)
    assertEquals(memory.part("a-room", Whole), 50)
    val halved = Iterator.iterate(50) { part => memory.refused("a-room", part); memory.part("a-room", Whole) }.takeWhile(_ > 1).toVector
    assertEquals(halved, Vector(50, 25, 12, 6, 3))
    assertEquals(memory.part("a-room", Whole), 1)
    memory.refused("a-room", 1)
    assertEquals(memory.part("a-room", Whole), 1, "one message is the least a part names")
    memory.ended("a-room", more = true)
    assertEquals(memory.part("a-room", Whole), 1, "while something of the room is left, its part does not grow")
    memory.ended("a-room", more = false)
    assertEquals((memory.part("a-room", Whole), memory.part("b-room", Whole)), (Whole, Whole))
  }

  test("a unit that named nothing of a room lowers nothing, and a part is never more than the store's, whatever a refused unit named") {
    val memory = new ExpiryMemory
    memory.refused("a-room", 0)
    assertEquals(memory.part("a-room", Whole), Whole)
    memory.refused("a-room", 1000)
    assertEquals((memory.part("a-room", Whole), memory.part("a-room", 8)), (Whole, 8))
  }

  test("a refusal is a failure of the class unit-too-large or unit-too-long and no other: a conflict with another writer, an unknown outcome, a failure without a class and what a caller's own work threw are none") {
    def of(found: StorageFailureClass): Throwable = StorageFailure(found, None)
    assertEquals(StorageFailureClass.values.toVector.filter(found => ExpiryMemory.refusal(of(found))), Vector(StorageFailureClass.UnitTooLong, StorageFailureClass.UnitTooLarge))
    assertEquals((ExpiryMemory.refusal(new IllegalStateException("store invariant: a write the caller's work made")), ExpiryMemory.refusal(new RuntimeException("store-unavailable"))), (false, false))
  }

  test("where a part's range begins: beyond the last key a part deleted up to, taken with the number of appends the part began with; dropped when the room got a message meanwhile; given up by a message whose key is at or before it; a room's own") {
    val memory = new ExpiryMemory
    assertEquals(memory.begin("a-room"), (None, 0L))
    memory.deleted("a-room", "a-room/0000000000020/0000000002", appends = 0L)
    assertEquals((memory.begin("a-room"), memory.begin("b-room")), ((Some("a-room/0000000000020/0000000002"), 0L), (None, 0L)))
    // A later key is taken; an earlier one never moves it back.
    memory.deleted("a-room", "a-room/0000000000030/0000000003", appends = 0L)
    memory.deleted("a-room", "a-room/0000000000010/0000000001", appends = 0L)
    assertEquals(memory.begin("a-room")._1, Some("a-room/0000000000030/0000000003"))
    // A message beyond what is remembered leaves it, and counts: what a part that began before it learned is dropped.
    memory.appended("a-room", "a-room/0000000000040/0000000004")
    assertEquals(memory.begin("a-room"), (Some("a-room/0000000000030/0000000003"), 1L))
    memory.deleted("a-room", "a-room/0000000000050/0000000005", appends = 0L)
    assertEquals(memory.begin("a-room")._1, Some("a-room/0000000000030/0000000003"))
    // A message at or before what is remembered gives it up.
    memory.appended("a-room", "a-room/0000000000030/0000000003")
    assertEquals(memory.begin("a-room"), (None, 2L))
  }
}
