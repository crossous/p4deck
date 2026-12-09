package dev.p4deck.util

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project

fun notifyError(project: Project?, title: String, error: Throwable) {
    NotificationGroupManager.getInstance().getNotificationGroup("P4Deck")
        .createNotification(title, error.message ?: error.javaClass.simpleName, NotificationType.ERROR)
        .notify(project)
}

fun notifyWarning(project: Project?, title: String, message: String) {
    NotificationGroupManager.getInstance().getNotificationGroup("P4Deck")
        .createNotification(title, message, NotificationType.WARNING)
        .notify(project)
}

fun notifyInfo(project: Project?, message: String) {
    NotificationGroupManager.getInstance().getNotificationGroup("P4Deck")
        .createNotification(message, NotificationType.INFORMATION)
        .notify(project)
}
