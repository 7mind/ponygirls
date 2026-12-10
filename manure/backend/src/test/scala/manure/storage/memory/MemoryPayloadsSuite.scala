package manure.storage.memory

import cats.effect.{IO,Resource}
import manure.PayloadsContract

final class MemoryPayloadsSuite extends PayloadsContract(new PayloadsContract.Leg:
  def resource = Resource.eval(IO(new MemoryPayloads(PayloadsContract.limits))))
