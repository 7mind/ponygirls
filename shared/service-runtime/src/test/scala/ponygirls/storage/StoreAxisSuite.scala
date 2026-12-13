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
  test("files words select their own axis independently of the selected store") {
    val locations = Vector(Files.Filesystem, Files.InStore)
    assertEquals(locations.map(Files.word), Vector("filesystem", "store"))
    assertEquals(Files.words.size, locations.size)
    assertEquals(locations.map(choice => Files.choice(Files.word(choice))), locations.map(Some(_)))
    assertEquals(Files.choice("memory"), None)
    assertEquals(Files.name, "files")
    for store <- choices; files <- locations do
      val active = (Store.activation(store) ++ Files.activation(files)).activeChoices
      assertEquals(active.get(Store), Some(store))
      assertEquals(active.get(Files), Some(files))
  }
}
