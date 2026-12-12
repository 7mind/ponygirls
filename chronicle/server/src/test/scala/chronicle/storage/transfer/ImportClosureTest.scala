package chronicle.storage.transfer

import Manifest.*
import ImportClosure.*
import java.util.UUID

/** Common clauses for the two controls. The harness registers the same cases with an in-memory or real
  * persistence fixture; streams describe independent obligations and actual arriving block records. */
private[chronicle] trait ImportClosureCases { self: munit.FunSuite =>
  trait Check {
    def apply(obligations: Vector[BlockObligation], blocks: Vector[Record.ValueBlock]): Unit
  }
  protected def clause(name: String)(run: Check => Unit): Unit
  private lazy val alphabet = utf8("{\"a\":\"" + "x" * BlockBytes + "\",\"b\":0}")
  protected def binding = Digest.hash(utf8("reserved archive"))
  private def obligation(data: Bytes, field: ValueField = ValueField.Declaration, upload: Long = 1): BlockObligation =
    BlockObligation(binding, Key(Kind.TerminalUpload, Vector(Part.Id(new UUID(0L, upload)))), field, ValueForm.SemanticJson, ValueRef(data.size, Digest.hash(data)))
  private def stream(o: BlockObligation, data: Bytes): Vector[Record.ValueBlock] =
    data.grouped(BlockBytes).zipWithIndex.map[Record.ValueBlock]((b, n) => Record.ValueBlock(o.parent,o.field,n.toLong * BlockBytes,b)).toVector
  private def invalid(work: => Unit): Unit = assertEquals(intercept[TransferFailure](work).code, Refusal.InvalidBytes)

  clause("each announced field consumes its exact grid and canonical final tail") { verify =>
    val a = obligation(alphabet); val b = obligation(alphabet, ValueField.Receipt)
    verify(Vector(a,b), stream(a,alphabet) ++ stream(b,alphabet))
  }
  clause("truncated stream and unexpected stream beneath an inline field") { verify =>
    val a = obligation(alphabet); val rows = stream(a, alphabet)
    invalid(verify(Vector(a), rows.init)); invalid(verify(Vector.empty, rows))
  }
  clause("a block cannot move between parents or same-form fields") { verify =>
    val a = obligation(alphabet); val rows = stream(a,alphabet)
    invalid(verify(Vector(a), rows.init :+ rows.last.copy(parent = obligation(alphabet, upload = 2).parent)))
    invalid(verify(Vector(a), rows.init :+ rows.last.copy(field = ValueField.Receipt)))
  }
  clause("a skipped, repeated, or substituted offset cannot advance") { verify =>
    val a = obligation(alphabet); val rows = stream(a,alphabet)
    invalid(verify(Vector(a), rows.tail)); invalid(verify(Vector(a), rows.head +: rows)); invalid(verify(Vector(a), rows.init :+ rows.last.copy(offset = 7L)))
  }
  clause("same length and valid JSON are not a whole-value hash") { verify =>
    val a = obligation(alphabet); val replaced = alphabet.updated(alphabet.size - 2, '9'.toByte)
    invalid(verify(Vector(a), stream(a,replaced)))
  }
  clause("a matching digest of noncanonical semantic bytes is not sufficient") { verify =>
    val wrong = alphabet.dropRight(1) ++ utf8(" }"); val a = obligation(wrong)
    invalid(verify(Vector(a), stream(a,wrong)))
  }
  clause("saved SHA position cannot be used for a different obligation or reservation") { _ =>
    val a = obligation(alphabet); val rows = stream(a, alphabet)
    val next = append(a, begin(a), binding, rows.head).asInstanceOf[BlockResult.Continue].position
    invalid { append(a.copy(field = ValueField.Receipt), next, binding, rows.last.copy(field = ValueField.Receipt)); () }
    invalid { append(a, next, Digest.hash(utf8("another archive")), rows.last); () }
  }
  clause("closure requires an actual matching staged target, not its advertised id") { _ =>
    val group = Record.Group(new UUID(0,1), "alice", "g"); val p = probes(binding, group).head
    close(p, Some(binding -> Record.User("alice", "login", false, "hash")))
    assertEquals(intercept[TransferFailure](close(p, None)).code, Refusal.MissingLink)
    assertEquals(intercept[TransferFailure](close(p, Some(binding -> Record.User("bob", "login", false, "hash")))).code, Refusal.MissingLink)
  }
  clause("independent ordered coverage detects both a missing child and an extra child") { _ =>
    val a = key(Record.AdmissionAccount("n","a")); val b = key(Record.AdmissionAccount("n","b"))
    val prior = cover(CoverageStep(a.kind,None,Some(a),Some(a)))
    assertEquals(intercept[TransferFailure](cover(CoverageStep(b.kind,prior,Some(b),None))).code,Refusal.InvalidDensity)
    assertEquals(intercept[TransferFailure](cover(CoverageStep(b.kind,prior,None,Some(b)))).code,Refusal.InvalidDensity)
  }
}

final class ImportClosureTest extends munit.FunSuite with ImportClosureCases {
  protected def clause(name: String)(run: Check => Unit): Unit = test(name) { run { (obligations, blocks) =>
    val pending = scala.collection.mutable.Map.from(obligations.map(o => (o.parent,o.field) -> begin(o)))
    blocks.foreach { b =>
      val p = pending.getOrElse((b.parent,b.field), throw TransferFailure(Refusal.InvalidBytes))
      append(p.obligation, p, binding, b) match {
        case BlockResult.Continue(next) => pending.update((b.parent,b.field),next)
        case _: BlockResult.Complete => pending.remove((b.parent,b.field))
      }
    }
    if (pending.nonEmpty) throw TransferFailure(Refusal.InvalidBytes)
    obligations.filter(_.form == ValueForm.SemanticJson).foreach(o => semantic(o, blocks.iterator.filter(b => b.parent == o.parent && b.field == o.field).map(_.bytes), Bounds.Production.bytes))
  } }
}
