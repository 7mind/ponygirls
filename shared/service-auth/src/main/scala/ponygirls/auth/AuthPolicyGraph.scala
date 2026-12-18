package ponygirls.auth

import distage.{Identity, Injector, ModuleDef, Tag}
import izumi.functional.bio.{Applicative2, Error2, Monad2}
import ponygirls.runtime.{CheckedIO, CheckedIOError}

/** Constructor-only graphs for the synchronous entry points of the library. Callers still own the runtime and all
  * resources supplied here; no request acquires a graph or runs a second effect runtime. */
private[auth] object AuthPolicyGraph {
  def checked[A: Tag](policies: ModuleDef): A = Injector[Identity]().produceGet[A](new ModuleDef {
    make[Error2[CheckedIO]].from[CheckedIOError]
    make[Monad2[CheckedIO]].from((errors: Error2[CheckedIO]) => errors)
    make[Applicative2[CheckedIO]].from((errors: Error2[CheckedIO]) => errors)
    include(policies)
  }).use(identity)
}
