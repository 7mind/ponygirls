package chronicle.storage.mongodb

import chronicle.*
import io.circe.Json
import ponygirls.mongodb.Doc

final class MongoRegistryTest extends MongoCheckpointCases {
  private def declares(revision: String): IndexProfile =
    IndexProfileCatalog.current(config.copy(embedding = config.embedding.copy(revision = revision))).preferred

  test("registration changes only the registry; equivalent JSON replays, and a conflicting space or profile aborts the whole batch") { MongoFixture { fixture =>
    val storage = started(fixture)
    val held = claimed(storage)
    storage.checkpoint(held.claim, decision(held.claim, 0), value("stays"))
    val untouched = Vector(Sources.collection, Targets.collection, Users.collection, Epochs.collection, JobDocs.collection, GenerationDocs.collection)
    def other = (untouched.map(rows(fixture, _)), kept(fixture))
    def registry = (rows(fixture, Registry.profiles), rows(fixture, Registry.spaces), head(storage))
    val before = other
    val descriptor = Json.obj("policy" -> Json.fromString("fixture"), "parameters" -> Json.arr(Json.fromInt(1)))
    val declared = declares("another-space").copy(descriptor = descriptor)
    val opened = fixture.storage(config)
    Registry.register(opened, List(declared, declared))
    assertEquals(other, before)
    val written = registry
    val reordered = Json.obj("parameters" -> Json.arr(Json.fromInt(1)), "policy" -> Json.fromString("fixture"))
    Registry.register(storage, List(declared.copy(descriptor = reordered)))
    assertEquals(registry, written)
    val newProfile = declares("uncommitted-space")
    assertEquals(code(Registry.register(storage, List(newProfile, declared.copy(descriptor = Json.Null)))), "config")
    assertEquals(registry, written)
    // An incompatible stored declaration under that space ID, even with no profile naming it.
    val incompatible = declares("conflicting-space")
    storage.writing(unit => Registry.spaces.in(unit).insert(Doc("_id" -> Doc.text(incompatible.embedding.id), "descriptor" -> Doc.text(Json.Null.noSpaces))))
    val conflict = registry
    assertEquals(code(Registry.register(storage, List(newProfile, incompatible))), "config")
    assertEquals((registry, other), (conflict, before))
    assertEquals(storage.checkpoint(held.claim, decision(held.claim, 0)), Some(value("stays")))
  }}

  test("registration fits an entire scaled unit and refuses the first extra document, for either write bound") { MongoFixture { fixture =>
    val storage = started(fixture)
    val declared = declares("another-space")
    val sameSpace = declared.copy(profile = "another profile on that space")
    def state = (rows(fixture, Registry.profiles), rows(fixture, Registry.spaces), head(storage))
    val before = state
    val fit = 2 // The declaration adds one space and one profile; the alias would add one profile more.
    List(UnitBounds(fit, fit + 1), UnitBounds(fit + 1, fit)).foreach { bounds =>
      val bounded = fixture.storage(fixture.store(), config, Limits.production.copy(unit = bounds), UnitSeam.none)
      assertEquals(failed(Registry.register(bounded, List(declared, sameSpace)))._1, StorageFailureClass.UnitTooLarge)
      assertEquals(state, before)
    }
    val bounded = fixture.storage(fixture.store(), config, Limits.production.copy(unit = UnitBounds(fit, fit)), UnitSeam.none)
    Registry.register(bounded, List(declared))
    val committed = state
    assertEquals((committed._1.toSet.diff(before._1.toSet).map(_.getString("_id").getValue),
      committed._2.toSet.diff(before._2.toSet).map(_.getString("_id").getValue), committed._3),
      (Set(declared.profile), Set(declared.embedding.id), before._3 + 1))
    Registry.register(bounded, List(declared))
    assertEquals(state, committed)
  }}
}
