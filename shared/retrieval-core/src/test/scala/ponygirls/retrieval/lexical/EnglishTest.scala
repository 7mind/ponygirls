package ponygirls.retrieval.lexical

import java.util.zip.GZIPInputStream
import scala.io.Source
import scala.util.Using

class EnglishTest extends munit.FunSuite {
  test("every English vocabulary pair from snowball-data 019921c3a41c2b70063ee3feb215a00c8e594597") {
    def lines(name: String) = Source.fromInputStream(new GZIPInputStream(getClass.getResourceAsStream(s"$name.txt.gz")),"UTF-8")
    Using.resources(lines("voc"),lines("output")) { (input,expected) =>
      val pairs=input.getLines().zipAll(expected.getLines(),"<missing input>","<missing output>")
      var count=0
      pairs.foreach { (word,result) => assertEquals(English.stem(word),result,word); count+=1 }
      assertEquals(count,42649)
    }
  }
}
