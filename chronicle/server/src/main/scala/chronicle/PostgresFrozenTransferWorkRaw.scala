package chronicle

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.security.MessageDigest
import java.util.Arrays

/** The raw checkpoint is a text datum, not a JSONB rendering. Charge its whole reread, even for the final byte. */
private[chronicle] object PostgresFrozenTransferWorkRaw {
  import PostgresFrozenTransferRead.*
  import PostgresTransferFence.ReadSession

  // Besides compressed storage: detoast output, textout's copy, a growing protocol buffer (up to twice the
  // field), the driver's DataRow and room for JDBC framing. Hash directly on that byte array; retain only a window.
  private val RawCopies = 6L
  private val RawFixed = 256L

  final class Sized private[PostgresFrozenTransferWorkRaw] (val length: Int, val charge: Long) {
    def read(s: ReadSession, value: Query, missing: Refusal, kind: Kind): Loaded = {
      val raw = Sql.one(s.connection,value.sql,value.args*)(_.getBytes(1)).getOrElse(throw TransferFailure(missing,Some(kind)))
      requireRead(raw != null && raw.length == length,Refusal.InvalidBytes,kind)
      new Loaded(raw)
    }
  }
  final class Loaded private[PostgresFrozenTransferWorkRaw] (private val raw: Array[Byte]) {
    def length: Int = raw.length
    def ref: ValueRef = ValueRef(raw.length,Digest(MessageDigest.getInstance("SHA-256").digest(raw).toVector))
    def bytes(offset: Int, length: Int): Bytes = Arrays.copyOfRange(raw,offset,offset+length).toVector
  }

  // Both functions read TOAST metadata, not the expanded text. The lookup is by all five PK columns.
  val SizeColumns = "pg_catalog.pg_column_size(value),pg_catalog.octet_length(value)"

  def requireUtf8(s: ReadSession, kind: Kind): Unit = {
    // PgJDBC getBytes(text) returns the raw DataRow bytes. With no encoding conversion on the server this
    // is the stored UTF-8, including numeric lexemes. Do not fetch a String or change the column's type.
    val utf8 = Sql.one(s.connection,"SELECT pg_catalog.current_setting('client_encoding')='UTF8' AND pg_catalog.current_setting('server_encoding')='UTF8'")(_.getBoolean(1))
    requireRead(utf8.contains(true),Refusal.SourceLayout,kind)
  }

  def size(s: ReadSession, probe: Query, missing: Refusal, kind: Kind): Sized = {
    val (stored,length) = Sql.one(s.connection,probe.sql,probe.args*)(r => (r.getLong(1),r.getInt(2)))
      .getOrElse(throw TransferFailure(missing,Some(kind)))
    val needed = RawFixed+stored+RawCopies*length
    requireRead(stored > 0 && length >= 0 && needed <= NativeBytes,Refusal.Limit,kind)
    new Sized(length,needed)
  }
}
