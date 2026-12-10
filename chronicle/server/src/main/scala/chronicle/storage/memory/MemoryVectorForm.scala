package chronicle.storage.memory

/** How a memory archive stores a space's vectors: per piece, or shared by an owner's identical text. */
private[chronicle] enum MemoryVectorForm { case Piece,Text }
