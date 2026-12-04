package manure

import munit.FunSuite

/** The rules of values and edits that need no store. */
final class EditRulesSuite extends FunSuite:
  private val limits = Limits()
  private def refused(work: => Any): String = intercept[DomainError](work).code
  private def set(entries: (String,String)*): ValueChange = ValueChange(entries.map(ValueEntry.apply).toVector,Vector.empty)
  test("a key is 1 to 128 Unicode scalars without control characters and with a UTF-8 encoding") {
    Vector("k","ключ 馬","𐀀"*128,"with space"," ","a.b[0]","\u00a0","é\u00ad").foreach(EditRules.key)
    // The controls are C0, DEL and C1, at either end of each range.
    Vector("","𐀀"*129,"a\u0000b","a\nb","a\u001fb","a\u007fb","a\u0080b","a\u0085b","a\u009fb","\ud800").foreach { key =>
      assertEquals(refused(EditRules.key(key)),"bad-envelope",key)
    }
  }
  test("a value is one JSON value as text: any kind of value, kept as written, no key twice, bounded in bytes and in depth") {
    Vector("null","true","0","-1.50e+3","12345678901234567890","\"\"","\"é\\ud801\\udc00\"","[]","{}"," {\"a\" : [1, 2.0, null]} ").foreach { text =>
      assertEquals(EditRules.json(text,limits),Exact.utf8(text).length.toLong,text)
    }
    Vector("","{","[1,]","{\"a\":1,\"a\":2}","NaN","'x'","1 2","undefined","\"\ud800\"").foreach { text =>
      assertEquals(refused(EditRules.json(text,limits)),"bad-envelope",text)
    }
    val atBound = "\"" + "x"*(limits.maxValueBytes-2) + "\""
    assertEquals(EditRules.json(atBound,limits),limits.maxValueBytes.toLong)
    assertEquals(refused(EditRules.json(atBound.dropRight(1) + "x\"",limits)),"too-large")
    // Bytes, not characters: one scalar of four bytes over the bound.
    assertEquals(refused(EditRules.json("\"" + "x"*(limits.maxValueBytes-5) + "𐀀\"",limits)),"too-large")
    def nested(depth: Int): String = "["*depth + "]"*depth
    EditRules.json(nested(EditRules.MaxValueDepth),limits)
    EditRules.json("{\"a\":".repeat(EditRules.MaxValueDepth-1) + "{}" + "}".repeat(EditRules.MaxValueDepth-1),limits)
    assertEquals(refused(EditRules.json(nested(EditRules.MaxValueDepth+1),limits)),"bad-envelope")
    // Brackets inside a string are text, not nesting.
    EditRules.json("\"" + "[{"*200 + "\\\"" + "[" + "\"",limits)
    // The deepest nesting a value of the largest size can have is refused by the depth rule, not by a parser's stack.
    assertEquals(refused(EditRules.json(nested(limits.maxValueBytes/2),limits)),"bad-envelope")
  }
  test("a change sets or removes something, names no key twice, and is refused whole when one key or value is not well formed") {
    EditRules.validate(set("a" -> "1"),limits)
    EditRules.validate(ValueChange(Vector.empty,Vector("a")),limits)
    EditRules.validate(ValueChange(Vector(ValueEntry("a","1")),Vector("b")),limits)
    Vector(ValueChange(Vector.empty,Vector.empty),set("a" -> "1","a" -> "2"),ValueChange(Vector.empty,Vector("a","a")),
      ValueChange(Vector(ValueEntry("a","1")),Vector("a")),set("a" -> "1","" -> "2"),set("a" -> "1","b" -> "{"),
      ValueChange(Vector.empty,Vector("a\u0000"))).foreach { change =>
      assertEquals(refused(EditRules.validate(change,limits)),"bad-envelope",change.toString)
    }
    // As many keys as an artifact can have may be set, and as many removed, in one change; one more of either may not.
    val many = (0 until limits.maxValueKeys).map(n => "k" + n -> "0")
    val old = (0 until limits.maxValueKeys).map("old" + _).toVector
    EditRules.validate(set(many*),limits)
    EditRules.validate(ValueChange(many.map(ValueEntry.apply).toVector,old),limits)
    assertEquals(refused(EditRules.validate(set((many :+ ("one more" -> "0"))*),limits)),"too-large")
    assertEquals(refused(EditRules.validate(ValueChange(Vector(ValueEntry("k","0")),old :+ "one more"),limits)),"too-large")
  }
  test("applying a change replaces and removes by key, keeps the order of the keys' UTF-8 bytes, and bounds keys and bytes of the result") {
    val current = Vector(ValueEntry("a","1"),ValueEntry("b","2"),ValueEntry("\ue000","3"))
    // U+E000 sorts before U+10000 in UTF-8 bytes, after it in UTF-16 units.
    assertEquals(EditRules.applied(current,ValueChange(Vector(ValueEntry("𐀀","4"),ValueEntry("b","\"two\"")),Vector("a","absent")),limits),
      Vector(ValueEntry("b","\"two\""),ValueEntry("\ue000","3"),ValueEntry("𐀀","4")))
    assertEquals(EditRules.applied(current,ValueChange(Vector.empty,Vector("absent")),limits),current)
    val two = limits.copy(maxValueKeys=2)
    assertEquals(refused(EditRules.applied(current.take(2),set("c" -> "3"),two)),"too-large")
    assertEquals(EditRules.applied(current.take(2),ValueChange(Vector(ValueEntry("c","3")),Vector("a")),two).map(_.key),Vector("b","c"))
    // "a" and "1", "b" and "2": four bytes; a third entry of two bytes fits six and not five.
    assertEquals(EditRules.applied(current.take(2),set("c" -> "3"),limits.copy(maxValuesBytes=6)).size,3)
    assertEquals(refused(EditRules.applied(current.take(2),set("c" -> "3"),limits.copy(maxValuesBytes=5))),"too-large")
    assertEquals(EditRules.size(ValueEntry("é","\"𐀀\"")),2L+6L)
  }
  test("a page of the history holds the leading edits that stay within its bytes, and its first edit whatever its size") {
    def edit(revision: Long,bytes: Int): Edit = Edit("a"*32,revision,0.0,None,ValueChange(Vector(ValueEntry("k","\"" + "x"*(bytes-3) + "\"")),Vector.empty))
    val quarter = (EditRules.PageBytes/4).toInt
    assertEquals(EditRules.size(edit(1,quarter).change),quarter.toLong)
    assertEquals(EditRules.size(ValueChange(Vector(ValueEntry("é","1")),Vector("𐀀","k"))),3L+4L+1L)
    val five = (5 to 1 by -1).map(revision => edit(revision,quarter)).toVector
    assertEquals(EditRules.page(five).map(_.revision),Vector(5L,4L,3L,2L))
    assertEquals(EditRules.page(five.take(4)).map(_.revision),Vector(5L,4L,3L,2L))
    // One byte more in the first edit, and the fourth no longer fits.
    assertEquals(EditRules.page(edit(9,quarter+1) +: five).map(_.revision),Vector(9L,5L,4L))
    assertEquals(EditRules.page(Vector(edit(2,2*EditRules.PageBytes.toInt),edit(1,10))).map(_.revision),Vector(2L))
    assertEquals(EditRules.page(Vector.empty),Vector.empty)
  }
  test("the stored form of a change returns the change, text of keys and values included") {
    val change = ValueChange(Vector(ValueEntry("ключ \"馬\"","{\"n\":12345678901234567890,\"s\":\"é\\ud801\\udc00\"}"),ValueEntry("b"," 1.0 ")),Vector("a","𐀀"))
    assertEquals(EditRules.decode(EditRules.encode(change)),change)
    assertEquals(EditRules.decode(EditRules.encode(ValueChange(Vector.empty,Vector.empty))),ValueChange(Vector.empty,Vector.empty))
    Vector("","[]","{\"set\":[]}","{\"set\":[[\"a\"]],\"remove\":[]}","{\"set\":[],\"remove\":[1]}").foreach { stored =>
      assertEquals(refused(EditRules.decode(stored)),"unavailable",stored)
    }
  }
