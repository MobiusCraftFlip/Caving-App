#pragma once
#include <QtGui/QGuiApplication>
#include <QtGui/QIcon>

// Window/taskbar icon (from icons/icons.qrc) and the desktop file name, which Wayland
// compositors use to find the icon of a running app.
inline void set_app_icon()
{
    QIcon icon;
    for (int s : {16, 24, 32, 48, 64, 128, 256})
        icon.addFile(QStringLiteral(":/icons/caving-manager-%1.png").arg(s), QSize(s, s));
    QGuiApplication::setWindowIcon(icon);
    QGuiApplication::setDesktopFileName(QStringLiteral("caving-manager"));
}
