package reins

import izumi.distage.testkit.scalatest.Spec2
import reins.api.*
import zio.IO

final class WireSpec extends Spec2[IO] {
  "The versioned JSON boundary" should {
    "preserve nested commands, optional notes and roster updates" in { () =>
      val call = ClientFrame.Call(9, Target.Project("live"), Command.UpdateItem("OA4", 2, Change.Done(None)))
      val roster = ServerFrame.Roster(List(Session("r", Presence("host", "user", "~/名", "project", "名", "s", "name", "first", None, true, Some("2026-03-04T00:02:00.000Z"), true, false, "3"))))
      zio.ZIO.succeed {
        assert(Wire.decode(ClientFrame.codecJson, Wire.encode(ClientFrame.codecJson, call)) == Right(call))
        assert(Wire.decode(ServerFrame.codecJson, Wire.encode(ServerFrame.codecJson, roster)) == Right(roster))
      }
    }
    "refuse duplicate keys, extra parameters and ambiguous operations" in { () =>
      val call = ClientFrame.Call(1, Target.Session("live"), Command.Prompt("ship?"))
      val raw = Wire.encode(ClientFrame.codecJson, call)
      zio.ZIO.succeed {
        assert(Wire.decode(ClientFrame.codecJson, raw) == Right(call))
        for (extra <- List("\"id\":8,", "\"other\":1,")) {
          val modified = raw.replace("\"id\":", extra + "\"id\":")
          assert(Wire.decode(ClientFrame.codecJson, modified) == Left(Failure.Invalid))
        }
        assert(Wire.decode(ClientFrame.codecJson, "{\"Publish\":{}," + raw.drop(1)) == Left(Failure.Invalid))
      }
    }
  }
}
