package chronicle.storage.transfer

import chronicle.{PostgresTransferBlockSeam, PostgresTransferDatumRenderer, PostgresTransferOrderDirectory, PostgresTransferOrderSeam}
import java.nio.file.{Files, Path}
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using
import Manifest.Kind
import PostgresTransferOrderSeam.{CombinedDirectory, Index}

final class PostgresFrozenTransferWorkDurableTest extends PostgresFrozenTransferWorkSuite(PostgresTransferDatumRenderer)

final class PostgresFrozenTransferPublicationDurableTest extends PostgresFrozenTransferPublicationCases with PostgresTransferDurableVolumes {
  protected def volume(): (Frozen,Set[Kind]) => Index = durableVolume()
}

final class PostgresFrozenTransferSearchDurableTest extends PostgresFrozenTransferSearchContract with PostgresTransferDurableVolumes {
  protected def volume(): (Frozen,Set[Kind]) => Index = durableVolume()
}

final class PostgresFrozenTransferArchiveDurableTest extends PostgresFrozenTransferArchiveCases with PostgresTransferDurableVolumes {
  protected def index(witness: Frozen, kinds: Set[Kind]): () => Index = {
    val open = durableVolume()
    () => open(witness,kinds)
  }
}

private[transfer] trait PostgresTransferDurableVolumes extends munit.FunSuite {
  private val volumes = ArrayBuffer.empty[Volume]

  protected final def durableVolume(): (Frozen,Set[Kind]) => Index = {
    val volume = new Volume(Files.createTempDirectory("chronicle-reader-order"))
    volumes += volume
    volume.reopen
  }

  override def afterEach(context: AfterEach): Unit = {
    try {
      Using.Manager { use => volumes.foreach(use(_)) }.get
    } finally {
      volumes.clear()
      super.afterEach(context)
    }
  }

  private final class Volume(base: Path) extends AutoCloseable {
    private var held = Option.empty[CombinedDirectory]
    private def release(): Unit = {
      val old = held
      held = None
      old.foreach(_.close())
    }
    def reopen(frozen: Frozen, kinds: Set[Kind]): Index = {
      release()
      // These inherited contracts walk only order, so the block side stays empty.
      val next = PostgresTransferOrderDirectory.open(base,frozen,Set(Kind.Profile),kinds)
      held = Some(next)
      while (next.prepareStep() == PostgresTransferBlockSeam.DirectoryState.Checking) ()
      next.order
    }
    def close(): Unit = {
      try release()
      finally Using.resource(Files.walk(base))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
    }
  }
}
