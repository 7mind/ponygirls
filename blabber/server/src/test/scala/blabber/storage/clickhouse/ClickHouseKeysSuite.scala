package blabber.storage.clickhouse

import java.util.Locale

final class ClickHouseKeysSuite extends munit.FunSuite {
  test("numbers in keys use ASCII digits whatever the process's format locale") {
    val original = Locale.getDefault(Locale.Category.FORMAT)
    try {
      Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"))
      assertEquals(String.format("%d", Integer.valueOf(7)), "\u0667")
      assertEquals(Keys.participantId(7L), "0000000000000000007")
      assertEquals(Keys.message("room", 7L, 100), "room/00000000/0000000007")
    } finally Locale.setDefault(Locale.Category.FORMAT, original)
  }
}
