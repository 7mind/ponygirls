package chronicle

import chronicle.storage.files.*
import java.nio.file.Path
import java.util.HexFormat
import scala.util.Using

object ImmutableBytesChild {
  def main(args: Array[String]): Unit = {
    val Array(base, path, encoded, command, partition) = args: @unchecked
    val root = DiskByteFixture.Root(Path.of(base), Path.of(path))
    val binding = RootBinding.decode(HexFormat.of().parseHex(encoded))
    val shard = Shard(partition.toInt)
    def answer(value: String): Unit = { println(value); System.out.flush() }
    def waitForParent(): Unit = { System.in.read(); () }
    def open(): DiskImmutableBytes =
      if (command == "handoff") root.openExclusive(binding)
      else root.open(binding)
    try Using.resource(open()) { s =>
      command match {
        case "serve" =>
          val bytes = Array[Byte](42)
          answer(ImmutableBytesContract.put(s, ImmutableBytesContract.token(shard), bytes).id.hex)
          waitForParent()
        case "stage" =>
          val token = ImmutableBytesContract.token(shard)
          s.withStaging(token) {
            answer(s.put(token, ImmutableBytesContract.blocks(Array[Byte](42))).id.hex)
            waitForParent()
          }
        case "handoff" => answer("acquired")
        case "reclaim" => answer(if (s.tryReclaim(shard)(()).isDefined) "acquired" else "busy")
        case "maintain" =>
          if (s.tryMaintenance { answer("acquired"); waitForParent() }.isEmpty) answer("busy")
        case _ => throw new IllegalArgumentException("unexpected probe command")
      }
    } catch { case _: ByteFailure.Busy => answer("busy") }
  }
}
