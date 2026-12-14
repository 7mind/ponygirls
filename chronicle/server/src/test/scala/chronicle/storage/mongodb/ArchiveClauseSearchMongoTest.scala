package chronicle.storage.mongodb

import chronicle.{ArchiveClauseSearchContract, ManifestArchiveRules}

final class ArchiveClauseSearchMongoTest
    extends ArchiveClauseSearchContract(ManifestArchiveMongoDoorAdapter, ManifestArchiveRules.flatScore.toPlainString)
