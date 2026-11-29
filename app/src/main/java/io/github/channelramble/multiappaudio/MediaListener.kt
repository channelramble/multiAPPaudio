package io.github.channelramble.multiappaudio

import android.service.notification.NotificationListenerService

/**
 * Exists only so the user can grant notification access, which is what lets a normal app see and
 * control other apps' media sessions (MediaSessionManager#getActiveSessions). Notifications
 * themselves are never read.
 */
class MediaListener : NotificationListenerService() {
    override fun onListenerConnected() {
        AudioControlService.refresh(this)
    }

    /**
     * Android unbinds the listener when notification access is taken away. The helper must then
     * stop following media sessions (it couldn't hear of new ones) and drop the features that
     * need them, so it looks again at what it may still do.
     */
    override fun onListenerDisconnected() {
        AudioControlService.accessChanged(this)
    }
}
