package manure

import cats.effect.IO
import cats.effect.std.Semaphore
import distage.{Injector,ModuleDef}
import izumi.functional.bio.Error2
import manure.storage.RootLease
import ponygirls.runtime.{CheckedIO,CheckedIOError}

/** Fixtures supply already-open ports, sometimes with a fault or a probe around one. Only the
  * resource-free bindings of the production artifact module are constructed here. */
private[manure] object TestArtifacts:
  def apply(metadata: Metadata,payloads: Payloads,limits: Limits,clock: DomainClock,auth: Auth,root: RootLease,
    gate: Semaphore[IO],faults: Faults): Artifacts =
    apply(metadata,payloads,limits,clock,auth,root,Gate.single(gate),faults,LaterParts.classified)

  def apply(metadata: Metadata,payloads: Payloads,limits: Limits,clock: DomainClock,auth: Auth,root: RootLease,
    gate: Gate,faults: Faults,later: LaterParts): Artifacts =
    val graph = new ModuleDef {
      include(ArtifactModule)
      make[Error2[CheckedIO]].from[CheckedIOError]
      make[Metadata].fromValue(metadata)
      make[Payloads].fromValue(payloads)
      make[Limits].fromValue(limits)
      make[DomainClock].fromValue(clock)
      make[Auth].fromValue(auth)
      make[RootLease].fromValue(root)
      make[Gate].fromValue(gate)
      make[Faults].fromValue(faults)
      make[LaterParts].fromValue(later)
    }
    Injector().produceGet[Artifacts](graph).use(identity)
