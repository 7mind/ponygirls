package reins

import izumi.distage.testkit.scalatest.Spec2
import ponygirls.wire.Ueba
import reins.api.*
import zio.IO

final class WireSpec extends Spec2[IO] {
  "The versioned UEBA boundary" should {
    "preserve nested commands, optional notes and roster updates" in { () =>
      val call = ClientFrame.Call(9, Target.Project("live"), Command.UpdateItem("OA4", 2, Change.Done(None)))
      val roster = ServerFrame.Roster(List(Session("r", Presence("host", "user", "~/名", "project", "名", "s", "name", "first", None, true, Some("2026-03-04T00:02:00.000Z"), true, false, "3"))))
      zio.ZIO.succeed {
        assert(Wire.decode(ClientFrame.codecUeba, Ueba.encode(ClientFrame.codecUeba, call)) == Right(call))
        assert(Wire.decode(ServerFrame.codecUeba, Ueba.encode(ServerFrame.codecUeba, roster)) == Right(roster))
      }
    }
    "refuse incomplete, concatenated, non-compact and legacy operations, bad UTF-8 and embedded NUL" in { () =>
      def command(text: String) = ClientFrame.Call(1, Target.Session("live"), Command.Prompt(text))
      val call = command("ship?")
      val raw = Ueba.encode(ClientFrame.codecUeba, call)
      val json = """{"Watch":{"route":null}}""".getBytes(java.nio.charset.StandardCharsets.UTF_8)
      zio.ZIO.succeed {
        assert(Wire.decode(ClientFrame.codecUeba, raw) == Right(call))
        for (invalid <- List(raw.dropRight(1), raw ++ raw, raw :+ 0.toByte, raw.updated(0, 0xff.toByte),
          raw.updated(1, 1.toByte), raw.updated(raw.length - 1, 0xff.toByte), json,
          Ueba.encode(ClientFrame.codecUeba, command("ship\u0000?")))) {
          assert(Wire.decode(ClientFrame.codecUeba, invalid) == Left(Failure.Invalid))
        }
      }
    }
  }
}
