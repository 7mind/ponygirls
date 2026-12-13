package haystack.storage.clickhouse

import haystack.storage.mongodb.Documents
import java.util.Locale

final class ClickHouseRevisionKeysTest extends munit.FunSuite {
  test("revision keys on ClickHouse and MongoDB use ASCII digits whatever the process's format locale") {
    val original = Locale.getDefault(Locale.Category.FORMAT)
    try {
      Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"))
      assertEquals(String.format("%d", Integer.valueOf(7)), "\u0667")
      assertEquals(Keys.revision("item", 7L), "item/0000000007")
      assertEquals(Documents.revisionKey("item", 7L), "item/0000000007")
    } finally Locale.setDefault(Locale.Category.FORMAT, original)
  }
}
