package ponygirls.auth

import cats.effect.IO

/** Test access to the shared gate's occupancy (running plus waiting operations), which the module keeps to itself. */
object GateOccupancy:
  def of(gate: CredentialGate): IO[Int] = gate.occupancy
