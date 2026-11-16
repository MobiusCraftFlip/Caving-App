import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Dialogs
import QtQuick.Controls.Material
import com.caving.manager

ApplicationWindow {
    id: win
    width: 1100
    height: 720
    visible: true
    title: "Caving Manager"
    color: "#000000"
    Material.theme: Material.Dark
    Material.accent: "#FFB74D"
    Material.primary: "#161616"
    Material.background: "#0A0A0A"

    Manager { id: mgr }

    readonly property var devices: JSON.parse(mgr.devicesJson)
    readonly property var entries: JSON.parse(mgr.entriesJson)
    readonly property bool connected: mgr.device !== ""
    property var selected: ({})          // name -> true
    property int selectedCount: 0

    function clearSelection() { selected = ({}); selectedCount = 0 }
    function toggle(name) {
        var s = Object.assign({}, selected)
        if (s[name]) delete s[name]; else s[name] = true
        selected = s
        selectedCount = Object.keys(s).length
    }
    function selectedNames() { return Object.keys(selected) }
    function formatSize(b) {
        if (b < 1024) return b + " B"
        if (b < 1048576) return Math.round(b / 1024) + " KB"
        return (b / 1048576).toFixed(1) + " MB"
    }
    function urlsToJson(urls) {
        var a = []
        for (var i = 0; i < urls.length; i++) a.push(urls[i].toString())
        return JSON.stringify(a)
    }

    Connections {
        target: mgr
        function onEntriesJsonChanged() { win.clearSelection() }
    }

    Component.onCompleted: mgr.refreshDevices()

    header: ToolBar {
        RowLayout {
            anchors.fill: parent
            anchors.leftMargin: 12
            anchors.rightMargin: 12
            spacing: 12
            Label { text: "Caving Manager"; font.pixelSize: 18; font.bold: true }
            Item { Layout.fillWidth: true }
            Label { text: "Phone:" }
            ComboBox {
                id: deviceBox
                Layout.preferredWidth: 300
                model: win.devices
                textRole: "label"
                displayText: win.connected
                    ? (win.devices.find(d => d.serial === mgr.device) || {model: mgr.device}).model + "  (" + mgr.device + ")"
                    : "No phone"
                delegate: ItemDelegate {
                    width: deviceBox.width
                    enabled: modelData.state === "device"
                    text: (modelData.model || modelData.serial) + "  [" + modelData.state + "]"
                    onClicked: { mgr.selectDevice(modelData.serial); deviceBox.popup.close() }
                }
            }
            Button { text: "Refresh"; enabled: !mgr.busy; onClicked: mgr.refreshDevices() }
        }
    }

    footer: ToolBar {
        RowLayout {
            anchors.fill: parent
            anchors.leftMargin: 12
            anchors.rightMargin: 12
            BusyIndicator { running: mgr.busy; visible: mgr.busy; Layout.preferredHeight: 28; Layout.preferredWidth: 28 }
            Label { text: mgr.status; elide: Text.ElideRight; Layout.fillWidth: true }
            Label { text: "adb: " + mgr.adbPath; opacity: 0.5; font.pixelSize: 11 }
        }
    }

    SplitView {
        anchors.fill: parent
        orientation: Qt.Vertical

        SplitView {
            SplitView.fillHeight: true
            orientation: Qt.Horizontal

            // ---------- App panel ----------
            Pane {
                SplitView.preferredWidth: 320
                SplitView.minimumWidth: 260
                ColumnLayout {
                    anchors.fill: parent
                    spacing: 10
                    Label { text: "Caving app"; font.pixelSize: 16; font.bold: true }
                    Label {
                        text: win.connected ? (mgr.appVersion || "…") : "Connect a phone"
                        color: Material.accent
                    }
                    Label { text: "APK file"; opacity: 0.7 }
                    RowLayout {
                        Layout.fillWidth: true
                        TextField {
                            id: apkField
                            Layout.fillWidth: true
                            text: mgr.apkPath
                            placeholderText: "Choose an .apk"
                            onEditingFinished: mgr.apkPath = text
                        }
                        Button { text: "…"; onClicked: apkDialog.open() }
                    }
                    Button {
                        text: "Install APK"
                        Layout.fillWidth: true
                        highlighted: true
                        enabled: win.connected && !mgr.busy && mgr.apkPath !== ""
                        onClicked: mgr.installApk()
                    }
                    Button {
                        text: "Build debug APK && install"
                        Layout.fillWidth: true
                        enabled: win.connected && !mgr.busy
                        onClicked: mgr.buildAndInstall()
                    }
                    RowLayout {
                        Layout.fillWidth: true
                        Button { text: "Launch"; Layout.fillWidth: true; enabled: win.connected && !mgr.busy; onClicked: mgr.launchApp() }
                        Button { text: "Force stop"; Layout.fillWidth: true; enabled: win.connected && !mgr.busy; onClicked: mgr.stopApp() }
                    }
                    Item { Layout.fillHeight: true }
                    Label {
                        Layout.fillWidth: true
                        wrapMode: Text.WordWrap
                        opacity: 0.6
                        font.pixelSize: 12
                        text: "File management needs a debug build of the caving app " +
                              "(the one built by Gradle's assembleDebug). Drag files or folders " +
                              "from Explorer onto the library to upload them."
                    }
                }
            }

            // ---------- Library panel ----------
            Pane {
                SplitView.fillWidth: true
                ColumnLayout {
                    anchors.fill: parent
                    spacing: 8

                    RowLayout {
                        Layout.fillWidth: true
                        Button { text: "↑ Up"; enabled: win.connected && !mgr.busy && mgr.currentPath !== ""; onClicked: mgr.goUp() }
                        // Breadcrumbs
                        Flow {
                            Layout.fillWidth: true
                            spacing: 2
                            Button {
                                flat: true
                                text: "Library"
                                enabled: win.connected && !mgr.busy
                                onClicked: mgr.goTo("")
                            }
                            Repeater {
                                model: mgr.currentPath === "" ? [] : mgr.currentPath.split("/")
                                delegate: Row {
                                    Label { text: "/"; anchors.verticalCenter: parent.verticalCenter; opacity: 0.5 }
                                    Button {
                                        flat: true
                                        text: modelData
                                        enabled: win.connected && !mgr.busy
                                        onClicked: mgr.goTo(mgr.currentPath.split("/").slice(0, index + 1).join("/"))
                                    }
                                }
                            }
                        }
                    }

                    Flow {
                        Layout.fillWidth: true
                        spacing: 6
                        enabled: win.connected && !mgr.busy
                        Button { text: "Upload files"; onClicked: uploadFilesDialog.open() }
                        Button { text: "Upload folder"; onClicked: uploadFolderDialog.open() }
                        Button { text: "New folder"; onClicked: { nameDialog.mode = "new"; nameField.text = ""; nameDialog.open() } }
                        Button {
                            text: "Rename"
                            enabled: win.selectedCount === 1
                            onClicked: { nameDialog.mode = "rename"; nameField.text = win.selectedNames()[0]; nameDialog.open() }
                        }
                        Button { text: "Download"; enabled: win.selectedCount > 0; onClicked: downloadDialog.open() }
                        Button { text: "Delete"; enabled: win.selectedCount > 0; onClicked: deleteDialog.open() }
                        Button { text: "Refresh"; onClicked: mgr.refreshFiles() }
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        color: drop.containsDrag ? "#1A2A1A" : "#0B0B0B"
                        border.color: drop.containsDrag ? Material.accent : "#222222"
                        radius: 6

                        ListView {
                            id: list
                            anchors.fill: parent
                            anchors.margins: 4
                            clip: true
                            model: win.entries
                            ScrollBar.vertical: ScrollBar {}
                            delegate: ItemDelegate {
                                width: list.width
                                highlighted: !!win.selected[modelData.name]
                                onClicked: win.toggle(modelData.name)
                                onDoubleClicked: {
                                    if (modelData.dir) mgr.openFolder(modelData.name)
                                }
                                contentItem: RowLayout {
                                    spacing: 12
                                    CheckBox {
                                        checked: !!win.selected[modelData.name]
                                        onClicked: win.toggle(modelData.name)
                                    }
                                    Label {
                                        text: modelData.dir ? "DIR" : modelData.name.split(".").pop().toUpperCase().slice(0, 4)
                                        color: modelData.dir ? "#8D6E63" : "#90A4AE"
                                        font.bold: true
                                        Layout.preferredWidth: 40
                                    }
                                    Label { text: modelData.name; Layout.fillWidth: true; elide: Text.ElideMiddle }
                                    Label {
                                        text: modelData.dir ? "" : win.formatSize(modelData.size)
                                        opacity: 0.6
                                        Layout.preferredWidth: 80
                                        horizontalAlignment: Text.AlignRight
                                    }
                                    Label {
                                        text: new Date(modelData.modified * 1000).toLocaleString(Qt.locale(), "d MMM yyyy HH:mm")
                                        opacity: 0.6
                                        Layout.preferredWidth: 140
                                    }
                                    Button {
                                        visible: modelData.dir
                                        flat: true
                                        text: "Open ›"
                                        onClicked: mgr.openFolder(modelData.name)
                                    }
                                }
                            }
                            Label {
                                anchors.centerIn: parent
                                visible: list.count === 0
                                opacity: 0.5
                                text: !win.connected ? "No phone connected" :
                                      mgr.busy ? "Working…" : "Empty folder. Drop files here to upload."
                            }
                        }

                        DropArea {
                            id: drop
                            anchors.fill: parent
                            enabled: win.connected && !mgr.busy
                            onDropped: (d) => { if (d.hasUrls) mgr.upload(win.urlsToJson(d.urls)) }
                        }
                    }
                    Label {
                        text: win.entries.length + " items" + (win.selectedCount ? ", " + win.selectedCount + " selected" : "")
                        opacity: 0.6
                    }
                }
            }
        }

        // ---------- Log ----------
        Pane {
            SplitView.preferredHeight: 160
            SplitView.minimumHeight: 60
            ColumnLayout {
                anchors.fill: parent
                RowLayout {
                    Label { text: "Log"; font.bold: true; Layout.fillWidth: true }
                    Button { text: "Clear"; flat: true; onClicked: mgr.clearLog() }
                }
                ScrollView {
                    id: logScroll
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    TextArea {
                        readOnly: true
                        text: mgr.log
                        font.family: "Consolas"
                        font.pixelSize: 12
                        wrapMode: TextEdit.Wrap
                        onTextChanged: cursorPosition = length
                    }
                }
            }
        }
    }

    // ---------- Dialogs ----------
    FileDialog {
        id: apkDialog
        title: "Choose the caving app APK"
        nameFilters: ["Android package (*.apk)"]
        onAccepted: mgr.setApkUrl(selectedFile.toString())
    }
    FileDialog {
        id: uploadFilesDialog
        title: "Upload files to the phone"
        fileMode: FileDialog.OpenFiles
        nameFilters: ["Documents (*.pdf *.png *.jpg *.jpeg *.webp *.md *.txt)", "All files (*)"]
        onAccepted: mgr.upload(win.urlsToJson(selectedFiles))
    }
    FolderDialog {
        id: uploadFolderDialog
        title: "Upload a folder to the phone"
        onAccepted: mgr.upload(JSON.stringify([selectedFolder.toString()]))
    }
    FolderDialog {
        id: downloadDialog
        title: "Download to…"
        onAccepted: mgr.download(JSON.stringify(win.selectedNames()), selectedFolder.toString())
    }

    Dialog {
        id: nameDialog
        property string mode: "new"
        title: mode === "new" ? "New folder" : "Rename"
        anchors.centerIn: parent
        modal: true
        standardButtons: Dialog.Ok | Dialog.Cancel
        TextField {
            id: nameField
            width: 320
            focus: true
            onAccepted: nameDialog.accept()
        }
        onAccepted: {
            var n = nameField.text.trim()
            if (n === "") return
            if (mode === "new") mgr.makeFolder(n)
            else mgr.renameEntry(win.selectedNames()[0], n)
        }
    }

    Dialog {
        id: deleteDialog
        title: "Delete from the phone?"
        anchors.centerIn: parent
        modal: true
        standardButtons: Dialog.Yes | Dialog.No
        Label {
            width: 360
            wrapMode: Text.WordWrap
            text: "Permanently delete " + win.selectedCount + " item(s) from the phone's library?\n\n" +
                  win.selectedNames().slice(0, 8).join("\n") + (win.selectedCount > 8 ? "\n…" : "")
        }
        onAccepted: mgr.deleteEntries(JSON.stringify(win.selectedNames()))
    }
}
