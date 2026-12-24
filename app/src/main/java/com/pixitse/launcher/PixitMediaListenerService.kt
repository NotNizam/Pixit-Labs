package com.pixitse.launcher

import android.service.notification.NotificationListenerService

/** Android needs this class to grant access to media sessions. It reads no notifications. */
class PixitMediaListenerService : NotificationListenerService()
