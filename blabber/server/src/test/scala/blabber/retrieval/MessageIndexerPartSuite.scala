package blabber.retrieval

import blabber.retrieval.MessageIndexer.{PartBodyBytes, PartChunks, part}

/** [[MessageIndexer.part]] by itself: how many bodies of a batch, from the first on, one call of the index is given
  * at start, by the bodies' bytes and by their projections' chunks. Each body is given as its two weights. */
final class MessageIndexerPartSuite extends munit.FunSuite {
  /** `count` bodies of `bytes` bytes and `chunks` chunks each. */
  private def bodies(count: Int, bytes: Int, chunks: Int): Vector[(Int, Int)] = Vector.fill(count)((bytes, chunks))

  test("a batch without a body is no part, and a batch within both bounds is one part") {
    assertEquals(part(Iterator.empty), 0)
    assertEquals(part(bodies(256, 4096, 1).iterator), 256)
    assertEquals(part(bodies(1, 1, 1).iterator), 1)
  }

  test("bytes: a first body above the bound is a part of its own; bodies that weigh exactly the bound are one part; one byte more closes the part before the body that brings it") {
    assertEquals(part((Vector((PartBodyBytes + 1, 1)) ++ bodies(3, 1, 1)).iterator), 1)
    assertEquals(part(bodies(4, PartBodyBytes / 4, 1).iterator), 4)
    assertEquals(part((bodies(4, PartBodyBytes / 4, 1) :+ (1, 1)).iterator), 4)
    assertEquals(part((bodies(3, PartBodyBytes / 4, 1) :+ (PartBodyBytes / 4 + 1, 1)).iterator), 3)
  }

  test("chunks: a first body of more chunks than the bound is a part of its own; bodies whose chunks are exactly the bound are one part; one chunk more closes the part before the body that brings it") {
    assertEquals(part((Vector((1, PartChunks + 1)) ++ bodies(3, 1, 1)).iterator), 1)
    assertEquals(part(bodies(4, 1, PartChunks / 4).iterator), 4)
    assertEquals(part((bodies(4, 1, PartChunks / 4) :+ (1, 1)).iterator), 4)
    assertEquals(part((bodies(3, 1, PartChunks / 4) :+ (1, PartChunks / 4 + 1)).iterator), 3)
  }

  test("the bounds are the largest body a configuration permits and the most chunks one source may have") {
    assertEquals((PartBodyBytes, PartChunks), (1024 * 1024, 100000))
  }
}
