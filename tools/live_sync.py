from pathlib import Path
import shutil

def apply(root):
    from phase3 import edit, once
    base = root / "app/src/main/java/com/lomipe/devhub"
    payload = Path(__file__).parent / "live_sync"
    for name in ("SyncCore.kt", "SyncEngine.kt", "SyncArchive.kt", "SyncMonitorService.kt"):
        shutil.copyfile(payload / name, base / "core" / name)
    shutil.copyfile(payload / "LiveSyncPanel.kt", base / "ui/LiveSyncPanel.kt")
    manifest = root / "app/src/main/AndroidManifest.xml"
    edit(manifest, lambda s: once(s, '    <application', '    <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />\n    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />\n\n    <application'))
    edit(manifest, lambda s: once(s, '        <provider', '        <service android:name=".core.SyncMonitorService" android:exported="false" android:stopWithTask="false" android:foregroundServiceType="dataSync" />\n\n        <provider'))
    shutil.copyfile(payload / "SyncCoreTest.kt", root / "app/src/test/java/com/lomipe/devhub/core/SyncCoreTest.kt")
    shutil.copyfile(payload / "SyncArchiveTest.kt", root / "app/src/test/java/com/lomipe/devhub/core/SyncArchiveTest.kt")
    debug = root / "app/src/debug"
    debug_source = debug / "java/com/lomipe/devhub/core"
    debug_source.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(payload / "SyncTestProvider.kt", debug_source / "SyncTestProvider.kt")
    debug_manifest = debug / "AndroidManifest.xml"
    if not debug_manifest.exists():
        debug_manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application /></manifest>', encoding="utf-8")
    import xml.etree.ElementTree as ET
    ET.register_namespace("android", "http://schemas.android.com/apk/res/android")
    tree = ET.parse(debug_manifest)
    app = tree.getroot().find("application")
    if app is None:
        app = ET.SubElement(tree.getroot(), "application")
    ns = "{http://schemas.android.com/apk/res/android}"
    ET.SubElement(app, "provider", {ns+"name":".core.SyncTestProvider",ns+"authorities":"${applicationId}.sync-test",ns+"exported":"true",ns+"grantUriPermissions":"true",ns+"permission":"android.permission.MANAGE_DOCUMENTS"})
    tree.write(debug_manifest, encoding="utf-8", xml_declaration=True)
    device = root / "app/src/androidTest/java/com/lomipe/devhub/core"
    device.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(payload / "SyncFolderDeviceTest.kt", device / "SyncFolderDeviceTest.kt")
    edit(base / "ui/AdvancedStudio.kt", lambda s: once(s, '"Release signing" -> ReleaseSigningPanel()', '"Release signing" -> ReleaseSigningPanel()\n            "Godot Live Sync" -> LiveSyncPanel(vm, repo)'))
    edit(base / "ui/StudioGrid.kt", lambda s: once(s, 'Triple("Release signing", "Create permanent signing key", Icons.Filled.Lock))', 'Triple("Release signing", "Create permanent signing key", Icons.Filled.Lock),\n            Triple("Godot Live Sync", "Clone, pull and push projects", Icons.Filled.List))'))
