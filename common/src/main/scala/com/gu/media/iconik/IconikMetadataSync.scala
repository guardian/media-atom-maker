package com.gu.media.iconik

import com.gu.media.model.MediaAtom

/** Works out which atom fields to fill in from Iconik. Fields edited in MAM are
  * never overwritten.
  */
object IconikMetadataSync {

  /** Returns the updated atom, or None if nothing needs to change */
  def changes(
      asset: IconikAsset,
      atom: MediaAtom,
      mapping: IconikAssetAtom,
      sourceTitle: Option[String]
  ): Option[MediaAtom] = {
    // Mappings made before titles were recorded were created with the asset
    // title
    val lastSyncedTitle = mapping.syncedTitle.getOrElse(asset.title)
    val title =
      if (atom.title == lastSyncedTitle) sourceTitle.getOrElse(atom.title)
      else atom.title
    val duration =
      atom.duration.orElse(asset.durationMillis.map(_ / 1000))

    val updated = atom.copy(title = title, duration = duration)
    if (updated == atom) None else Some(updated)
  }
}
