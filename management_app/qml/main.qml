import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Dialogs
import QtQuick.Pdf
import com.caving.manager

ApplicationWindow {
    id: win
    width: 980
    height: 640
    visible: true
    title: "Caving Manager"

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
    readonly property var typeLabels: ({ survey: "Survey", route: "Route desc.", topo: "Rigging topo" })
    function selectionIsFiles() {
        var names = selectedNames()
        if (names.length === 0) return false
        return names.every(n => { var e = entries.find(x => x.name === n); return e && !e.dir })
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
            Label { text: "Phone:" }
            ComboBox {
                id: deviceBox
                Layout.preferredWidth: 320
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
            Item { Layout.fillWidth: true }
            Button {
                text: mgr.adbManaged ? "Update adb…" : "Install adb…"
                visible: !mgr.adbFound || mgr.adbManaged
                highlighted: !mgr.adbFound
                enabled: !mgr.busy
                onClicked: adbDialog.open()
            }
        }
    }

    footer: ToolBar {
        RowLayout {
            anchors.fill: parent
            anchors.leftMargin: 12
            anchors.rightMargin: 12
            ProgressBar { indeterminate: true; visible: mgr.busy; Layout.preferredWidth: 100 }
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
                    Label { text: "Caving app"; font.bold: true }
                    Label { text: win.connected ? (mgr.appVersion || "…") : "Connect a phone" }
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
                        opacity: 0.7
                        text: "Double-click a folder to open it, or a file to view it. Drag files or folders from Explorer onto the list to upload. " +
                              "File management needs a debug build of the caving app."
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
                        TextField {
                            Layout.fillWidth: true
                            readOnly: true
                            text: "Library/" + mgr.currentPath
                        }
                    }

                    Flow {
                        Layout.fillWidth: true
                        spacing: 6
                        enabled: win.connected && !mgr.busy
                        Button { text: "Upload files"; onClicked: uploadFilesDialog.open() }
                        Button { text: "Upload folder"; onClicked: uploadFolderDialog.open() }
                        Button { text: "Convert route PDF…"; onClicked: convertDialog.open() }
                        Button { text: "New folder"; onClicked: { nameDialog.mode = "new"; nameField.text = ""; nameDialog.open() } }
                        Button {
                            text: "Rename"
                            enabled: win.selectedCount === 1
                            onClicked: { nameDialog.mode = "rename"; nameField.text = win.selectedNames()[0]; nameDialog.open() }
                        }
                        Button {
                            id: markButton
                            text: "Mark as ▾"
                            enabled: win.selectionIsFiles()
                            onClicked: markMenu.popup(markButton, 0, markButton.height)
                            Menu {
                                id: markMenu
                                MenuItem { text: "Survey"; onTriggered: mgr.markEntries(JSON.stringify(win.selectedNames()), "survey") }
                                MenuItem { text: "Route description"; onTriggered: mgr.markEntries(JSON.stringify(win.selectedNames()), "route") }
                                MenuItem { text: "Rigging topo"; onTriggered: mgr.markEntries(JSON.stringify(win.selectedNames()), "topo") }
                                MenuSeparator {}
                                MenuItem { text: "Clear mark"; onTriggered: mgr.markEntries(JSON.stringify(win.selectedNames()), "") }
                            }
                        }
                        Button { text: "View"; enabled: win.selectedCount === 1 && win.selectionIsFiles(); onClicked: mgr.preview(win.selectedNames()[0]) }
                        Button { text: "Download"; enabled: win.selectedCount > 0; onClicked: downloadDialog.open() }
                        Button { text: "Delete"; enabled: win.selectedCount > 0; onClicked: deleteDialog.open() }
                        Button { text: "Refresh"; onClicked: mgr.refreshFiles() }
                    }

                    Rectangle {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        color: "white"
                        border.color: drop.containsDrag ? palette.highlight : "#a0a0a0"
                        border.width: drop.containsDrag ? 2 : 1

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
                                    else mgr.preview(modelData.name)
                                }
                                contentItem: RowLayout {
                                    spacing: 12
                                    CheckBox {
                                        checked: !!win.selected[modelData.name]
                                        onClicked: win.toggle(modelData.name)
                                    }
                                    Label {
                                        text: modelData.dir ? "DIR" : modelData.name.split(".").pop().toUpperCase().slice(0, 4)
                                        opacity: 0.7
                                        Layout.preferredWidth: 40
                                    }
                                    Label { text: modelData.name; Layout.fillWidth: true; elide: Text.ElideMiddle }
                                    Label {
                                        text: win.typeLabels[modelData.type] || ""
                                        Layout.preferredWidth: 90
                                    }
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
                    Label { text: "Log"; Layout.fillWidth: true }
                    Button { text: "Clear"; onClicked: mgr.clearLog() }
                }
                ScrollView {
                    id: logScroll
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    TextArea {
                        readOnly: true
                        text: mgr.log
                        font.family: "Consolas"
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
    FileDialog {
        id: convertDialog
        title: "Convert a PDF route description for the phone"
        nameFilters: ["PDF documents (*.pdf)"]
        onAccepted: mgr.convertPdf(selectedFile.toString())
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

    Dialog {
        id: adbDialog
        title: mgr.adbManaged ? "Update adb?" : "Download adb from Google?"
        anchors.centerIn: parent
        modal: true
        standardButtons: Dialog.Ok | Dialog.Cancel
        Label {
            width: 440
            wrapMode: Text.WordWrap
            textFormat: Text.StyledText
            onLinkActivated: link => Qt.openUrlExternally(link)
            text: (mgr.adbManaged
                    ? "This downloads the newest stable Android SDK Platform-Tools from Google and replaces the copy the manager installed earlier."
                    : "The manager needs <b>adb</b> to talk to the phone, and none was found on this PC. " +
                      "It can download Google's Android SDK Platform-Tools (about 10 MB) into your user folder.") +
                  "<br><br>The download is checked against the size and SHA-1 in Google's SDK index. " +
                  "Platform-Tools are covered by the <a href=\"https://developer.android.com/studio/terms\">Android SDK License Agreement</a>; " +
                  "pressing OK means you accept it." +
                  (Qt.platform.os === "linux"
                    ? "<br><br>On Linux the phone also needs udev rules (e.g. the <i>android-udev</i> package), which need root and can't be installed from here."
                    : "")
        }
        onAccepted: mgr.installAdb()
    }

    // ---------- Viewer ----------
    Connections {
        target: mgr
        function onPreviewSerialChanged() { viewer.show(); viewer.raise(); viewer.requestActivate() }
    }

    Window {
        id: viewer
        // Its own top-level window, so it doesn't sit on top of the main window.
        transientParent: null
        width: 1000
        height: 760
        title: mgr.previewTitle + " - Caving Manager"
        readonly property var toc: JSON.parse(mgr.previewTocJson)
        color: palette.window

        Loader {
            anchors.fill: parent
            sourceComponent: mgr.previewKind === "pdf" ? pdfView
                           : mgr.previewKind === "image" ? imageView
                           : (mgr.previewKind === "markdown" || mgr.previewKind === "text") ? textView : null
        }

        Component {
            id: pdfView
            PdfMultiPageView {
                document: PdfDocument { source: mgr.previewUrl }
            }
        }

        Component {
            id: imageView
            ColumnLayout {
                spacing: 0
                ToolBar {
                    Layout.fillWidth: true
                    RowLayout {
                        Button { text: "Fit"; onClicked: imgFlick.fit() }
                        Button { text: "100%"; onClicked: imgFlick.zoom = 1 }
                        Button { text: "Zoom in"; onClicked: imgFlick.zoom *= 1.5 }
                        Button { text: "Zoom out"; onClicked: imgFlick.zoom /= 1.5 }
                        Label { text: "Ctrl + wheel to zoom"; opacity: 0.6 }
                    }
                }
                Flickable {
                    id: imgFlick
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    clip: true
                    property real zoom: 1
                    function fit() {
                        if (img.implicitWidth > 0)
                            zoom = Math.min(width / img.implicitWidth, height / img.implicitHeight)
                    }
                    contentWidth: Math.max(width, img.implicitWidth * zoom)
                    contentHeight: Math.max(height, img.implicitHeight * zoom)
                    ScrollBar.vertical: ScrollBar {}
                    ScrollBar.horizontal: ScrollBar {}
                    Image {
                        id: img
                        source: mgr.previewUrl
                        // Huge survey scans are loaded downscaled, keeping memory sensible.
                        sourceSize: Qt.size(8192, 8192)
                        width: implicitWidth * imgFlick.zoom
                        height: implicitHeight * imgFlick.zoom
                        anchors.centerIn: parent
                        smooth: true
                        mipmap: true
                        onStatusChanged: if (status === Image.Ready) imgFlick.fit()
                    }
                    WheelHandler {
                        acceptedModifiers: Qt.ControlModifier
                        onWheel: (e) => imgFlick.zoom *= e.angleDelta.y > 0 ? 1.15 : 1 / 1.15
                    }
                }
            }
        }

        Component {
            id: textView
            RowLayout {
                spacing: 0
                // Contents: click a heading to jump to it.
                ListView {
                    id: tocList
                    visible: viewer.toc.length > 1
                    Layout.preferredWidth: 280
                    Layout.fillHeight: true
                    clip: true
                    model: viewer.toc
                    ScrollBar.vertical: ScrollBar {}
                    header: Label { text: "Contents"; font.bold: true; padding: 8 }
                    delegate: ItemDelegate {
                        width: tocList.width
                        text: modelData.title
                        font.bold: modelData.level <= 2
                        leftPadding: 8 + (modelData.level - 1) * 14
                        onClicked: textPane.jumpTo(index)
                    }
                }
                ScrollView {
                    id: textPane
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    // Positions of each heading in the plain text, found in order (a title can
                    // also appear earlier, e.g. in a route list).
                    property var positions: []
                    function jumpTo(i) {
                        if (positions.length === 0) {
                            var plain = doc.getText(0, doc.length), from = 0, out = []
                            for (var k = 0; k < viewer.toc.length; k++) {
                                var p = plain.indexOf(viewer.toc[k].title, from)
                                out.push(p < 0 ? from : p)
                                if (p >= 0) from = p + 1
                            }
                            positions = out
                        }
                        contentItem.contentY = Math.max(0, doc.positionToRectangle(positions[i]).y - 8)
                    }
                    TextArea {
                        id: doc
                        readOnly: true
                        textFormat: TextEdit.RichText
                        baseUrl: mgr.previewBaseUrl
                        // Pictures are written at a fixed width; fit them to the window instead.
                        text: mgr.previewHtml.replace(/width="760"/g, 'width="' + Math.max(200, Math.floor(textPane.width - 56)) + '"')
                        onTextChanged: textPane.positions = []
                        wrapMode: TextEdit.Wrap
                        leftPadding: 16
                        rightPadding: 16
                        background: Rectangle { color: "white" }
                        color: "black"
                        selectByMouse: true
                    }
                }
            }
        }
    }
}
