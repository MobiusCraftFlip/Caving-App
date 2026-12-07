import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Dialogs
import QtQuick.Pdf
import QtQuick.Shapes
import com.caving.manager

ApplicationWindow {
    id: win
    width: 1200
    height: 800
    visible: true
    title: "Caving Manager"

    Manager { id: mgr }

    readonly property var devices: JSON.parse(mgr.devicesJson)
    readonly property var entries: JSON.parse(mgr.entriesJson)
    readonly property bool connected: mgr.device !== ""
    // The library being browsed: the phone's, or the cloud's (paths under "@cloud", see src/cloud.rs).
    readonly property bool inCloud: mgr.currentPath === "@cloud" || mgr.currentPath.startsWith("@cloud/")
    readonly property var cloud: JSON.parse(mgr.cloudJson)
    // The library shown can be used: a phone is connected, or the cloud is set up.
    readonly property bool libraryReady: inCloud ? cloud.complete : connected
    readonly property string libraryName: inCloud ? "the cloud" : "the phone"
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
    function selectOnly(name) { var s = {}; s[name] = true; selected = s; selectedCount = 1 }
    // Library paths in and above the current folder ("@cloud" is the cloud library's root).
    function childPath(name) { return mgr.currentPath === "" ? name : mgr.currentPath + "/" + name }
    readonly property bool atRoot: mgr.currentPath === "" || mgr.currentPath === "@cloud"
    readonly property string parentPath: {
        var i = mgr.currentPath.lastIndexOf("/")
        return i < 0 ? (mgr.currentPath === "@cloud" ? "@cloud" : "") : mgr.currentPath.slice(0, i)
    }
    // How a library path is shown: "Library/Caves/ExamplePot" or "Cloud/Caves/ExamplePot".
    function shownPath(p) {
        if (p === "@cloud" || p.startsWith("@cloud/")) return "Cloud/" + p.replace(/^@cloud\/?/, "")
        return "Library/" + p
    }
    // Moves entries of the current folder into folder `dest` (does nothing for a drop where they already are).
    function moveTo(names, dest) {
        if (names.length === 0 || dest === mgr.currentPath) return
        mgr.moveEntries(JSON.stringify(names), dest)
    }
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

    // ---------- Tabs ----------
    // Tab 0 is the phone and its library; each opened file gets a tab after it, identified by
    // its library path (`key`). Opening a file that's already open just switches to its tab.
    ListModel { id: docs }      // {key, title, params (the preview as JSON)}
    property int insertAt: -1   // where the next opened file's tab goes (-1 = at the end)

    function tabOf(key) {
        for (var i = 0; i < docs.count; i++) if (docs.get(i).key === key) return i
        return -1
    }
    function showDoc(i) { tabs.currentIndex = i + 1 }
    // Opens a file in the current library folder.
    function view(name) {
        var key = mgr.currentPath === "" ? name : mgr.currentPath + "/" + name
        var i = tabOf(key)
        if (i >= 0) { showDoc(i); return }
        insertAt = -1
        mgr.preview(name)
    }
    // Opens a topo linked from a survey (`rel` relative to the survey's folder `dir`), in a tab
    // right after the survey's.
    function openTopo(dir, rel) {
        var parts = dir === "" ? [] : dir.split("/")
        for (var c of rel.split("/")) {
            if (c === "..") parts.pop(); else if (c !== "" && c !== ".") parts.push(c)
        }
        var i = tabOf(parts.join("/"))
        if (i >= 0) { showDoc(i); return }
        insertAt = tabs.currentIndex     // the survey's tab is tabs.currentIndex - 1
        mgr.previewTopo(dir, rel)
    }
    function closeDoc(i) {
        var page = docPages.itemAt(i)
        if (page && page.dirty && page.kind === "toml") {
            showDoc(i)
            unsavedNote.index = i
            unsavedNote.open()
            return
        }
        if (page && page.dirty) {
            page.save()
            if (page.saveRefused) { showDoc(i); busyNote.open(); return }
        }
        closeNow(i)
    }
    function closeNow(i) {
        var wasCurrent = tabs.currentIndex === i + 1
        docs.remove(i)
        if (wasCurrent) tabs.currentIndex = Math.min(i + 1, docs.count)
    }

    Connections {
        target: mgr
        function onPreviewSerialChanged() {
            var p = {
                kind: mgr.previewKind, title: mgr.previewTitle, url: mgr.previewUrl,
                baseUrl: mgr.previewBaseUrl, html: mgr.previewHtml, toc: JSON.parse(mgr.previewTocJson),
                map: mgr.previewMapJson !== "" ? JSON.parse(mgr.previewMapJson) : null,
                image: mgr.previewImageJson !== "" ? JSON.parse(mgr.previewImageJson) : null,
                ocr: mgr.previewOcrJson !== "" ? JSON.parse(mgr.previewOcrJson) : null
            }
            var i = win.tabOf(mgr.previewPath)
            if (i < 0) {
                i = win.insertAt >= 0 && win.insertAt <= docs.count ? win.insertAt : docs.count
                docs.insert(i, { key: mgr.previewPath, title: (mgr.previewPath.startsWith("@cloud/") ? "☁ " : "") + mgr.previewTitle,
                                 params: JSON.stringify(p) })
            }
            win.insertAt = -1
            win.showDoc(i)
        }
    }

    Shortcut { sequence: "Ctrl+Tab"; onActivated: tabs.currentIndex = (tabs.currentIndex + 1) % tabs.count }
    Shortcut { sequences: ["Ctrl+Shift+Tab", "Ctrl+Backtab"]; onActivated: tabs.currentIndex = (tabs.currentIndex + tabs.count - 1) % tabs.count }
    Shortcut { sequence: "Ctrl+W"; enabled: tabs.currentIndex > 0; onActivated: win.closeDoc(tabs.currentIndex - 1) }

    Dialog {
        id: unsavedNote
        property int index: -1
        readonly property var page: index >= 0 ? docPages.itemAt(index) : null
        anchors.centerIn: parent
        modal: true
        title: "Save changes?"
        width: 420
        standardButtons: Dialog.Save | Dialog.Discard | Dialog.Cancel
        Label {
            width: parent.width
            wrapMode: Text.Wrap
            text: unsavedNote.page ? unsavedNote.page.docTitle + " has changes that aren't saved on the phone."
                                     + (unsavedNote.page.tomlProblem !== "" ? "\nThey can't be saved until the problem shown is fixed." : "") : ""
        }
        Component.onCompleted: standardButton(Dialog.Save).enabled = Qt.binding(() => !!page && page.tomlProblem === "" && !mgr.busy)
        onAccepted: { page.save(); if (!page.saveRefused) win.closeNow(index) }
        onDiscarded: { close(); win.closeNow(index) }
    }

    Dialog {
        id: busyNote
        anchors.centerIn: parent
        modal: true
        title: "Not saved yet"
        standardButtons: Dialog.Ok
        Label { text: "The manager is busy, so the topo marks and routes couldn't be saved.\nWait for it to finish, then close the tab again." }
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

    header: TabBar {
        id: tabs
        TabButton { text: "Phone"; width: implicitWidth + 24 }
        Repeater {
            model: docs
            TabButton {
                id: tabButton
                required property int index
                required property string title
                width: Math.min(implicitWidth, 280)
                ToolTip.visible: hovered && tabLabel.truncated
                ToolTip.delay: 600
                ToolTip.text: title
                contentItem: RowLayout {
                    spacing: 4
                    Label {
                        id: tabLabel
                        text: tabButton.title
                        elide: Text.ElideMiddle
                        Layout.fillWidth: true
                        Layout.maximumWidth: 220
                        font.bold: tabButton.checked
                    }
                    ToolButton {
                        text: "×"
                        implicitWidth: 22
                        implicitHeight: 22
                        padding: 0
                        ToolTip.visible: hovered
                        ToolTip.delay: 600
                        ToolTip.text: "Close (Ctrl+W)"
                        onClicked: win.closeDoc(tabButton.index)
                    }
                }
                TapHandler { acceptedButtons: Qt.MiddleButton; onTapped: win.closeDoc(tabButton.index) }
            }
        }
    }

    StackLayout {
        anchors.fill: parent
        currentIndex: tabs.currentIndex

    // ---------- Phone tab ----------
    ColumnLayout {
        spacing: 0
    ToolBar {
        Layout.fillWidth: true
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

    SplitView {
        Layout.fillWidth: true
        Layout.fillHeight: true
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
                    Button {
                        text: "Build release APK && install"
                        Layout.fillWidth: true
                        enabled: win.connected && !mgr.busy
                        onClicked: mgr.buildReleaseAndInstall()
                        ToolTip.visible: hovered
                        ToolTip.delay: 600
                        ToolTip.text: "Minified and optimised; signed with the same key as debug builds, so it installs over them"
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
                        text: "Double-click a folder to open it, or a file to view it. Drag files or folders from the file manager onto the list to upload, or drag rows onto a folder (or ↑ Up) to move them. " +
                              "Open the caving app once after installing it, so its library folder exists."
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
                        ButtonGroup { id: sourceGroup }
                        Button {
                            text: "Phone library"
                            checkable: true
                            checked: !win.inCloud
                            ButtonGroup.group: sourceGroup
                            enabled: !mgr.busy
                            onClicked: if (win.inCloud) mgr.goTo("")
                            ToolTip.visible: hovered
                            ToolTip.delay: 600
                            ToolTip.text: "The library on the phone connected by USB"
                        }
                        Button {
                            text: "☁ Cloud library"
                            checkable: true
                            checked: win.inCloud
                            ButtonGroup.group: sourceGroup
                            enabled: !mgr.busy
                            onClicked: {
                                if (!win.cloud.complete) { checked = false; cloudDialog.openSettings(); return }
                                if (!win.inCloud) mgr.goTo("@cloud")
                            }
                            ToolTip.visible: hovered
                            ToolTip.delay: 600
                            ToolTip.text: win.cloud.complete ? "The shared library in " + win.cloud.bucket + " that phones sync with"
                                                             : "Set up the shared library in an S3 bucket"
                        }
                        Button { text: "Cloud settings…"; enabled: !mgr.busy; onClicked: cloudDialog.openSettings() }
                        Item { Layout.fillWidth: true }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        Button {
                            id: upButton
                            text: "↑ Up"
                            enabled: win.libraryReady && !mgr.busy && !win.atRoot
                            highlighted: upDrop.containsDrag
                            onClicked: mgr.goUp()
                            ToolTip.visible: upDrop.containsDrag
                            ToolTip.text: "Move to " + win.shownPath(win.parentPath)
                            // Drop dragged rows here to move them up a folder.
                            DropArea {
                                id: upDrop
                                anchors.fill: parent
                                keys: ["caving-entries"]
                                enabled: upButton.enabled
                                onDropped: (d) => win.moveTo(d.source.names, win.parentPath)
                            }
                        }
                        TextField {
                            Layout.fillWidth: true
                            readOnly: true
                            text: win.shownPath(mgr.currentPath)
                        }
                    }

                    Flow {
                        Layout.fillWidth: true
                        spacing: 6
                        enabled: win.libraryReady && !mgr.busy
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
                            text: "Move to…"
                            enabled: win.selectedCount > 0
                            onClicked: moveDialog.openFor(win.selectedNames())
                            ToolTip.visible: hovered
                            ToolTip.delay: 600
                            ToolTip.text: "Move the selected items to another folder (or drag them onto a folder, or onto ↑ Up)"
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
                        Button { text: "View"; enabled: win.selectedCount === 1 && win.selectionIsFiles(); onClicked: win.view(win.selectedNames()[0]) }
                        Button { text: "Download"; enabled: win.selectedCount > 0; onClicked: downloadDialog.open() }
                        Button { text: "Delete"; enabled: win.selectedCount > 0; onClicked: deleteDialog.open() }
                        Button { text: "Refresh"; onClicked: mgr.refreshFiles() }
                    }

                    Rectangle {
                        id: listFrame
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
                            // Dragging a row moves files, so the mouse doesn't scroll the list by dragging; the wheel does.
                            interactive: false
                            WheelHandler {
                                acceptedDevices: PointerDevice.Mouse | PointerDevice.TouchPad
                                onWheel: (e) => {
                                    var dy = e.pixelDelta.y !== 0 ? e.pixelDelta.y : e.angleDelta.y / 2
                                    list.contentY = Math.max(list.originY, Math.min(list.originY + list.contentHeight - list.height, list.contentY - dy))
                                }
                            }
                            delegate: ItemDelegate {
                                id: row
                                width: list.width
                                highlighted: !!win.selected[modelData.name] || rowDrop.containsDrag
                                opacity: dragProxy.active && dragProxy.names.indexOf(modelData.name) >= 0 ? 0.5 : 1
                                onClicked: win.toggle(modelData.name)
                                // Drag rows onto a folder to move them there.
                                DragHandler {
                                    id: rowDrag
                                    target: null
                                    enabled: win.libraryReady && !mgr.busy
                                    grabPermissions: PointerHandler.CanTakeOverFromAnything
                                    onActiveChanged: {
                                        if (active) {
                                            if (!win.selected[modelData.name]) win.selectOnly(modelData.name)
                                            dragProxy.names = win.selectedNames()
                                            dragProxy.follow(centroid.scenePosition)
                                            dragProxy.active = true
                                        } else if (dragProxy.active) {
                                            dragProxy.Drag.drop()
                                            dragProxy.active = false
                                        }
                                    }
                                    onCentroidChanged: if (active) dragProxy.follow(centroid.scenePosition)
                                }
                                DropArea {
                                    id: rowDrop
                                    anchors.fill: parent
                                    keys: ["caving-entries"]
                                    enabled: modelData.dir && !win.selected[modelData.name]
                                    onDropped: (d) => win.moveTo(d.source.names, win.childPath(modelData.name))
                                }
                                onDoubleClicked: {
                                    if (modelData.dir) mgr.openFolder(modelData.name)
                                    else win.view(modelData.name)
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
                                        text: modelData.modified > 0 ? new Date(modelData.modified * 1000).toLocaleString(Qt.locale(), "d MMM yyyy HH:mm") : ""
                                        opacity: 0.6
                                        Layout.preferredWidth: 140
                                    }
                                }
                            }
                            Label {
                                anchors.centerIn: parent
                                visible: list.count === 0
                                opacity: 0.5
                                text: !win.libraryReady ? (win.inCloud ? "The cloud library isn't set up" : "No phone connected") :
                                      mgr.busy ? "Working…" : "Empty folder. Drop files here to upload."
                            }
                        }

                        DropArea {
                            id: drop
                            anchors.fill: parent
                            // Files from the desktop only; rows dragged within the list go to the folders' own drop areas.
                            keys: ["text/uri-list"]
                            enabled: win.libraryReady && !mgr.busy
                            onDropped: (d) => { if (d.hasUrls) mgr.upload(win.urlsToJson(d.urls)) }
                        }

                        // What's dragged when rows are dragged: follows the pointer, showing how many.
                        Item {
                            id: dragProxy
                            property var names: []
                            property bool active: false
                            function follow(scenePos) {
                                var p = listFrame.mapFromItem(null, scenePos.x, scenePos.y)
                                x = p.x; y = p.y
                            }
                            width: 1
                            height: 1
                            visible: active
                            Drag.active: active
                            Drag.keys: ["caving-entries"]
                            Drag.source: dragProxy
                            Rectangle {
                                x: 14
                                y: 8
                                width: dragLabel.implicitWidth + 16
                                height: dragLabel.implicitHeight + 8
                                radius: 4
                                color: palette.highlight
                                Label {
                                    id: dragLabel
                                    anchors.centerIn: parent
                                    color: palette.highlightedText
                                    text: dragProxy.names.length === 1 ? "Move " + dragProxy.names[0] : "Move " + dragProxy.names.length + " items"
                                }
                            }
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
    }

    // ---------- File tabs ----------
    Repeater {
        id: docPages
        model: docs
        delegate: viewerComponent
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
        title: "Upload files to " + win.libraryName
        fileMode: FileDialog.OpenFiles
        nameFilters: ["Documents (*.pdf *.png *.jpg *.jpeg *.webp *.md *.txt)", "All files (*)"]
        onAccepted: mgr.upload(win.urlsToJson(selectedFiles))
    }
    FolderDialog {
        id: uploadFolderDialog
        title: "Upload a folder to " + win.libraryName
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
        title: "Delete from " + win.libraryName + "?"
        anchors.centerIn: parent
        modal: true
        contentWidth: 360
        standardButtons: Dialog.Yes | Dialog.No
        Label {
            width: 360
            wrapMode: Text.WordWrap
            text: "Permanently delete " + win.selectedCount + " item(s) from " + (win.inCloud ? "the cloud library" : "the phone's library") + "?" +
                  (win.inCloud ? " Phones remove them too when they next sync." : "") + "\n\n" +
                  win.selectedNames().slice(0, 8).join("\n") + (win.selectedCount > 8 ? "\n…" : "")
        }
        onAccepted: mgr.deleteEntries(JSON.stringify(win.selectedNames()))
    }

    // Choose a folder in the same library to move the selected items to.
    Dialog {
        id: moveDialog
        property var names: []
        property var chosen: null       // a library path ("" is the phone library's root), null until one is chosen
        property bool loading: true
        property var folders: []        // {path, label, depth, ok}
        title: "Move " + (names.length === 1 ? names[0] : names.length + " items") + " to…"
        anchors.centerIn: parent
        modal: true
        contentWidth: 440
        contentHeight: 380
        function openFor(n) {
            names = n
            chosen = null
            loading = true
            folders = []
            open()
            mgr.foldersJson = ""
            mgr.listFolders()
        }
        // Folders the items can't go to: where they are now, and into themselves.
        function allowed(path) {
            if (path === mgr.currentPath) return false
            return !names.some(n => { var p = win.childPath(n); return path === p || path.startsWith(p + "/") })
        }
        Connections {
            target: mgr
            function onFoldersJsonChanged() {
                if (!moveDialog.visible || mgr.foldersJson === "") return
                var j = JSON.parse(mgr.foldersJson)
                var root = win.inCloud ? "@cloud" : ""
                var cut = win.inCloud ? "@cloud/".length : 0
                var out = [{ path: root, label: win.inCloud ? "Cloud library" : "Library", depth: 0, ok: moveDialog.allowed(root) }]
                for (var i = 0; i < j.folders.length; i++) {
                    var p = j.folders[i], parts = p.slice(cut).split("/")
                    out.push({ path: p, label: parts[parts.length - 1], depth: parts.length, ok: moveDialog.allowed(p) })
                }
                moveDialog.folders = out
                moveDialog.loading = false
            }
        }
        ColumnLayout {
            anchors.fill: parent
            spacing: 6
            Label {
                Layout.fillWidth: true
                wrapMode: Text.WordWrap
                opacity: 0.7
                text: "Choose a folder in " + (win.inCloud ? "the cloud library" : "the phone's library") +
                      ". Document marks and topo markers go with the files."
            }
            Rectangle {
                Layout.fillWidth: true
                Layout.fillHeight: true
                color: "white"
                border.color: "#a0a0a0"
                ListView {
                    id: folderList
                    anchors.fill: parent
                    anchors.margins: 2
                    clip: true
                    model: moveDialog.folders
                    ScrollBar.vertical: ScrollBar {}
                    delegate: ItemDelegate {
                        width: folderList.width
                        enabled: modelData.ok
                        highlighted: moveDialog.chosen === modelData.path
                        leftPadding: 8 + modelData.depth * 18
                        text: (modelData.depth === 0 ? "" : "📁 ") + modelData.label +
                              (modelData.path === mgr.currentPath ? "   (here now)" : "")
                        onClicked: moveDialog.chosen = modelData.path
                        onDoubleClicked: { moveDialog.chosen = modelData.path; moveDialog.accept() }
                    }
                    Label {
                        anchors.centerIn: parent
                        visible: moveDialog.loading
                        opacity: 0.6
                        text: mgr.busy ? "Finding folders…" : "Couldn't list the folders: see the log"
                    }
                }
            }
            Label {
                Layout.fillWidth: true
                elide: Text.ElideMiddle
                text: moveDialog.chosen === null ? " " : "To: " + win.shownPath(moveDialog.chosen)
            }
        }
        footer: DialogButtonBox {
            Button {
                text: "Move"
                enabled: moveDialog.chosen !== null && !moveDialog.loading && moveDialog.allowed(moveDialog.chosen)
                DialogButtonBox.buttonRole: DialogButtonBox.AcceptRole
            }
            Button { text: "Cancel"; DialogButtonBox.buttonRole: DialogButtonBox.RejectRole }
        }
        onAccepted: win.moveTo(names, chosen)
    }

    // The cloud library's settings: an S3 bucket (any S3-compatible server).
    Dialog {
        id: cloudDialog
        title: "Cloud library"
        anchors.centerIn: parent
        modal: true
        contentWidth: 480
        property string problem: ""
        function openSettings() {
            var c = win.cloud
            endpointField.text = c.endpoint; regionField.text = c.region; bucketField.text = c.bucket
            prefixField.text = c.prefix; accessField.text = c.access_key; secretField.text = ""
            problem = ""
            open()
        }
        function settings() {
            return JSON.stringify({ endpoint: endpointField.text, region: regionField.text, bucket: bucketField.text,
                                    prefix: prefixField.text, access_key: accessField.text, secret_key: secretField.text })
        }
        // Saves; returns whether that worked.
        function store() {
            problem = mgr.saveCloud(settings())
            return problem === ""
        }
        ColumnLayout {
            anchors.fill: parent
            spacing: 8
            Label {
                Layout.fillWidth: true
                wrapMode: Text.WordWrap
                text: "The shared library lives in an S3 bucket (AWS, or your own server such as MinIO or Garage). " +
                      "Phones sync with it; here you can work on it directly."
            }
            GridLayout {
                columns: 2
                columnSpacing: 10
                Layout.fillWidth: true
                Label { text: "Server" }
                TextField { id: endpointField; Layout.fillWidth: true; placeholderText: "https://s3.example.org or http://192.168.1.10:9000" }
                Label { text: "Region" }
                TextField { id: regionField; Layout.fillWidth: true; placeholderText: "us-east-1 (Garage: garage)" }
                Label { text: "Bucket" }
                TextField { id: bucketField; Layout.fillWidth: true }
                Label { text: "Folder" }
                TextField { id: prefixField; Layout.fillWidth: true; placeholderText: "Optional: a folder in the bucket for the library" }
                Label { text: "Access key" }
                TextField { id: accessField; Layout.fillWidth: true }
                Label { text: "Secret key" }
                TextField {
                    id: secretField
                    Layout.fillWidth: true
                    echoMode: TextInput.Password
                    placeholderText: win.cloud.has_secret ? "Saved (type to change it)" : ""
                }
            }
            Label {
                Layout.fillWidth: true
                visible: cloudDialog.problem !== ""
                wrapMode: Text.WordWrap
                color: "#c0392b"
                text: cloudDialog.problem
            }
            Label {
                Layout.fillWidth: true
                wrapMode: Text.WordWrap
                opacity: 0.7
                text: "The keys are kept in your user settings on this PC. \"Send to phone\" copies them into the caving app over USB, " +
                      "so it can sync without typing them in."
            }
            RowLayout {
                Layout.fillWidth: true
                Button {
                    text: "Send to phone"
                    enabled: win.connected && !mgr.busy
                    ToolTip.visible: hovered && !win.connected
                    ToolTip.text: "Connect a phone first"
                    onClicked: if (cloudDialog.store()) { mgr.sendCloudToPhone(); cloudDialog.close() }
                }
                Item { Layout.fillWidth: true }
                Button { text: "Cancel"; onClicked: cloudDialog.close() }
                Button { text: "Save"; onClicked: if (cloudDialog.store()) cloudDialog.close() }
                Button {
                    text: "Save && connect"
                    highlighted: true
                    enabled: !mgr.busy
                    onClicked: if (cloudDialog.store()) { mgr.testCloud(); cloudDialog.close() }
                }
            }
        }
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

    // ---------- Ctrl + wheel zoom ----------
    // A transparent layer over a view: Ctrl + wheel (or touchpad scroll) zooms by `factor` around
    // `at` (in this item's coordinates); a plain wheel passes through and scrolls the view. It
    // sits on top, so the view's own Flickable can't take the event first.
    // A dashed line between two points ([x, y] fractions of the parent), with end ticks and an
    // upright label at its middle. Lives in the survey's surface.
    component MeasureLine: Item {
        id: ml
        property var pts: []
        property color lineColour: "black"
        property string label: ""
        property real labelRotation: 0      // keeps the label upright on a rotated survey
        anchors.fill: parent
        z: 3
        readonly property var screen: pts.map(p => Qt.point(p[0] * width, p[1] * height))
        Shape {
            anchors.fill: parent
            visible: ml.screen.length >= 2
            ShapePath {
                strokeColor: "#d9ffffff"
                strokeWidth: 6
                fillColor: "transparent"
                capStyle: ShapePath.RoundCap
                PathPolyline { path: ml.screen }
            }
            ShapePath {
                strokeColor: ml.lineColour
                strokeWidth: 2.5
                strokeStyle: ShapePath.DashLine
                dashPattern: [4, 3]
                fillColor: "transparent"
                PathPolyline { path: ml.screen }
            }
        }
        Repeater {
            model: ml.screen
            delegate: Rectangle {
                required property var modelData
                x: modelData.x - 5
                y: modelData.y - 5
                width: 10
                height: 10
                radius: 5
                color: "white"
                border.color: ml.lineColour
                border.width: 2.5
            }
        }
        Label {
            visible: ml.label !== "" && ml.screen.length >= 2
            x: ml.screen.length >= 2 ? (ml.screen[0].x + ml.screen[1].x) / 2 - width / 2 : 0
            y: ml.screen.length >= 2 ? (ml.screen[0].y + ml.screen[1].y) / 2 - height - 8 : 0
            rotation: ml.labelRotation
            text: ml.label
            font.bold: true
            color: "white"
            padding: 3
            leftPadding: 6
            rightPadding: 6
            background: Rectangle { color: ml.lineColour; radius: 4 }
        }
    }

    component CtrlZoom: Item {
        signal zoom(real factor, point at)
        WheelHandler {
            target: null
            acceptedModifiers: Qt.ControlModifier
            onWheel: (e) => {
                var d = e.angleDelta.y !== 0 ? e.angleDelta.y : e.pixelDelta.y
                if (d !== 0) parent.zoom(Math.pow(1.15, d / 120), point.position)
            }
        }
    }

    // ---------- Search bar ----------
    // The text search shown above images, surveys and PDFs, with the button that finds the text
    // (OCR) in the first place. Enter / Shift+Enter go to the next / previous match.
    component SearchBar: ToolBar {
        id: sb
        property alias text: field.text
        property string status
        property string placeholder: "Search the text (Ctrl+F)"
        property bool canSearch: true
        property bool canFind: true
        property string findLabel: "Find text"
        signal next()
        signal previous()
        signal find()
        function focusField() { field.forceActiveFocus(); field.selectAll() }
        RowLayout {
            anchors.fill: parent
            anchors.leftMargin: 6
            anchors.rightMargin: 6
            TextField {
                id: field
                Layout.preferredWidth: 300
                enabled: sb.canSearch
                placeholderText: sb.placeholder
                selectByMouse: true
                Keys.onReturnPressed: (e) => (e.modifiers & Qt.ShiftModifier) ? sb.previous() : sb.next()
                Keys.onEnterPressed: (e) => (e.modifiers & Qt.ShiftModifier) ? sb.previous() : sb.next()
                Keys.onEscapePressed: text = ""
            }
            Button { text: "◀"; enabled: sb.canSearch && field.text !== ""; onClicked: sb.previous() }
            Button { text: "▶"; enabled: sb.canSearch && field.text !== ""; onClicked: sb.next() }
            Label { text: sb.status; opacity: 0.7; elide: Text.ElideRight; Layout.fillWidth: true }
            Button {
                text: sb.findLabel
                enabled: sb.canFind
                ToolTip.visible: hovered
                ToolTip.delay: 500
                ToolTip.text: "Reads the text in this document (the PDF's own text, or Tesseract OCR for images and scans)\n" +
                              "and saves it beside it on the phone (in its .toml file), so it can be searched."
                onClicked: sb.find()
            }
        }
    }

    // ---------- Deep zoom ----------
    // A big image shown the way map apps do: a downscaled overview (longer side at most 8192 px),
    // plus, once panning or zooming stops, just the visible area (with a margin) decoded at
    // screen resolution on top of it. Sized by its parent; upright (EXIF turns are applied here).
    // Without `info` ({w, h, quarter} from preview::image_info) it's a plain downscaled image.
    component DeepImage: Item {
        id: deep
        property url source
        property var info: null
        property Item viewport: null            // the Flickable it's shown in
        signal loaded()

        readonly property bool deepZoom: info !== null && info.w > 0
        readonly property real fullW: deepZoom ? info.w : 0     // stored pixels
        readonly property real fullH: deepZoom ? info.h : 0
        readonly property int quarter: deepZoom ? info.quarter : 0
        readonly property bool turned: quarter % 180 !== 0
        readonly property real overviewScale: deepZoom ? Math.min(1, 8192 / Math.max(fullW, fullH)) : 1
        implicitWidth: deepZoom ? Math.round((turned ? fullH : fullW) * overviewScale) : overview.implicitWidth
        implicitHeight: deepZoom ? Math.round((turned ? fullW : fullH) * overviewScale) : overview.implicitHeight

        property int shown: -1                  // index of the detail image on screen
        readonly property var details: [detail0, detail1]

        function clearDetail() {
            for (var i = 0; i < 2; i++) { details[i].visible = false; details[i].source = "" }
            shown = -1
        }
        onSourceChanged: clearDetail()
        onWidthChanged: settle.restart()
        Connections {
            target: deep.viewport
            function onContentXChanged() { settle.restart() }
            function onContentYChanged() { settle.restart() }
            function onWidthChanged() { settle.restart() }
            function onHeightChanged() { settle.restart() }
        }
        onRotationChanged: settle.restart()
        Timer { id: settle; interval: 250; onTriggered: deep.updateDetail() }

        function updateDetail() {
            if (!deepZoom || !viewport || overview.status !== Image.Ready || stored.width <= 0) return
            // Device pixels per stored pixel; no detail needed while the overview is sharp enough.
            var d = stored.width / fullW * Screen.devicePixelRatio
            if (d <= overviewScale * 1.05) { clearDetail(); return }
            var s = Math.min(1, d)
            // The view (plus 25% each side) in the stored image's coordinates. Mapping the
            // corners allows for any rotation in between.
            var w = viewport.width, h = viewport.height, mx = w / 4, my = h / 4
            var xs = [], ys = []
            for (var c of [[-mx, -my], [w + mx, -my], [-mx, h + my], [w + mx, h + my]]) {
                var p = stored.mapFromItem(viewport, c[0], c[1])
                xs.push(p.x); ys.push(p.y)
            }
            var x0 = Math.max(0, Math.min(...xs)) / stored.width, x1 = Math.min(stored.width, Math.max(...xs)) / stored.width
            var y0 = Math.max(0, Math.min(...ys)) / stored.height, y1 = Math.min(stored.height, Math.max(...ys)) / stored.height
            if (x1 <= x0 || y1 <= y0) return
            // Already covered sharply enough: nothing to do (small pans cost nothing).
            if (shown >= 0) {
                var cur = details[shown], a = cur.area
                if (cur.s >= s * 0.99 && a.x <= x0 && a.y <= y0 && a.x + a.width >= x1 && a.y + a.height >= y1) return
            }
            var sw = Math.round(fullW * s), sh = Math.round(fullH * s)
            var clip = Qt.rect(Math.floor(x0 * sw), Math.floor(y0 * sh), 0, 0)
            clip.width = Math.min(sw, Math.ceil(x1 * sw)) - clip.x
            clip.height = Math.min(sh, Math.ceil(y1 * sh)) - clip.y
            var next = details[shown === 0 ? 1 : 0]
            next.source = ""                    // so the changes below start one load, not three
            next.area = Qt.rect(clip.x / sw, clip.y / sh, clip.width / sw, clip.height / sh)
            next.s = s
            next.sourceSize = s < 1 ? Qt.size(sw, sh) : undefined
            next.sourceClipRect = clip
            next.source = deep.source
        }
        function detailReady(i) {
            details[i].visible = true
            var other = details[1 - i]
            other.visible = false
            other.source = ""
            shown = i
        }

        // The stored image, turned upright.
        Item {
            id: stored
            width: deep.turned ? deep.height : deep.width
            height: deep.turned ? deep.width : deep.height
            anchors.centerIn: parent
            rotation: deep.quarter

            Image {
                id: overview
                anchors.fill: parent
                source: deep.source
                asynchronous: true
                autoTransform: !deep.deepZoom
                sourceSize: deep.deepZoom ? Qt.size(Math.round(deep.fullW * deep.overviewScale), Math.round(deep.fullH * deep.overviewScale))
                                          : Qt.size(8192, 8192)
                smooth: true
                mipmap: true
                onStatusChanged: if (status === Image.Ready) { deep.loaded(); settle.restart() }
            }
            Image {
                id: detail0
                property rect area                  // fractions of the stored image
                property real s                     // scale it was decoded at
                x: area.x * stored.width; y: area.y * stored.height
                width: area.width * stored.width; height: area.height * stored.height
                visible: false
                asynchronous: true
                cache: false
                autoTransform: false
                smooth: true
                onStatusChanged: if (status === Image.Ready && source != "") deep.detailReady(0)
            }
            Image {
                id: detail1
                property rect area
                property real s
                x: area.x * stored.width; y: area.y * stored.height
                width: area.width * stored.width; height: area.height * stored.height
                visible: false
                asynchronous: true
                cache: false
                autoTransform: false
                smooth: true
                onStatusChanged: if (status === Image.Ready && source != "") deep.detailReady(1)
            }
        }
    }

    // ---------- Viewer ----------
    // One file tab's page.
    Component {
        id: viewerComponent
        Item {
            id: vw
            required property string params
            required property string key        // library path
            Component.onCompleted: load(JSON.parse(params))

            property string kind
            property string docTitle
            property string url
            property string baseUrl
            property string html
            property var toc: []
            property var imageInfo: null        // see DeepImage
            // Clockwise rotation of the view, in degrees (0, 90, 180, 270). Not saved.
            property int angle: 0
            readonly property bool sideways: angle % 180 !== 0

            // Text found in the document ({source, date, words: [[page, x, y, w, h, text], …]}), or null.
            property var ocr: null
            // Search: each word split into normalised tokens, and the matches of `query`
            // ([{page, x, y, w, h}], boxes as fractions of the page).
            readonly property var ocrTokens: {
                var out = []
                if (ocr) ocr.words.forEach((w, i) => normalise(w[5]).split(" ").forEach(t => { if (t !== "") out.push({ t: t, i: i }) }))
                return out
            }
            property string query
            property int current: -1
            readonly property var matches: findMatches(query)
            onQueryChanged: current = -1
            // Lower case, with punctuation as spaces (letters with accents are kept).
            function normalise(s) { return s.toLowerCase().replace(/[^0-9a-z\u00c0-\u024f]+/g, " ").trim() }
            // Consecutive words containing the query's words in order, on one page.
            function findMatches(q) {
                var want = normalise(q).split(" ").filter(t => t !== "")
                if (!ocr || want.length === 0) return []
                var words = ocr.words, toks = ocrTokens, out = []
                for (var i = 0; i + want.length <= toks.length; i++) {
                    var ok = true
                    for (var k = 0; k < want.length && ok; k++)
                        ok = toks[i + k].t.indexOf(want[k]) >= 0 && words[toks[i + k].i][0] === words[toks[i].i][0]
                    if (!ok) continue
                    var x0 = 1, y0 = 1, x1 = 0, y1 = 0
                    for (var j = toks[i].i; j <= toks[i + want.length - 1].i; j++) {
                        var w = words[j]
                        x0 = Math.min(x0, w[1]); y0 = Math.min(y0, w[2]); x1 = Math.max(x1, w[1] + w[3]); y1 = Math.max(y1, w[2] + w[4])
                    }
                    out.push({ page: words[toks[i].i][0], x: x0, y: y0, w: x1 - x0, h: y1 - y0 })
                }
                return out
            }
            function searchStatus() {
                if (!ocr) return "No text found yet: use Find text to search this document"
                if (query.trim() === "")
                    return ocr.words.length + " words, found " + ocr.date + " (" + ocr.source + ")"
                if (matches.length === 0) return "Not found"
                return (current >= 0 ? (current + 1) + " of " : "") + matches.length + (matches.length === 1 ? " match" : " matches") +
                       (current < 0 ? " (Enter to go to the first)" : "")
            }
            function findText() { mgr.findText(key, url) }
            Shortcut {
                sequences: [StandardKey.Find]
                enabled: vw.visible
                onActivated: if (viewLoader.item && viewLoader.item.focusSearch) viewLoader.item.focusSearch()
            }

            // A survey's rigging topo marks (see src/sidecar.rs); null for other files.
            property var map: null
            property var marks: []              // [{file, label, x, y, page?}]
            property var topoList: []           // every rigging topo, relative to the survey's folder
            property string savedMarks: "[]"    // JSON of the marks as last saved
            // Routes drawn on the survey: [{name, colour, points: [[x, y], …], page?}].
            property var routes: []
            property string savedRoutes: "[]"   // JSON of the routes as last saved (see routesToSave)
            property int selectedRoute: -1      // the one being drawn or edited (always shown)
            onSelectedRouteChanged: if (selectedRoute >= 0 && hiddenRoutes[selectedRoute]) setRouteShown(selectedRoute, true)
            // The survey's scale ({x1, y1, x2, y2, metres, page?}) or null, and as last saved.
            property var scale: null
            property string savedScale: "null"
            // The page's shape (its size at zoom 1) and number (1 = first), set by the page view.
            property size docSize: Qt.size(0, 0)
            property int viewPage: 1
            // Layers: what's drawn on the survey. Per tab, not saved.
            property bool showTopos: true
            property bool showScale: false      // the scale bar is always drawn while measuring
            property var hiddenRoutes: []       // true at a route's index when it's hidden
            readonly property int shownRoutes: routes.filter((r, i) => !hiddenRoutes[i]).length
            function setRouteShown(i, on) { var h = hiddenRoutes.slice(); h[i] = !on; hiddenRoutes = h }
            function setAllRoutesShown(on) { hiddenRoutes = on ? [] : routes.map(r => true) }
            readonly property var routeColours: ["#e53935", "#1e88e5", "#43a047", "#8e24aa", "#fb8c00", "#00acc1", "#fdd835", "#212121"]
            property bool saveRefused: false
            readonly property bool isMap: map !== null
            readonly property bool editable: isMap && !map.error
            readonly property bool dirty: (isMap && (JSON.stringify(marks) !== savedMarks || JSON.stringify(routesToSave()) !== savedRoutes
                                                     || JSON.stringify(scale) !== savedScale))
                                          || (kind === "toml" && tomlText !== savedToml)
            // A TOML file's editor: its text as edited and as last saved, and what's wrong with it.
            property string tomlText
            property string savedToml
            property string tomlProblem
            // Rigging topos in the survey's own folder that have no marker yet.
            readonly property var unplaced: topoList.filter(t => t.indexOf("/") < 0 && !marks.some(m => m.file === t))
            // A topo waiting to be put on the survey with the next click ("" = ask with the dialog).
            property string placing: ""

            function load(p) {
                imageInfo = p.image
                kind = p.kind; docTitle = p.title; url = p.url; baseUrl = p.baseUrl; toc = p.toc
                if (kind === "toml") { tomlText = savedToml = p.html; html = "" } else html = p.html
                ocr = p.ocr
                hiddenRoutes = []
                setMap(p.map)
                saveRefused = false
                placing = ""
                angle = 0
            }
            // Fixed key order, so comparing JSON tells whether anything changed.
            function markObject(file, label, x, y, page) {
                var m = { file: file, label: label, x: x, y: y }
                if (kind === "pdf") m.page = page || 1
                return m
            }
            function routeObject(name, colour, points, page) {
                var r = { name: name, colour: colour, points: points.map(p => [round5(p[0]), round5(p[1])]) }
                if (kind === "pdf") r.page = page || 1
                return r
            }
            function scaleObject(x1, y1, x2, y2, metres, page) {
                var o = { x1: round5(x1), y1: round5(y1), x2: round5(x2), y2: round5(y2), metres: metres }
                if (kind === "pdf") o.page = page || 1
                return o
            }
            function setScale(sc) { scale = sc; save() }
            // Metres per unit of the page's shape on the page shown, or 0 if it has no scale.
            readonly property real metresPerUnit: {
                if (!scale || docSize.width <= 0) return 0
                if (kind === "pdf" && (scale.page || 1) !== viewPage) return 0
                var d = Math.hypot((scale.x2 - scale.x1) * docSize.width, (scale.y2 - scale.y1) * docSize.height)
                return d > 0 ? scale.metres / d : 0
            }
            // Length in metres along points ([[x, y], …] fractions) on the page shown; -1 without a scale.
            function lengthOf(pts) {
                if (metresPerUnit <= 0) return -1
                var t = 0
                for (var k = 1; k < pts.length; k++)
                    t += Math.hypot((pts[k][0] - pts[k - 1][0]) * docSize.width, (pts[k][1] - pts[k - 1][1]) * docSize.height)
                return t * metresPerUnit
            }
            function formatMetres(m) {
                return m < 10 ? m.toFixed(1) + " m" : m < 1000 ? Math.round(m) + " m" : (m / 1000).toFixed(2) + " km"
            }
            // "340 m", or "" if it can't be worked out (no scale, or on another page).
            function routeLength(i) {
                var r = routes[i]
                if (kind === "pdf" && (r.page || 1) !== viewPage) return ""
                var m = lengthOf(r.points)
                return m >= 0 ? formatMetres(m) : ""
            }
            function round5(v) { return Math.round(Math.max(0, Math.min(1, v)) * 1e5) / 1e5 }
            // A route needs two points to be saved; one being started stays here until then.
            function routesToSave() { return routes.filter(r => r.points.length >= 2) }
            function routeName(i) { return routes[i].name !== "" ? routes[i].name : "Route " + (i + 1) }
            function routeColour(r) { return r.colour !== "" ? r.colour : routeColours[0] }
            function setMap(m) {
                map = m
                marks = map ? map.marks.map(m => markObject(m.file, m.label || "", m.x, m.y, m.page)) : []
                savedMarks = JSON.stringify(marks)
                routes = map && map.routes ? map.routes.map(r => routeObject(r.name || "", r.colour || "", r.points, r.page)) : []
                savedRoutes = JSON.stringify(routesToSave())
                scale = map && map.scale ? scaleObject(map.scale.x1, map.scale.y1, map.scale.x2, map.scale.y2, map.scale.metres, map.scale.page) : null
                savedScale = JSON.stringify(scale)
                selectedRoute = -1
                hiddenRoutes = hiddenRoutes.slice(0, routes.length)
                topoList = map ? map.topos : []
            }
            function setMarks(m) { marks = m; save() }
            // Routes change a point at a time, so they're saved once the changes pause.
            function setRoutes(r) { routes = r; saveLater.restart() }
            function changeRoute(i, f) {
                var r = routes.slice(), o = r[i]
                var c = { name: o.name, colour: o.colour, points: o.points.slice(), page: o.page }
                f(c)
                r[i] = routeObject(c.name, c.colour, c.points, c.page)
                setRoutes(r)
            }
            function newRoute(page) {
                var r = routes.slice()
                r.push(routeObject("Route " + (r.length + 1), routeColours[r.length % routeColours.length], [], page))
                routes = r
                selectedRoute = r.length - 1
            }
            // A route left with fewer than 2 points is dropped.
            function finishRoute() {
                var i = selectedRoute
                if (i >= 0 && i < routes.length && routes[i].points.length < 2) {
                    var r = routes.slice(); r.splice(i, 1)
                    var h = hiddenRoutes.slice(); h.splice(i, 1); hiddenRoutes = h
                    setRoutes(r); selectedRoute = -1
                }
            }
            function deleteRoute(i) {
                var r = routes.slice(); r.splice(i, 1)
                var h = hiddenRoutes.slice(); h.splice(i, 1); hiddenRoutes = h
                selectedRoute = -1
                setRoutes(r)
            }
            Timer { id: saveLater; interval: 800; onTriggered: if (mgr.busy) restart(); else vw.save() }
            function save() {
                if (kind === "toml") { saveRefused = !mgr.saveToml(key, tomlText); return }
                if (!isMap || !editable) return
                saveLater.stop()
                saveRefused = !mgr.saveMap(map.dir, map.survey, JSON.stringify(marks), JSON.stringify(routesToSave()), JSON.stringify(scale))
            }
            function baseName(path) { var n = path.split("/").pop(); var i = n.lastIndexOf("."); return i > 0 ? n.slice(0, i) : n }
            function markLabel(m) { return m.label !== "" ? m.label : baseName(m.file) }

            Connections {
                target: mgr
                function onMapSavedJsonChanged() {
                    var s = JSON.parse(mgr.mapSavedJson)
                    if (vw.isMap && s.dir === vw.map.dir && s.survey === vw.map.survey) { vw.savedMarks = s.marks; vw.savedRoutes = s.routes; vw.savedScale = s.scale }
                }
                function onOcrDoneJsonChanged() {
                    var d = JSON.parse(mgr.ocrDoneJson)
                    if (d.path === vw.key) vw.ocr = d.ocr
                }
                // A TOML file was saved: catch up if it's this tab's file, or this document's sidecar.
                function onTomlSavedJsonChanged() {
                    var d = JSON.parse(mgr.tomlSavedJson)
                    if (vw.kind === "toml" && d.path === vw.key) {
                        if (vw.tomlText === vw.savedToml) vw.tomlText = d.text     // unless it's being edited
                        vw.savedToml = d.text
                    } else if (d.doc === vw.key) {
                        vw.ocr = d.ocr ? JSON.parse(d.ocr) : null
                        if (!vw.dirty) vw.setMap(d.map ? JSON.parse(d.map) : null)
                    }
                }
                function onToposJsonChanged() {
                    var t = JSON.parse(mgr.toposJson)
                    if (vw.isMap && t.dir === vw.map.dir) vw.topoList = t.topos
                }
            }

            // Images, surveys, and PDFs whose text has been found use the page view (zoom, markers,
            // search highlights); other PDFs use Qt's PDF view, which searches the PDF's own text.
            Loader {
                id: viewLoader
                anchors.fill: parent
                sourceComponent: vw.isMap || vw.kind === "image" || (vw.kind === "pdf" && vw.ocr !== null) ? mapView
                               : vw.kind === "pdf" ? pdfView
                               : (vw.kind === "markdown" || vw.kind === "text") ? textView
                               : vw.kind === "toml" ? tomlView : null
            }

            Component {
                id: pdfView
                ColumnLayout {
                    spacing: 0
                    function focusSearch() { pdfSearch.focusField() }
                    ToolBar {
                        Layout.fillWidth: true
                        RowLayout {
                            Button { text: "Fit width"; onClicked: pdfPages.scaleToWidth(pdfPages.width, pdfPages.height) }
                            Button { text: "100%"; onClicked: pdfPages.resetScale() }
                            Button { text: "Zoom in"; onClicked: pdfPages.renderScale = Math.min(pdfPages.renderScale * 1.5, 20) }
                            Button { text: "Zoom out"; onClicked: pdfPages.renderScale = Math.max(pdfPages.renderScale / 1.5, 0.1) }
                            Button { text: "⟲ Rotate left"; onClicked: vw.angle = (vw.angle + 270) % 360 }
                            Button { text: "⟳ Rotate right"; onClicked: vw.angle = (vw.angle + 90) % 360 }
                            Label { text: Math.round(pdfPages.renderScale * 100) + "%   Ctrl + wheel to zoom"; opacity: 0.6 }
                        }
                    }
                    SearchBar {
                        id: pdfSearch
                        Layout.fillWidth: true
                        canFind: !mgr.busy
                        onTextChanged: pdfPages.searchString = text
                        onNext: pdfPages.searchForward()
                        onPrevious: pdfPages.searchBack()
                        onFind: vw.findText()
                        status: text === "" ? "Searches the PDF's own text. Scanned pages have none: use Find text to read them."
                              : pdfPages.searchModel.count > 0 ? (pdfPages.searchModel.currentResult + 1) + " of " + pdfPages.searchModel.count
                              : "Not found. If it's scanned, use Find text to read it."
                    }
                    PdfMultiPageView {
                        id: pdfPages
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        document: PdfDocument { source: vw.url }
                        pageRotation: vw.angle
                        CtrlZoom {
                            anchors.fill: parent
                            z: 10
                            onZoom: (f) => pdfPages.renderScale = Math.max(0.1, Math.min(pdfPages.renderScale * f, 20))
                        }
                    }
                }
            }

            // An image or PDF page: zoom, rotation, search highlights, and for a survey its rigging
            // topo markers and their sidebar.
            Component {
                id: mapView
                RowLayout {
                    spacing: 0
                    id: mapRoot
                    function focusSearch() { pageSearch.focusField() }
                    // Set scale / Measure: the points clicked so far ([x, y] fractions, up to 2).
                    property var toolPts: []
                    readonly property bool measuring: scaleButton.checked || measureButton.checked
                    // The pointer on the survey (surface coordinates), for the line to it after one click.
                    readonly property bool pointerOn: surfaceHover.hovered
                    readonly property point pointer: surfaceHover.point.position
                    // The measuring line: the clicked points, plus the pointer after the first.
                    readonly property var toolLine: toolPts.length === 1 && pointerOn
                        ? toolPts.concat([[pointer.x / surface.width, pointer.y / surface.height]]) : toolPts
                    // Hiding the route being drawn or edited finishes and deselects it first.
                    function showRoute(i, on) {
                        if (!on && vw.selectedRoute === i) { drawButton.checked = false; vw.selectedRoute = -1 }
                        if (i < vw.routes.length) vw.setRouteShown(i, on)
                    }
                    function showAllRoutes(on) {
                        if (!on) { drawButton.checked = false; vw.selectedRoute = -1 }
                        vw.setAllRoutesShown(on)
                    }
                    function uncheckOthers(keep) {
                        for (var b of [addButton, drawButton, scaleButton, measureButton]) if (b !== keep) b.checked = false
                    }
                    Shortcut {
                        sequences: ["Backspace", "Delete"]
                        enabled: vw.visible && drawButton.checked && vw.selectedRoute >= 0
                        onActivated: vw.changeRoute(vw.selectedRoute, c => c.points.pop())
                    }
                    Shortcut {
                        sequences: ["Return", "Enter"]
                        enabled: vw.visible && drawButton.checked
                        onActivated: drawButton.checked = false
                    }
                    Shortcut {
                        sequence: "Escape"
                        enabled: vw.visible && (drawButton.checked || vw.selectedRoute >= 0 || addButton.checked || mapRoot.measuring)
                        onActivated: {
                            if (mapRoot.measuring && mapRoot.toolPts.length > 0) mapRoot.toolPts = []
                            else if (mapRoot.measuring) mapRoot.uncheckOthers(null)
                            else if (drawButton.checked) drawButton.checked = false
                            else if (addButton.checked) addButton.checked = false
                            else vw.selectedRoute = -1
                        }
                    }
                    ColumnLayout {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        spacing: 0
                        ToolBar {
                            Layout.fillWidth: true
                            RowLayout {
                                anchors.fill: parent
                                Button { text: "Fit"; onClicked: flick.fit() }
                                Button { text: "Zoom in"; onClicked: flick.zoomBy(1.5) }
                                Button { text: "Zoom out"; onClicked: flick.zoomBy(1 / 1.5) }
                                Button { text: "⟲"; ToolTip.text: "Rotate left"; ToolTip.visible: hovered; onClicked: flick.rotateBy(270) }
                                Button { text: "⟳"; ToolTip.text: "Rotate right"; ToolTip.visible: hovered; onClicked: flick.rotateBy(90) }
                                Button { text: "◀"; visible: vw.kind === "pdf"; enabled: flick.page > 0; onClicked: flick.page-- }
                                Label { visible: vw.kind === "pdf"; text: "Page " + (flick.page + 1) + " / " + mapDoc.pageCount }
                                Button { text: "▶"; visible: vw.kind === "pdf"; enabled: flick.page < mapDoc.pageCount - 1; onClicked: flick.page++ }
                                ToolSeparator { visible: vw.isMap }
                                Button {
                                    id: addButton
                                    text: "Add topo marker"
                                    visible: vw.isMap
                                    checkable: true
                                    enabled: vw.editable
                                    onCheckedChanged: {
                                        if (checked) { mapRoot.uncheckOthers(addButton); vw.showTopos = true }
                                        if (checked && vw.placing === "") mgr.listTopos(vw.map.dir)
                                        if (!checked) vw.placing = ""
                                    }
                                }
                                Button {
                                    id: drawButton
                                    text: checked ? "Finish route" : vw.selectedRoute >= 0 ? "Continue route" : "Draw route"
                                    visible: vw.isMap
                                    checkable: true
                                    enabled: vw.editable
                                    ToolTip.visible: hovered
                                    ToolTip.delay: 600
                                    ToolTip.text: checked ? "Finish (Enter or Esc)" : vw.selectedRoute >= 0 ? "Add points to the end of the selected route" : "Start a new route"
                                    onCheckedChanged: {
                                        if (checked) {
                                            mapRoot.uncheckOthers(drawButton)
                                            if (vw.selectedRoute < 0) vw.newRoute(flick.page + 1)
                                            else if (vw.kind === "pdf") flick.page = (vw.routes[vw.selectedRoute].page || 1) - 1
                                        } else {
                                            vw.finishRoute()
                                        }
                                    }
                                }
                                Button {
                                    id: scaleButton
                                    text: "Set scale"
                                    visible: vw.isMap
                                    checkable: true
                                    enabled: vw.editable
                                    ToolTip.visible: hovered
                                    ToolTip.delay: 600
                                    ToolTip.text: "Click the two ends of the survey's scale bar, then enter its length"
                                    onCheckedChanged: { mapRoot.toolPts = []; if (checked) mapRoot.uncheckOthers(scaleButton) }
                                }
                                Button {
                                    id: measureButton
                                    text: "Measure"
                                    visible: vw.isMap
                                    checkable: true
                                    ToolTip.visible: hovered
                                    ToolTip.delay: 600
                                    ToolTip.text: "Ruler: click two points to measure between them"
                                    onCheckedChanged: { mapRoot.toolPts = []; if (checked) mapRoot.uncheckOthers(measureButton) }
                                }
                                Item { Layout.fillWidth: true }
                                Button { text: "Save"; visible: vw.dirty && vw.saveRefused; onClicked: vw.save() }
                                Button {
                                    id: layersButton
                                    text: "Layers ▾"
                                    visible: vw.isMap
                                    checkable: true
                                    checked: layersPopup.visible
                                    onClicked: if (layersPopup.visible) layersPopup.close(); else layersPopup.open()
                                    ToolTip.visible: hovered && !layersPopup.visible
                                    ToolTip.delay: 600
                                    ToolTip.text: "Choose what's shown on the survey"
                                    // The layer selector: rigging topos, the scale bar, and each route.
                                    Popup {
                                        id: layersPopup
                                        y: parent.height + 4
                                        x: parent.width - width
                                        width: 300
                                        height: Math.min(implicitHeight, mapRoot.height - 60)
                                        padding: 8
                                        closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutsideParent
                                        contentItem: ScrollView {
                                            id: layersScroll
                                            clip: true
                                            contentWidth: availableWidth
                                            ColumnLayout {
                                                width: layersScroll.availableWidth
                                                spacing: 0
                                                Label { text: "Layers"; font.bold: true; bottomPadding: 4 }
                                                CheckBox {
                                                    text: "Rigging topos (" + vw.marks.length + ")"
                                                    checked: vw.showTopos
                                                    onToggled: vw.showTopos = checked
                                                }
                                                CheckBox {
                                                    text: vw.scale ? "Scale bar (" + vw.formatMetres(vw.scale.metres) + ")" : "Scale bar (not set)"
                                                    enabled: vw.scale !== null
                                                    checked: vw.showScale
                                                    onToggled: vw.showScale = checked
                                                    ToolTip.visible: hovered
                                                    ToolTip.delay: 600
                                                    ToolTip.text: "Always shown while setting the scale or measuring"
                                                }
                                                CheckBox {
                                                    text: "Routes (" + vw.routes.length + ")"
                                                    enabled: vw.routes.length > 0
                                                    tristate: true
                                                    checkState: vw.routes.length > 0 && vw.shownRoutes === 0 ? Qt.Unchecked
                                                              : vw.shownRoutes === vw.routes.length ? Qt.Checked : Qt.PartiallyChecked
                                                    // Clicking cycles to "all shown", except from "all shown" to "all hidden".
                                                    nextCheckState: () => vw.shownRoutes === vw.routes.length ? Qt.Unchecked : Qt.Checked
                                                    onToggled: mapRoot.showAllRoutes(checkState === Qt.Checked)
                                                }
                                                Repeater {
                                                    model: vw.routes
                                                    delegate: RowLayout {
                                                        id: routeLayer
                                                        required property var modelData
                                                        required property int index
                                                        Layout.fillWidth: true
                                                        Layout.leftMargin: 24
                                                        spacing: 4
                                                        CheckBox {
                                                            id: routeBox
                                                            checked: !vw.hiddenRoutes[routeLayer.index]
                                                            onToggled: mapRoot.showRoute(routeLayer.index, checked)
                                                        }
                                                        Rectangle {
                                                            implicitWidth: 18
                                                            implicitHeight: 5
                                                            radius: 2.5
                                                            color: vw.routeColour(routeLayer.modelData)
                                                        }
                                                        Label {
                                                            Layout.fillWidth: true
                                                            leftPadding: 4
                                                            elide: Text.ElideRight
                                                            text: vw.routeName(routeLayer.index)
                                                                  + (vw.kind === "pdf" ? "  (p. " + (routeLayer.modelData.page || 1) + ")" : "")
                                                            font.bold: routeLayer.index === vw.selectedRoute
                                                            TapHandler { onTapped: mapRoot.showRoute(routeLayer.index, !routeBox.checked) }
                                                        }
                                                        Label {
                                                            text: vw.routeLength(routeLayer.index)
                                                            opacity: 0.7
                                                        }
                                                    }
                                                }
                                                Label {
                                                    visible: vw.routes.length === 0
                                                    leftPadding: 28
                                                    text: "None yet. Use Draw route to add one."
                                                    opacity: 0.6
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Label {
                            Layout.fillWidth: true
                            leftPadding: 10
                            rightPadding: 10
                            topPadding: 3
                            bottomPadding: 3
                            elide: Text.ElideRight
                            background: Rectangle { color: palette.alternateBase }
                            color: (vw.isMap && vw.map.error) || vw.saveRefused ? "#c0392b" : palette.windowText
                            readonly property string measured: {
                                var m = vw.lengthOf(mapRoot.toolLine)
                                return mapRoot.toolLine.length < 2 ? "" : m >= 0 ? vw.formatMetres(m) : "no scale"
                            }
                            text: !vw.isMap ? "Ctrl + wheel to zoom"
                                : vw.map.error ? vw.map.error
                                : scaleButton.checked ? (mapRoot.toolPts.length === 0 ? "Click one end of the survey's scale bar (zoom in for accuracy)"
                                                         : "Click the other end of the scale bar. Esc starts again.")
                                : measureButton.checked ? (vw.metresPerUnit <= 0 ? (vw.scale && vw.kind === "pdf" ? "The scale was set on page " + (vw.scale.page || 1) + ", so distances on this page aren't known"
                                                                                                                : "Set the scale first (Set scale), so distances can be worked out")
                                                           : mapRoot.toolPts.length === 0 ? "Click where to measure from"
                                                           : "Distance: " + measured + (mapRoot.toolPts.length === 1 ? ". Click where to measure to." : ". Click to measure again; Esc clears."))
                                        : addButton.checked ? "Click the survey where " + (vw.placing !== "" ? vw.baseName(vw.placing) : "the topo") + " belongs"
                                        : drawButton.checked && vw.selectedRoute >= 0 ? "Click to add points to " + vw.routeName(vw.selectedRoute)
                                              + (vw.routeLength(vw.selectedRoute) !== "" ? " (" + vw.routeLength(vw.selectedRoute) + ")" : "") + ". Backspace removes the last; Enter or Esc finishes."
                                        : vw.selectedRoute >= 0 ? (vw.routeLength(vw.selectedRoute) !== "" ? vw.routeName(vw.selectedRoute) + ": " + vw.routeLength(vw.selectedRoute) + ". " : "")
                                                                  + "Drag its points to move them; right-click one to remove it. Esc deselects."
                                        : vw.saveRefused ? "Not saved: the manager is busy"
                                        : vw.dirty ? "Saving…"
                                        : vw.marks.length > 0 || vw.routes.length > 0 ? "Saved in " + vw.map.sidecar + ". Click a route to edit it."
                                        : "Ctrl + wheel to zoom. Drag markers to move them."
                        }
                        SearchBar {
                            id: pageSearch
                            Layout.fillWidth: true
                            canSearch: vw.ocr !== null
                            canFind: !mgr.busy
                            findLabel: vw.ocr ? "Find text again" : "Find text"
                            placeholder: vw.ocr ? "Search the text (Ctrl+F)" : "Use Find text first"
                            status: vw.searchStatus()
                            onTextChanged: vw.query = text
                            onNext: flick.showMatch(vw.current + 1)
                            onPrevious: flick.showMatch(vw.current < 0 ? -1 : vw.current - 1)
                            onFind: vw.findText()
                        }
                        Flickable {
                            id: flick
                            Layout.fillWidth: true
                            Layout.fillHeight: true
                            clip: true
                            // Markers being hovered: panning is off then, so a marker can be dragged.
                            property int markerHover: 0
                            interactive: markerHover === 0
                            property real zoom: 1
                            property int page: 0
                            readonly property real baseW: survey.item ? survey.item.implicitWidth : 0
                            readonly property real baseH: survey.item ? survey.item.implicitHeight : 0
                            // The survey's size as shown, allowing for rotation.
                            readonly property real shownW: vw.sideways ? baseH : baseW
                            readonly property real shownH: vw.sideways ? baseW : baseH
                            // A tab opened in the background has no size yet: fit once it gets one.
                            property bool fitted: false
                            function fit() {
                                if (baseW > 0 && width > 0 && height > 0) {
                                    zoom = Math.min(width / shownW, height / shownH)
                                    fitted = true
                                }
                            }
                            onWidthChanged: if (!fitted) fitTimer.restart()
                            onHeightChanged: if (!fitted) fitTimer.restart()
                            // Up to 3 screen pixels per original pixel of an image (as on the phone).
                            readonly property real maxZoom: survey.item && survey.item.overviewScale ? Math.max(4, 3 / survey.item.overviewScale) : 8
                            // The survey point (as fractions) at the centre of the view.
                            function centre() {
                                var p = contentItem.mapToItem(surface, contentX + width / 2, contentY + height / 2)
                                return Qt.point(p.x / surface.width, p.y / surface.height)
                            }
                            // Zooms keeping the point at the centre of the view in place.
                            function zoomBy(f) {
                                var c = centre()
                                zoom = Math.max(0.02, Math.min(zoom * f, maxZoom))
                                centreOn(c.x, c.y)
                            }
                            // Zooms keeping the point at (vx, vy) in the view in place.
                            function zoomAt(f, vx, vy) {
                                var p = contentItem.mapToItem(surface, contentX + vx, contentY + vy)
                                var fx = p.x / surface.width, fy = p.y / surface.height
                                zoom = Math.max(0.02, Math.min(zoom * f, maxZoom))
                                var q = surface.mapToItem(contentItem, fx * surface.width, fy * surface.height)
                                contentX = Math.max(0, Math.min(q.x - vx, contentWidth - width))
                                contentY = Math.max(0, Math.min(q.y - vy, contentHeight - height))
                            }
                            // Goes to search match i (wrapping round), zoomed in enough to read.
                            function showMatch(i) {
                                var n = vw.matches.length
                                if (n === 0) return
                                vw.current = ((i % n) + n) % n
                                var m = vw.matches[vw.current]
                                if (vw.kind === "pdf" && page !== m.page - 1) { fitOnPage = false; page = m.page - 1; fitOnPage = true }
                                var fitZoom = Math.min(width / shownW, height / shownH)
                                if (zoom < fitZoom * 2) zoom = Math.min(fitZoom * 3, maxZoom)
                                centreOn(m.x + m.w / 2, m.y + m.h / 2)
                            }
                            // Shows an area of the survey (fractions), zoomed in to fill most of the view.
                            function showArea(x0, y0, x1, y1) {
                                var fitZoom = Math.min(width / shownW, height / shownH)
                                var span = Math.max(x1 - x0, y1 - y0, 0.02)
                                zoom = Math.max(fitZoom, Math.min(fitZoom * 0.85 / span, maxZoom))
                                centreOn((x0 + x1) / 2, (y0 + y1) / 2)
                            }
                            function rotateBy(d) {
                                var c = centre()
                                vw.angle = (vw.angle + d) % 360
                                fit()
                                centreOn(c.x, c.y)
                            }
                            function centreOn(fx, fy) {
                                var p = surface.mapToItem(contentItem, fx * surface.width, fy * surface.height)
                                contentX = Math.max(0, Math.min(p.x - width / 2, contentWidth - width))
                                contentY = Math.max(0, Math.min(p.y - height / 2, contentHeight - height))
                            }
                            // Turning the page fits it, except when going to a search match.
                            property bool fitOnPage: true
                            onPageChanged: { drawButton.checked = false; mapRoot.toolPts = []; vw.viewPage = page + 1; if (fitOnPage) fitTimer.restart() }
                            onBaseWChanged: vw.docSize = Qt.size(baseW, baseH)
                            onBaseHChanged: vw.docSize = Qt.size(baseW, baseH)
                            Component.onCompleted: vw.viewPage = page + 1
                            contentWidth: Math.max(width, rotator.width)
                            contentHeight: Math.max(height, rotator.height)
                            ScrollBar.vertical: ScrollBar {}
                            ScrollBar.horizontal: ScrollBar {}
                            Timer { id: fitTimer; interval: 50; onTriggered: flick.fit() }

                            PdfDocument { id: mapDoc; source: vw.kind === "pdf" ? vw.url : "" }

                            // The rotated survey's bounding box; the survey (and its markers) turn inside it.
                            Item {
                                id: rotator
                                width: vw.sideways ? surface.height : surface.width
                                height: vw.sideways ? surface.width : surface.height
                                x: Math.max(0, (flick.width - width) / 2)
                                y: Math.max(0, (flick.height - height) / 2)
                            Item {
                                id: surface
                                width: flick.baseW * flick.zoom
                                height: flick.baseH * flick.zoom
                                anchors.centerIn: parent
                                rotation: vw.angle

                                Loader {
                                    id: survey
                                    anchors.fill: parent
                                    sourceComponent: vw.kind === "pdf" ? pdfPage : surveyImage
                                }
                                Component {
                                    id: surveyImage
                                    DeepImage {
                                        source: vw.url
                                        info: vw.imageInfo
                                        viewport: flick
                                        onLoaded: fitTimer.restart()
                                    }
                                }
                                Component {
                                    id: pdfPage
                                    PdfPageImage {
                                        document: mapDoc
                                        currentFrame: flick.page
                                        asynchronous: true
                                        smooth: true
                                        mipmap: true
                                        // Rendered with the longer side at 6000 px.
                                        readonly property size pts: mapDoc.status === PdfDocument.Ready ? mapDoc.pagePointSize(flick.page) : Qt.size(0, 0)
                                        readonly property real k: pts.width > 0 ? 6000 / Math.max(pts.width, pts.height) : 1
                                        sourceSize: Qt.size(Math.round(pts.width * k), Math.round(pts.height * k))
                                        onStatusChanged: if (status === Image.Ready) fitTimer.restart()
                                    }
                                }

                                TapHandler {
                                    enabled: addButton.checked
                                    cursorShape: Qt.CrossCursor
                                    onTapped: (pt) => {
                                        var fx = pt.position.x / surface.width, fy = pt.position.y / surface.height
                                        if (vw.placing !== "") {
                                            var m = vw.marks.slice()
                                            m.push(vw.markObject(vw.placing, "", fx, fy, flick.page + 1))
                                            vw.setMarks(m)
                                        } else {
                                            markDialog.openFor(-1, fx, fy)
                                        }
                                        addButton.checked = false
                                    }
                                }

                                // Drawing: each click adds a point to the end of the selected route.
                                TapHandler {
                                    enabled: drawButton.checked && vw.selectedRoute >= 0
                                    cursorShape: Qt.CrossCursor
                                    onTapped: (pt) => {
                                        var fx = pt.position.x / surface.width, fy = pt.position.y / surface.height
                                        vw.changeRoute(vw.selectedRoute, c => c.points.push([fx, fy]))
                                    }
                                }
                                HoverHandler { id: surfaceHover; enabled: mapRoot.measuring }
                                // Set scale / Measure: two clicks; a third starts again.
                                TapHandler {
                                    enabled: mapRoot.measuring
                                    cursorShape: Qt.CrossCursor
                                    onTapped: (pt) => {
                                        var p = mapRoot.toolPts.length >= 2 ? [] : mapRoot.toolPts.slice()
                                        p.push([pt.position.x / surface.width, pt.position.y / surface.height])
                                        mapRoot.toolPts = p
                                        if (scaleButton.checked && p.length === 2) scaleDialog.open()
                                    }
                                }
                                // Otherwise a click on a route's line selects it (within 8 px); elsewhere deselects.
                                TapHandler {
                                    enabled: vw.isMap && !drawButton.checked && !addButton.checked && !mapRoot.measuring
                                    onTapped: (pt) => {
                                        var px = pt.position.x, py = pt.position.y, best = -1, bestD = 8
                                        vw.routes.forEach((r, i) => {
                                            if ((vw.kind === "pdf" && r.page !== flick.page + 1) || vw.hiddenRoutes[i]) return
                                            for (var k = 1; k < r.points.length; k++) {
                                                var ax = r.points[k - 1][0] * surface.width, ay = r.points[k - 1][1] * surface.height
                                                var bx = r.points[k][0] * surface.width, by = r.points[k][1] * surface.height
                                                var dx = bx - ax, dy = by - ay, len2 = dx * dx + dy * dy
                                                var t = len2 > 0 ? Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len2)) : 0
                                                var d = Math.hypot(px - ax - t * dx, py - ay - t * dy)
                                                if (d < bestD) { bestD = d; best = i }
                                            }
                                        })
                                        vw.selectedRoute = best
                                    }
                                }

                                // Routes, each with a pale edge so it shows on dark and light parts of the survey.
                                Repeater {
                                    model: vw.routes
                                    delegate: Shape {
                                        id: routeShape
                                        required property var modelData
                                        required property int index
                                        anchors.fill: parent
                                        visible: !vw.hiddenRoutes[index] && (vw.kind !== "pdf" || modelData.page === flick.page + 1)
                                        readonly property var pts: modelData.points.map(p => Qt.point(p[0] * surface.width, p[1] * surface.height))
                                        readonly property real lineWidth: index === vw.selectedRoute ? 5 : 3.5
                                        ShapePath {
                                            strokeColor: "#b3ffffff"
                                            strokeWidth: routeShape.lineWidth + 3
                                            fillColor: "transparent"
                                            capStyle: ShapePath.RoundCap
                                            joinStyle: ShapePath.RoundJoin
                                            PathPolyline { path: routeShape.pts }
                                        }
                                        ShapePath {
                                            strokeColor: vw.routeColour(routeShape.modelData)
                                            strokeWidth: routeShape.lineWidth
                                            fillColor: "transparent"
                                            capStyle: ShapePath.RoundCap
                                            joinStyle: ShapePath.RoundJoin
                                            PathPolyline { path: routeShape.pts }
                                        }
                                    }
                                }
                                // The saved scale (while setting the scale or measuring, or when its layer is on), and the line being measured.
                                MeasureLine {
                                    visible: (mapRoot.measuring || vw.showScale) && vw.scale !== null && (vw.kind !== "pdf" || (vw.scale.page || 1) === flick.page + 1)
                                    pts: vw.scale ? [[vw.scale.x1, vw.scale.y1], [vw.scale.x2, vw.scale.y2]] : []
                                    lineColour: "#2e7d32"
                                    labelRotation: -vw.angle
                                    label: vw.scale ? "Scale: " + vw.formatMetres(vw.scale.metres) : ""
                                }
                                MeasureLine {
                                    visible: mapRoot.measuring
                                    pts: mapRoot.toolLine
                                    lineColour: scaleButton.checked ? "#2e7d32" : "#212121"
                                    labelRotation: -vw.angle
                                    label: {
                                        if (pts.length < 2 || scaleButton.checked) return ""
                                        var m = vw.lengthOf(pts)
                                        return m >= 0 ? vw.formatMetres(m) : ""
                                    }
                                }

                                // The selected route's points: drag to move, right-click to remove.
                                Repeater {
                                    model: vw.selectedRoute >= 0 && vw.selectedRoute < vw.routes.length ? vw.routes[vw.selectedRoute].points : []
                                    delegate: Item {
                                        id: vertex
                                        required property var modelData
                                        required property int index
                                        readonly property var route: vw.routes[vw.selectedRoute]
                                        visible: route !== undefined && (vw.kind !== "pdf" || route.page === flick.page + 1)
                                        width: 18
                                        height: 18
                                        property point dragPos
                                        x: (vdrag.active ? dragPos.x : modelData[0] * surface.width) - 9
                                        y: (vdrag.active ? dragPos.y : modelData[1] * surface.height) - 9
                                        z: 1.5
                                        Rectangle {
                                            anchors.centerIn: parent
                                            width: vhover.hovered || vdrag.active ? 14 : 10
                                            height: width
                                            radius: 2
                                            rotation: -vw.angle
                                            color: vertex.index === 0 ? vw.routeColour(vertex.route) : "white"
                                            border.color: vertex.index === 0 ? "white" : vw.routeColour(vertex.route)
                                            border.width: 2
                                        }
                                        ToolTip.visible: vhover.hovered && !vdrag.active
                                        ToolTip.delay: 600
                                        ToolTip.text: (vertex.index === 0 ? "Start. " : "") + "Drag to move, right-click to remove"
                                        HoverHandler {
                                            id: vhover
                                            cursorShape: vw.editable ? Qt.SizeAllCursor : Qt.ArrowCursor
                                            onHoveredChanged: flick.markerHover += hovered ? 1 : -1
                                        }
                                        Component.onDestruction: if (vhover.hovered) flick.markerHover--
                                        TapHandler {
                                            acceptedButtons: Qt.RightButton
                                            enabled: vw.editable
                                            onTapped: vw.changeRoute(vw.selectedRoute, c => c.points.splice(vertex.index, 1))
                                        }
                                        DragHandler {
                                            id: vdrag
                                            target: null
                                            enabled: vw.editable
                                            cursorShape: Qt.ClosedHandCursor
                                            function pointerOnSurface() {
                                                var sp = centroid.scenePosition
                                                return surface.mapFromItem(null, sp.x, sp.y)
                                            }
                                            onCentroidChanged: if (active) vertex.dragPos = pointerOnSurface()
                                            onActiveChanged: {
                                                if (active) { vertex.dragPos = pointerOnSurface(); return }
                                                var fx = vertex.dragPos.x / surface.width, fy = vertex.dragPos.y / surface.height
                                                vw.changeRoute(vw.selectedRoute, c => { c.points[vertex.index] = [fx, fy] })
                                            }
                                        }
                                    }
                                }

                                // Search matches on this page; the current one stands out.
                                Repeater {
                                    model: vw.matches
                                    delegate: Rectangle {
                                        required property var modelData
                                        required property int index
                                        readonly property bool isCurrent: index === vw.current
                                        visible: vw.kind !== "pdf" || modelData.page === flick.page + 1
                                        x: modelData.x * surface.width - 3
                                        y: modelData.y * surface.height - 3
                                        width: modelData.w * surface.width + 6
                                        height: modelData.h * surface.height + 6
                                        radius: 3
                                        color: isCurrent ? "#66ff9800" : "#55ffeb3b"
                                        border.color: isCurrent ? "#e65100" : "#c9a800"
                                        border.width: isCurrent ? 3 : 1
                                    }
                                }

                                Repeater {
                                    model: vw.marks
                                    delegate: Item {
                                        id: marker
                                        required property var modelData
                                        required property int index
                                        readonly property bool missing: vw.topoList.indexOf(modelData.file) < 0
                                        visible: vw.showTopos && (vw.kind !== "pdf" || modelData.page === flick.page + 1)
                                        width: 24
                                        height: 24
                                        // While dragging: the pointer's position on the survey.
                                        property point dragPos
                                        x: (drag.active ? dragPos.x : modelData.x * surface.width) - 12
                                        y: (drag.active ? dragPos.y : modelData.y * surface.height) - 12
                                        // Keep the label upright when the survey is rotated.
                                        rotation: -vw.angle
                                        z: hover.hovered || drag.active ? 2 : 1

                                        Rectangle {
                                            anchors.centerIn: parent
                                            width: 18
                                            height: 18
                                            radius: 9
                                            color: marker.missing ? "#8a8a8a" : "#e8590c"
                                            border.color: "white"
                                            border.width: 2
                                            scale: hover.hovered ? 1.25 : 1
                                        }
                                        Label {
                                            x: 24
                                            anchors.verticalCenter: parent.verticalCenter
                                            text: vw.markLabel(marker.modelData) + (marker.missing ? " (missing)" : "")
                                            color: "black"
                                            font.bold: true
                                            padding: 2
                                            leftPadding: 4
                                            rightPadding: 4
                                            background: Rectangle { color: "#f2ffffff"; radius: 3; border.color: "#60000000" }
                                        }
                                        ToolTip.visible: hover.hovered && !drag.active
                                        ToolTip.delay: 400
                                        ToolTip.text: marker.modelData.file + "\nDouble-click to open, right-click for more"

                                        HoverHandler {
                                            id: hover
                                            cursorShape: vw.editable ? Qt.OpenHandCursor : Qt.PointingHandCursor
                                            onHoveredChanged: flick.markerHover += hovered ? 1 : -1
                                        }
                                        Component.onDestruction: if (hover.hovered) flick.markerHover--
                                        TapHandler {
                                            acceptedButtons: Qt.LeftButton
                                            onDoubleTapped: win.openTopo(vw.map.dir, marker.modelData.file)
                                        }
                                        TapHandler {
                                            acceptedButtons: Qt.RightButton
                                            onTapped: markerMenu.openFor(marker.index)
                                        }
                                        DragHandler {
                                            id: drag
                                            target: null
                                            enabled: vw.editable
                                            cursorShape: Qt.ClosedHandCursor
                                            function pointerOnSurface() {
                                                var sp = centroid.scenePosition
                                                return surface.mapFromItem(null, sp.x, sp.y)
                                            }
                                            onCentroidChanged: if (active) marker.dragPos = pointerOnSurface()
                                            onActiveChanged: {
                                                if (active) { marker.dragPos = pointerOnSurface(); return }
                                                var m = vw.marks.slice(), o = m[marker.index]
                                                var fx = Math.max(0, Math.min(1, marker.dragPos.x / surface.width))
                                                var fy = Math.max(0, Math.min(1, marker.dragPos.y / surface.height))
                                                m[marker.index] = vw.markObject(o.file, o.label, fx, fy, o.page)
                                                vw.setMarks(m)
                                            }
                                        }
                                    }
                                }
                            }
                            }
                            CtrlZoom {
                                parent: flick               // over the view, not inside the scrolled content
                                anchors.fill: parent
                                z: 10
                                onZoom: (f, at) => flick.zoomAt(f, at.x, at.y)
                            }
                        }
                    }

                    // The markers, then the folder's topos not on the survey yet. Click a marker to go
                    // to it, or an unplaced topo to place it; double-click either to open the topo.
                    Pane {
                        visible: vw.isMap
                        Layout.preferredWidth: 260
                        Layout.fillHeight: true
                        padding: 0
                        ListView {
                            id: markList
                            anchors.fill: parent
                            clip: true
                            model: vw.marks.map((m, i) => ({ group: "placed", mark: m, file: m.file, route: -1 }))
                                   .concat(vw.routes.map((r, i) => ({ group: "routes", mark: null, file: "", route: i })))
                                   .concat(vw.unplaced.map(t => ({ group: "unplaced", mark: null, file: t, route: -1 })))
                            ScrollBar.vertical: ScrollBar {}
                            section.property: "group"
                            section.delegate: Label {
                                required property string section
                                width: markList.width
                                text: section === "placed" ? "On the survey (" + vw.marks.length + ")"
                                    : section === "routes" ? "Routes (" + vw.routes.length + ")"
                                    : "Not on the survey (" + vw.unplaced.length + ")"
                                font.bold: true
                                padding: 8
                                topPadding: section === "placed" ? 8 : 16
                            }
                            delegate: ItemDelegate {
                                id: row
                                width: markList.width
                                readonly property bool placed: modelData.group === "placed"
                                readonly property bool isRoute: modelData.group === "routes"
                                readonly property var route: isRoute ? vw.routes[modelData.route] : null
                                highlighted: isRoute ? vw.selectedRoute === modelData.route : !placed && vw.placing === modelData.file
                                leftPadding: isRoute ? 40 : 12
                                Rectangle {
                                    visible: row.isRoute
                                    x: 12
                                    anchors.verticalCenter: parent.verticalCenter
                                    width: 20
                                    height: 5
                                    radius: 2.5
                                    color: row.route ? vw.routeColour(row.route) : "transparent"
                                }
                                TapHandler {
                                    enabled: row.isRoute
                                    acceptedButtons: Qt.RightButton
                                    onTapped: routeMenu.openFor(row.modelData.route)
                                }
                                text: isRoute ? vw.routeName(modelData.route) + "  (" + (vw.routeLength(modelData.route) !== "" ? vw.routeLength(modelData.route) + ", " : "")
                                                + route.points.length + " points" + (vw.kind === "pdf" ? ", p. " + route.page : "") + ")"
                                    : placed
                                      ? vw.markLabel(modelData.mark) + (vw.kind === "pdf" ? "  (p. " + modelData.mark.page + ")" : "")
                                        + (vw.topoList.indexOf(modelData.file) < 0 ? "  (missing)" : "")
                                      : vw.baseName(modelData.file)
                                opacity: isRoute ? (vw.hiddenRoutes[modelData.route] ? 0.45 : 1) : placed ? (vw.showTopos ? 1 : 0.45) : 0.75
                                ToolTip.visible: hovered && !placed
                                ToolTip.delay: 500
                                ToolTip.text: vw.editable ? "Click, then click the survey where it belongs" : modelData.file
                                onClicked: {
                                    if (isRoute) {
                                        drawButton.checked = false
                                        vw.selectedRoute = modelData.route
                                        var ps = route.points
                                        if (ps.length === 0) return
                                        if (vw.kind === "pdf") flick.page = route.page - 1
                                        var xs = ps.map(p => p[0]), ys = ps.map(p => p[1])
                                        flick.showArea(Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys))
                                        return
                                    }
                                    if (!placed) {
                                        if (!vw.editable) return
                                        vw.placing = modelData.file
                                        addButton.checked = true
                                        return
                                    }
                                    var m = modelData.mark
                                    vw.showTopos = true
                                    if (vw.kind === "pdf") flick.page = m.page - 1
                                    // From the whole survey, zoom in so the spot is readable.
                                    var fitZoom = Math.min(flick.width / flick.shownW, flick.height / flick.shownH)
                                    if (flick.zoom < fitZoom * 2) flick.zoom = fitZoom * 3
                                    flick.centreOn(m.x, m.y)
                                }
                                onDoubleClicked: if (isRoute) routeDialog.openFor(modelData.route); else win.openTopo(vw.map.dir, modelData.file)
                            }
                            Label {
                                anchors.centerIn: parent
                                width: parent.width - 24
                                visible: markList.count === 0
                                wrapMode: Text.WordWrap
                                horizontalAlignment: Text.AlignHCenter
                                opacity: 0.6
                                text: vw.editable ? "No rigging topos in this folder. Mark files as Rigging topo in the main window, or use \"Add topo marker\" to pick one from elsewhere." : ""
                            }
                        }
                    }

                    Menu {
                        id: routeMenu
                        property int index: -1
                        function openFor(i) { index = i; vw.selectedRoute = i; popup() }
                        MenuItem { text: "Add points to the end"; enabled: vw.editable; onTriggered: { vw.selectedRoute = routeMenu.index; drawButton.checked = true } }
                        MenuItem { text: "Name and colour…"; enabled: vw.editable; onTriggered: routeDialog.openFor(routeMenu.index) }
                        MenuItem { text: "Delete…"; enabled: vw.editable; onTriggered: deleteRouteDialog.openFor(routeMenu.index) }
                    }

                    Dialog {
                        id: routeDialog
                        property int index: -1
                        property string colour
                        function openFor(i) {
                            index = i
                            routeNameField.text = vw.routes[i].name
                            colour = vw.routeColour(vw.routes[i])
                            open()
                            routeNameField.forceActiveFocus()
                        }
                        title: "Route"
                        parent: Overlay.overlay
                        anchors.centerIn: parent
                        modal: true
                        standardButtons: Dialog.Ok | Dialog.Cancel
                        ColumnLayout {
                            spacing: 8
                            Label { text: "Name" }
                            TextField { id: routeNameField; Layout.preferredWidth: 340; onAccepted: routeDialog.accept() }
                            Label { text: "Colour" }
                            Row {
                                spacing: 6
                                Repeater {
                                    model: vw.routeColours
                                    delegate: Rectangle {
                                        required property string modelData
                                        width: 30
                                        height: 30
                                        radius: 15
                                        color: modelData
                                        border.width: routeDialog.colour === modelData ? 3 : 1
                                        border.color: routeDialog.colour === modelData ? palette.highlight : "#80000000"
                                        TapHandler { onTapped: routeDialog.colour = parent.modelData }
                                    }
                                }
                            }
                        }
                        onAccepted: {
                            var name = routeNameField.text.trim(), c = colour
                            vw.changeRoute(index, r => { r.name = name; r.colour = c })
                        }
                    }

                    Dialog {
                        id: scaleDialog
                        title: "Set the scale"
                        parent: Overlay.overlay
                        anchors.centerIn: parent
                        modal: true
                        standardButtons: Dialog.Ok | Dialog.Cancel
                        onAboutToShow: { metresField.text = vw.scale ? String(vw.scale.metres) : ""; metresField.forceActiveFocus() }
                        ColumnLayout {
                            spacing: 8
                            Label { text: "How far apart are the two points, in metres?" }
                            TextField {
                                id: metresField
                                Layout.preferredWidth: 200
                                placeholderText: "e.g. 100"
                                inputMethodHints: Qt.ImhFormattedNumbersOnly
                                validator: DoubleValidator { bottom: 0.001; decimals: 3; notation: DoubleValidator.StandardNotation; locale: "C" }
                                onAccepted: scaleDialog.accept()
                            }
                        }
                        Component.onCompleted: standardButton(Dialog.Ok).enabled = Qt.binding(() => metresField.acceptableInput)
                        onAccepted: {
                            var p = mapRoot.toolPts
                            if (p.length === 2 && metresField.acceptableInput)
                                vw.setScale(vw.scaleObject(p[0][0], p[0][1], p[1][0], p[1][1], Number(metresField.text), flick.page + 1))
                            mapRoot.toolPts = []
                            scaleButton.checked = false
                        }
                        onRejected: mapRoot.toolPts = []
                    }

                    Dialog {
                        id: deleteRouteDialog
                        property int index: -1
                        function openFor(i) { index = i; open() }
                        title: "Delete route?"
                        parent: Overlay.overlay
                        anchors.centerIn: parent
                        width: 380
                        modal: true
                        standardButtons: Dialog.Yes | Dialog.No
                        Label {
                            width: parent.width
                            wrapMode: Text.Wrap
                            text: deleteRouteDialog.index >= 0 && deleteRouteDialog.index < vw.routes.length
                                  ? vw.routeName(deleteRouteDialog.index) + " will be removed from the survey." : ""
                        }
                        onAccepted: vw.deleteRoute(index)
                    }

                    Menu {
                        id: markerMenu
                        property int index: -1
                        function openFor(i) { index = i; popup() }
                        MenuItem { text: "Open topo"; onTriggered: win.openTopo(vw.map.dir, vw.marks[markerMenu.index].file) }
                        MenuItem {
                            text: "Edit…"
                            enabled: vw.editable
                            onTriggered: { var m = vw.marks[markerMenu.index]; markDialog.openFor(markerMenu.index, m.x, m.y) }
                        }
                        MenuItem {
                            text: "Remove"
                            enabled: vw.editable
                            onTriggered: { var m = vw.marks.slice(); m.splice(markerMenu.index, 1); vw.setMarks(m) }
                        }
                    }

                    Dialog {
                        id: markDialog
                        property int editIndex: -1
                        property real fx
                        property real fy
                        property string current: ""
                        function openFor(i, x, y) {
                            editIndex = i; fx = x; fy = y
                            current = i >= 0 ? vw.marks[i].file : ""
                            labelField.text = i >= 0 ? vw.marks[i].label : ""
                            topoBox.currentIndex = Math.max(0, topoBox.model.indexOf(current))
                            open()
                        }
                        // A marker's topo that's no longer marked or has moved stays selectable.
                        readonly property var choices: current !== "" && vw.topoList.indexOf(current) < 0 ? [current].concat(vw.topoList) : vw.topoList
                        title: editIndex < 0 ? "Mark a rigging topo" : "Edit marker"
                        parent: Overlay.overlay
                        anchors.centerIn: parent
                        modal: true
                        standardButtons: Dialog.Ok | Dialog.Cancel
                        ColumnLayout {
                            spacing: 8
                            Label { text: "Rigging topo" }
                            ComboBox { id: topoBox; Layout.preferredWidth: 440; model: markDialog.choices }
                            Label {
                                visible: markDialog.choices.length === 0
                                Layout.preferredWidth: 440
                                wrapMode: Text.WordWrap
                                text: "No files are marked as rigging topos yet. Select them in the main window and use Mark as ▾ → Rigging topo."
                            }
                            Label { text: "Label (optional)" }
                            TextField {
                                id: labelField
                                Layout.fillWidth: true
                                placeholderText: topoBox.currentText !== "" ? vw.baseName(topoBox.currentText) : ""
                                onAccepted: markDialog.accept()
                            }
                        }
                        onAccepted: {
                            if (topoBox.currentText === "") return
                            var m = vw.marks.slice()
                            var page = editIndex >= 0 ? vw.marks[editIndex].page : flick.page + 1
                            var e = vw.markObject(topoBox.currentText, labelField.text.trim(), fx, fy, page)
                            if (editIndex >= 0) m[editIndex] = e; else m.push(e)
                            vw.setMarks(m)
                        }
                    }
                }
            }

            Component {
                id: tomlView
                ColumnLayout {
                    spacing: 0
                    Timer {
                        id: checkLater
                        interval: 300
                        onTriggered: vw.tomlProblem = mgr.checkToml(vw.tomlText)
                    }
                    Component.onCompleted: checkLater.start()
                    Connections {
                        target: vw
                        function onTomlTextChanged() {
                            if (editor.text !== vw.tomlText) editor.text = vw.tomlText
                            checkLater.restart()
                        }
                    }
                    Shortcut {
                        sequences: [StandardKey.Save]
                        enabled: vw.visible && vw.dirty && vw.tomlProblem === ""
                        onActivated: vw.save()
                    }
                    ToolBar {
                        Layout.fillWidth: true
                        RowLayout {
                            anchors.fill: parent
                            anchors.leftMargin: 8
                            anchors.rightMargin: 8
                            Button {
                                text: "Save"
                                enabled: vw.dirty && vw.tomlProblem === "" && !mgr.busy
                                ToolTip.visible: hovered
                                ToolTip.delay: 600
                                ToolTip.text: "Save to the phone (Ctrl+S)"
                                onClicked: vw.save()
                            }
                            Button {
                                text: "Undo changes"
                                enabled: vw.dirty
                                onClicked: vw.tomlText = vw.savedToml
                            }
                            Label {
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                                text: vw.tomlProblem !== "" ? "Can't be saved until this is fixed (see below)"
                                    : vw.dirty ? "Unsaved changes" : "Saved on the phone"
                                color: vw.tomlProblem !== "" ? "#b00020" : palette.windowText
                                opacity: vw.dirty || vw.tomlProblem !== "" ? 1 : 0.6
                            }
                        }
                    }
                    Label {
                        Layout.fillWidth: true
                        visible: vw.tomlProblem !== ""
                        text: vw.tomlProblem
                        font.family: Qt.platform.os === "windows" ? "Consolas" : "monospace"
                        color: "#b00020"
                        wrapMode: Text.Wrap
                        padding: 8
                        background: Rectangle { color: "#fdecee" }
                    }
                    ScrollView {
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        TextArea {
                            id: editor
                            text: vw.tomlText
                            onTextChanged: if (vw.tomlText !== text) vw.tomlText = text
                            font.family: Qt.platform.os === "windows" ? "Consolas" : "monospace"
                            wrapMode: TextEdit.NoWrap
                            selectByMouse: true
                            persistentSelection: true
                            leftPadding: 12
                            background: Rectangle { color: "white" }
                            color: "black"
                            Component.onCompleted: forceActiveFocus()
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
                        visible: vw.toc.length > 1
                        Layout.preferredWidth: 280
                        Layout.fillHeight: true
                        clip: true
                        model: vw.toc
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
                                for (var k = 0; k < vw.toc.length; k++) {
                                    var p = plain.indexOf(vw.toc[k].title, from)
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
                            baseUrl: vw.baseUrl
                            // Pictures are written at a fixed width; fit them to the window instead.
                            text: vw.html.replace(/width="760"/g, 'width="' + Math.max(200, Math.floor(textPane.width - 56)) + '"')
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
}
