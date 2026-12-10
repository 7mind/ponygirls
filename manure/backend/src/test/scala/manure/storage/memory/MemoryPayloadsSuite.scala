package manure.storage.memory

import cats.effect.{IO,Resource}
import manure.*

final class MemoryPayloadsSuite extends PayloadsContract(new PayloadsContract.Leg:
  def resource = Resource.eval(IO(new MemoryPayloads(PayloadsContract.limits)))):
  test("an oversized stage leaves other staged and live orphans cleanable") {
    val limits = PayloadsContract.limits.copy(cleanupEntries=4)
    val payloads = new MemoryPayloads(limits)
    payloads.initialize()
    val now = 1700000000.0
    def artifact(entry: ManifestEntry): Artifact =
      val manifest = Vector(entry)
      val size = Manifest.validate(manifest,ArtifactKind.Directory,limits)
      Artifact(SecretCodec.artifactId(),"topology bound",ArtifactKind.Directory,Visibility.Public,"owner","token-id",
        Exact.displayTime(now),now,None,None,UploadState.Uploading,size,manifest.size,size,None,now,
        Manifest.encode(manifest),Vector.empty,None,None)

    val bytes = Exact.utf8("data")
    val sha = SecretCodec.sha256(bytes)
    val stagedOrphan = artifact(ManifestEntry("one/two",false,bytes.length,sha))
    val liveOrphan = artifact(ManifestEntry("one/two",true))
    payloads.stage(stagedOrphan)
    payloads.write(stagedOrphan,"one/two",0L,bytes)
    payloads.stage(liveOrphan)
    payloads.publish(liveOrphan.copy(state=UploadState.Publishing),NoFaults.apply)
    assert(payloads.complete(stagedOrphan,false))
    assert(payloads.complete(liveOrphan,true))

    val deep = "one/two/three"
    val tooDeep = artifact(ManifestEntry(deep,true))
    val missingLeaf = artifact(ManifestEntry(deep,false,bytes.length,sha))
    assertEquals(intercept[DomainError](payloads.stage(tooDeep)).code,"invalid-manifest")
    assertEquals(intercept[DomainError](payloads.stage(missingLeaf)).code,"invalid-manifest")
    assertEquals(intercept[DomainError](payloads.write(missingLeaf,deep,0L,bytes)).code,"invalid-manifest")
    payloads.cleanupOrphans(Set.empty)
    assert(!payloads.structureComplete(stagedOrphan,false))
    assert(!payloads.structureComplete(liveOrphan,true))
  }
