package chronicle

import chronicle.api.*
import java.util.UUID

/** The pin of what a stored annotation decision is found and verified by. A decision is stored under the hash of
  * its window's input (IndexCheckpoints.key) and under a content hash (IndexCheckpoints.content), and a job that
  * embeds a session again after a change of the embedding space takes a published decision only when the input
  * hash, computed again from the revision's messages by the code of that day, is the stored one
  * (PublishedDecisions). So the code that forms a window's input must give tomorrow what it gave when the decision
  * was stored: the cut of a revision's messages into fragments and windows, the JSON of a fragment and of the
  * passage that is carried into a window, the printer of that JSON, and the texts of the two hashes. A change of
  * one of them that is no change of the passage identity (ProblemPassages.identity, which ProblemPassagesTest
  * pins and which makes another annotation identity) would stop every stored decision from verifying at the next
  * change, with no failure before it: each session would then fail annotation-decision-unmatched.
  *
  * The case computes both hashes for fixed messages, at fixed coordinates and under a fixed name in the place of the
  * passage identity, and compares them with the values of 2026-12-09. A failure here is not a value to copy from
  * the output: it says that decisions stored before the change no longer verify. */
final class DecisionInputPinTest extends munit.FunSuite {
  import ProblemPassages.{Decision,Part,Point,Source,SourceCursor,State}
  private def message(position: Int,text: String): Message = Message(s"m$position",None,if(position%2==0) "user" else "assistant",text,None,position)
  /** Two windows: the first is full at its 64 fragments, which are of 63 messages. Its first message holds the
    * characters U+007F, U+0080, U+0085 and U+009F, which printers of JSON write differently, beside a line break,
    * a tab, a quote, a backslash and scalars of two, three and four bytes. Its second message is longer than a
    * fragment and has a scalar of four bytes across the fragment's bound of 2048 bytes, so that the cut falls before
    * that scalar. */
  private val messages: List[Message] =
    message(0,"a line with \u007f, \u0080, \u0085 and \u009f\nthen a \"quote\", a back\\slash, a tab\t, and é, 漢, 🙂")::
      message(1,"a"*2046+"🙂 after the cut: é")::
      (2 to 66).toList.map(position => message(position,s"message $position about topic ${position%7}"))
  private val (run,binding)=(UUID.fromString("0193e8d5-6f5c-7a1b-8c2d-000000000001"),UUID.fromString("0193e8d5-6f5c-7a1b-8c2d-000000000002"))
  private val (profile,digest,algorithm)=("pinned-profile","pinned-digest","pinned-passage-identity")
  /** The input hash and the content hash of the window's decision. */
  private def hashes(window: Int,input: io.circe.Json): (String,String) =
    (IndexCheckpoints.key(run,profile,binding,digest,IndexingStage.Annotation,window,0,algorithm,input).inputHash,IndexCheckpoints.content(profile,input))

  test("the input hash and the content hash of a window's decision are, for fixed messages, the values of 2026-12-09: of a first window whose messages hold characters of U+007F to U+009F and a scalar of four bytes across a fragment's bound, with no passage carried into it, and of a second window with the passage that the first one's decision carries into it") {
    val source=Source(messages)
    val first=source.next(SourceCursor.start).getOrElse(fail("the messages have no first window"))
    assertEquals((first.fragments.size,first.fragments(1).text,first.fragments(2).text),(ProblemPassages.maximumWindowFragments,"a"*2046,"🙂 after the cut: é"),"the first window is full, and the cut falls before the scalar")
    val decided=ProblemPassages.accept(State.start(new UUID(0L,1L),new UUID(0L,2L)),first,Decision(Vector(Part(Point(0,0),first.terminal,false,"a pinned summary with é, 漢 and \u0085",List("pinned","é")))))
    val second=source.next(decided.state.nextSource).getOrElse(fail("the messages have no second window"))
    assertEquals((second.fragments.map(_.messageId),source.next(second.next)),(Vector("m63","m64","m65","m66"),None))
    val carried=decided.state.carry
    assert(carried.exists(_.sourceTail.size==ProblemPassages.maximumTailFragments),s"the first window's decision carries a passage with its tail: $carried")
    assertEquals(List(hashes(0,ProblemPassages.input(first,None)),hashes(1,ProblemPassages.input(second,carried))),List(
      ("8d4f3506ef2eaf4f05fe5032506cb5c4cecac9995639843f45bc715cc7963f16","d23a62f843e1b8df231babb1ab9d0a5c21e7516ab5d3275c5a5051f43f7a5291"),
      ("96328f8a737c5630dc13038417bf05396b4ec799419802b320d8fcb362141ee7","db82dfd1ff59c2b5815b4435b191124a08b615292e1f956a4b7d8773ef9d03d8")))
  }
}
