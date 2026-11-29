package ponygirls.auth

import cats.effect.IO

/** Test access to a credential gate's running plus waiting operations, for Chronicle's sign-in cases. */
object GateOccupancy {
  def apply(gate: CredentialGate): IO[Int] = gate.occupancy
}
