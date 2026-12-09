package ponygirls.storage

final class StoreAxisSuite extends munit.FunSuite {
  private val choices = Vector(Store.Memory, Store.Postgres, Store.Mongo, Store.ClickHouse)

  test("every choice has one configuration word and the word selects that choice") {
    assertEquals(choices.map(Store.word), Vector("memory", "postgresql", "mongodb", "clickhouse"))
    assertEquals(choices.map(choice => Store.choice(Store.word(choice))), choices.map(Some(_)))
    assertEquals(Store.words.size, choices.size)
  }

  test("a word that names no store selects no choice") {
    assertEquals(Vector("", "Memory", "postgres", "mongo", "file").map(Store.choice), Vector.fill(5)(None))
  }

  test("the activation of a choice selects it on the axis and the axis is named store") {
    choices.foreach(choice => assertEquals(Store.activation(choice).activeChoices.get(Store), Some(choice)))
    assertEquals(Store.name, "store")
  }
}
