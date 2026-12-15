package chronicle.storage.transfer

/** The rule of which source layout a header may carry, over bounds of this test's own choosing (three consecutive
  * numbers, none of them a layout of the product). */
class SourceLayoutsTest extends munit.FunSuite {
  private val released = 40
  private val between = 41
  private val current = 42
  private def completed(layout: Int): Boolean = SourceLayouts.admitted(layout, completed = true, released, current)
  private def inFlight(layout: Int): Boolean = SourceLayouts.admitted(layout, completed = false, released, current)

  test("a completed transfer is admitted from the release layout up to the current one, both included") {
    assertEquals(List(released, between, current).map(completed), List(true, true, true))
  }
  test("a completed transfer is refused below the release layout and above the current one") {
    assertEquals(List(released - 1, current + 1).map(completed), List(false, false))
  }
  test("a transfer in flight is admitted only at the current layout") {
    assertEquals(List(released - 1, released, between, current, current + 1).map(inFlight), List(false, false, false, true, false))
  }
  test("the two halves differ exactly below the current layout, inside the range") {
    assertEquals((released - 1 to current + 1).filter(l => completed(l) != inFlight(l)).toList, List(released, between))
  }
  test("the standing is read only where it decides") {
    def unread: Boolean = fail("the standing was read")
    assert(SourceLayouts.admitted(current, unread, released, current))
    assert(!SourceLayouts.admitted(current + 1, unread, released, current))
    assert(!SourceLayouts.admitted(released - 1, unread, released, current))
  }
  test("bounds that cross are refused as a misuse") {
    intercept[IllegalArgumentException](SourceLayouts.admitted(between, completed = true, current, released))
  }
}
