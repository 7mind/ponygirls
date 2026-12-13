package chronicle.storage.mongodb

import chronicle.{ArchiveIndex, Config, IndexProfile, ManifestArchiveDoor, SearchDoor}
import java.time.Clock

/** Assemble the Archive beside the MongoDB selector, using the deployed joined storage. */
private[mongodb] object ManifestArchiveMongoDoor {
  def apply(storage: MongoStorage, config: Config, profile: IndexProfile, settings: SearchDoor.SharedIndex,
      clock: Clock): ArchiveIndex =
    new ManifestArchiveDoor(new ManifestArchiveMongoJoined(storage, config, profile, settings, clock),
      new ManifestArchiveMongoProducerLookup(storage).read)
}
