package blabber.retrieval

import blabber.retrieval.MessageIndexer.{PartBodyBytes, PartChunks}

/** [[MessageIndexer.part]] by itself: how many bodies of a batch, from the first on, one call of the index is given
  * at start, by the bodies' bytes and by their projections' chunks. Each body is given as its two weights. The
  * bounds are a server's ([[PartBounds.Production]]) wherever a case does not give its own: the cases of the
  * projection at start on the stores (`application.SearchContract`) cross small bounds with short messages, and what
  * holds at the server's values is held here, without a store. */
final class MessageIndexerPartSuite extends munit.FunSuite {
  /** [[MessageIndexer.part]] under the bounds of a serving process. */
  private def part(weights: Iterator[(Int, Int)]): Int = MessageIndexer.part(PartBounds.Production, weights)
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

  test("the bounds are the pair given: bodies that are one part under a server's bounds are parted by a smaller bound of bytes, and by a smaller bound of chunks, exactly at it") {
    // Four bodies of 300 bytes and two chunks each: 1,200 bytes and eight chunks.
    val batch = bodies(4, 300, 2)
    assertEquals(part(batch.iterator), 4)
    assertEquals(MessageIndexer.part(PartBounds(bodyBytes = 1200, chunks = 8), batch.iterator), 4)
    assertEquals(MessageIndexer.part(PartBounds(bodyBytes = 1199, chunks = 8), batch.iterator), 3)
    assertEquals(MessageIndexer.part(PartBounds(bodyBytes = 1200, chunks = 7), batch.iterator), 3)
    assertEquals(MessageIndexer.part(PartBounds(bodyBytes = 900, chunks = PartChunks), batch.iterator), 3)
    assertEquals(MessageIndexer.part(PartBounds(bodyBytes = PartBodyBytes, chunks = 4), batch.iterator), 2)
    assertEquals(MessageIndexer.part(PartBounds(bodyBytes = 299, chunks = 1), batch.iterator), 1)
  }

  test("a server's bounds over bodies as heavy as they are, weighed as the projection at start weighs them: eight bodies of 2.8 MiB are parts of 3, 3, 1 and 1, none above 1 MiB; at chunks of four bytes two bodies of 100,000 chunks together are one part and the next message another") {
    /** The parts of a batch of `bodies` in their order, each as how many bodies it has and their bytes. */
    def parts(bodies: Vector[String], maxChunkBytes: Int): Vector[(Int, Long)] = {
      val weights = bodies.map(body => (MessageProjection.bodyBytes(body), MessageProjection.chunkCount(body, maxChunkBytes)))
      Vector.unfold(weights)(rest => Option.when(rest.nonEmpty) { val (first, later) = rest.splitAt(part(rest.iterator)); ((first.size, first.map(_._1.toLong).sum), later) })
    }
    // What the cases on the stores hold with short messages under small bounds, at a server's values.
    val K = 1024
    val heavy = Vector(300 * K, 300 * K, 300 * K, 600 * K, 10, 10, 700 * K, 700 * K).map("a" * _)
    assertEquals(parts(heavy, 8192), Vector((3, 900L * K), (3, 600L * K + 20), (1, 700L * K), (1, 700L * K)))
    assert(parts(heavy, 8192).forall(_._2 <= PartBodyBytes) && heavy.map(_.length).sum > 2 * PartBodyBytes)
    // Light in bytes, heavy in chunks: 50,000 chunks, 50,000 chunks and one, in 400,004 bytes.
    val small = Vector("sea " * 50000, "sea " * 49999 + "bay ", "sea!")
    assertEquals(small.map(MessageProjection.chunkCount(_, 4)), Vector(PartChunks / 2, PartChunks / 2, 1))
    assertEquals(parts(small, 4), Vector((2, 400000L), (1, 4L)))
  }
}
