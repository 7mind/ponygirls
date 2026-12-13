package chronicle.storage.memory

import chronicle.api.{RawFile,RawFileInfo}
import java.nio.charset.StandardCharsets.UTF_8

/** Raw content is already a scalar string. Index byte offsets at write time without duplicating it; a window
  * starts from the closest sample and encodes only the scalars that overlap it. */
private[memory] final class MemoryRawFile private (val file: RawFile,val size: Long,samples: Vector[(Int,Long)]) {
  import MemoryRawFile.*
  def describe(index: Int): RawFileInfo = RawFileInfo(index,file.path,file.sha256,size)
  def window(from: Long,until: Long): Array[Byte] = {
    var low=0; var high=samples.size
    while(high-low>1) {
      val middle=low+(high-low)/2
      if(samples(middle)._2<=from) low=middle else high=middle
    }
    val (start,offset)=samples(low)
    val text=file.content
    var index=start; var bytes=offset
    var first=start; var firstByte=offset
    while(bytes<until) {
      if(bytes<=from) { first=index; firstByte=bytes }
      val point=text.codePointAt(index)
      index+=Character.charCount(point); bytes+=width(point)
    }
    val encoded=text.substring(first,index).getBytes(UTF_8)
    if(firstByte==from && bytes==until) encoded
    else java.util.Arrays.copyOfRange(encoded,(from-firstByte).toInt,(until-firstByte).toInt)
  }
}
private[memory] object MemoryRawFile {
  private val SampleCharacters=4096
  private def width(point: Int): Int = if(point<0x80) 1 else if(point<0x800) 2 else if(point<0x10000) 3 else 4
  def apply(file: RawFile): MemoryRawFile = {
    val samples=Vector.newBuilder[(Int,Long)]
    val text=file.content
    var index=0; var bytes=0L; var last= -SampleCharacters
    while(index<text.length) {
      if(index-last>=SampleCharacters) { samples+=((index,bytes)); last=index }
      val point=text.codePointAt(index)
      index+=Character.charCount(point); bytes+=width(point)
    }
    new MemoryRawFile(file,bytes,samples.result())
  }
}
