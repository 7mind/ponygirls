package chronicle.storage.mongodb

import chronicle.NativeStoreSettings
import chronicle.NativeStoreSettings.Placement
import chronicle.plugins.StoreLaunch

/** The launcher of a released MongoDB selection, as the server's graph binds it (`plugins/MongoStore`): the selection the
  * operator made decides the route, never a store's answer. An inherited directory (`Placement.Inherited`, read from the
  * dedicated member `inheritedFiles`) takes the entrance of a completed file-placed import,
  * [[MongoSelectedStore.launchImportedFiles]], with the operator's own complete pin and the bounds the selection carries;
  * every other selection takes the ordinary launch, [[MongoSelectedStore.launch]], which itself routes a completed Store
  * import by one observation. A failed ordinary start is never tried again as an inherited one, nor the other way round,
  * and no entrance here adopts, repairs or replaces a directory that its pin does not authenticate. */
private[chronicle] object MongoReleaseLaunch {
  def launch(selected: NativeStoreSettings): StoreLaunch = selected match {
    case NativeStoreSettings.Mongo(endpoint, startWait, Placement.Inherited(location, pin, bounds)) =>
      MongoSelectedStore.launchImportedFiles(NativeStoreSettings.Mongo(endpoint, startWait, Placement.OnDisk(location)), pin, bounds)
    case other => MongoSelectedStore.launch(other)
  }
}
