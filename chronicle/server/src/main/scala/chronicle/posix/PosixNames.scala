package chronicle.posix

import java.nio.{ByteBuffer, CharBuffer}
import java.nio.charset.{CharacterCodingException, Charset, CodingErrorAction}
import java.nio.file.{FileSystems, InvalidPathException, Path}
import java.util.Arrays

/** The exact conversion between the names the wrapper's callers use (Strings, and absolute Paths of the default file
  * system) and the raw bytes the bridge takes and returns.
  *
  * The charset is the one the JDK's default file system encodes and decodes path bytes with: the `sun.jnu.encoding`
  * system property, read here as a property (no internal class). Encoding is strict (an unmappable character is
  * refused, never replaced); decoding is strict and must re-encode to the same bytes; U+FFFD is refused both ways, since
  * the JDK writes it where it decoded bytes lossily. So every accepted String and every accepted raw name stand for each
  * other exactly, and a name the JDK resolves (`base.resolve(name)`) is the entry the bridge acts on.
  *
  * A Path is accepted only if it is of the default file system, absolute and normalized, and `Path.of(path.toString)`
  * equals it: the default file system compares paths by their bytes, so a Path whose String form was decoded lossily
  * (a listed name that does not decode) is refused instead of being re-encoded to another name. */
private[posix] object PosixNames {
  private val Replacement = '\uFFFD'

  private lazy val charset: Either[String, Charset] = Option(System.getProperty("sun.jnu.encoding")) match {
    case None => Left("the file system's name encoding (sun.jnu.encoding) is not set")
    case Some(name) =>
      try Right(Charset.forName(name))
      catch { case _: IllegalArgumentException => Left("the file system's name encoding is not supported") }
  }
  private def encoding(): Charset = charset.fold(reason => throw new PosixInvalidName(reason), identity)

  private def encode(text: String): Option[Array[Byte]] =
    if (text.indexOf(Replacement) >= 0) None
    else try {
      val buffer = encoding().newEncoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
      Some(Arrays.copyOfRange(buffer.array(), buffer.arrayOffset() + buffer.position(), buffer.arrayOffset() + buffer.limit()))
    } catch { case _: CharacterCodingException => None }

  private def component(raw: Array[Byte]): Boolean =
    raw.nonEmpty && !raw.contains('/'.toByte) && !raw.contains(0.toByte) &&
      !(raw.length == 1 && raw(0) == '.'.toByte) && !(raw.length == 2 && raw(0) == '.'.toByte && raw(1) == '.'.toByte)

  /** The raw bytes of one leaf name, or [[PosixInvalidName]]. */
  def leaf(name: String): Array[Byte] = encode(name) match {
    case Some(raw) if component(raw) => raw
    case _ => throw new PosixInvalidName("not a single exactly encodable name")
  }

  /** The String of one raw name read from a directory, or [[PosixUndecodableName]] for `operation`. */
  def decode(raw: Array[Byte], operation: String): String = {
    val text = try encoding().newDecoder().onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString
    catch { case _: CharacterCodingException => throw new PosixUndecodableName(operation) }
    if (!component(raw) || !encode(text).exists(Arrays.equals(_, raw))) throw new PosixUndecodableName(operation)
    text
  }

  /** The raw bytes of an absolute, normalized Path of the default file system, or [[PosixInvalidName]]. */
  def absolute(path: Path): Array[Byte] = {
    if (path.getFileSystem ne FileSystems.getDefault) throw new PosixInvalidName("not a path of the default file system")
    if (!path.isAbsolute || path.normalize() != path) throw new PosixInvalidName("not an absolute normalized path")
    val text = path.toString
    val same = try Path.of(text) == path catch { case _: InvalidPathException => false }
    if (!same) throw new PosixInvalidName("the path's text does not stand for its bytes")
    encode(text).getOrElse(throw new PosixInvalidName("the path is not exactly encodable"))
  }
}
