package manure.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import manure.*
import ponygirls.clickhouse.UnitLimits

final class ClickHouseMetadataBoundsSuite extends munit.FunSuite:
  test("session lookup and grants retain exact wide owner and token ids without using them as HTTP fields") {
    ClickHouseLeg.resource.use { f =>
      val owner = "u" * 131073
      val token = "t" * 65536
      val id = "a" * 32
      val artifact = Artifact(id,"bounded",ArtifactKind.Directory,Visibility.Internal,owner,token,"",0.0,None,None,
        UploadState.Uploading,0,0,0,None,0.0,"[]",Vector.empty,None,None)
      val once = OneTimeGrant("b" * 64,id,"reader",60.0,false,Some(owner),Some(token),Some("digest"))
      val content = ContentGrant("c" * 64,id,60.0,0.0,Some(owner),Some(token),Some("digest"),None)
      f.metadata.transaction { tx =>
        tx.put(artifact)
        assertEquals(tx.sessions(Some(owner)),1L)
        assertEquals(tx.sessions(Some(owner + "x")),0L)
        tx.putOneTime(once)
        tx.putContent(content)
        assertEquals(tx.oneTime(once.hash),Some(once))
        assertEquals(tx.content(content.hash),Some(content))
        assertEquals(tx.revokeCredential(owner,token + "x"),false)
        assertEquals(tx.oneTime(once.hash),Some(once))
        assertEquals(tx.revokeCredential(owner,token),false)
        assertEquals(tx.oneTime(once.hash),None)
        assertEquals(tx.content(content.hash),None)
      }
    }.unsafeRunSync()
  }

  test("deleting the admitted receipt count fits one block regardless of valid path length") {
    val id = "a" * 32
    val path = Vector.fill(8)("界" * 84).mkString("/")
    Manifest.path(path)
    val receipt = MetadataRows.receiptKey(id,path,Long.MaxValue)
    val tombstoneOverhead = 512L // The engine's fixed per-row accounting, excluding the kind and key.
    val bytes = tombstoneOverhead + Exact.utf8(ManureKinds.Receipt).length + Exact.utf8(receipt).length
    assert(bytes * UnitBound.Engine.receiptsPerArtifact < UnitLimits.MaxBytes)
    assert(UnitBound.Engine.receiptsPerArtifact < UnitLimits.MaxRows)
  }
