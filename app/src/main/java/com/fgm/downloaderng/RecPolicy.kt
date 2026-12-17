package com.fgm.downloaderng

internal fun canOfferRec(labX: Boolean, samePost: Boolean, pageLoaded: Boolean, playing: Boolean,
                         drm: Boolean, responseSeen: Boolean, outcome: BrowserTransferOutcome): Boolean =
    labX && samePost && pageLoaded && playing && !drm && !responseSeen &&
        outcome == BrowserTransferOutcome.NO_OFFER
