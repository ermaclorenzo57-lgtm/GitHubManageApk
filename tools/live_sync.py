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
    edit(base / "ui/AdvancedStudio.kt", lambda s: once(s, '"Release signing" -> ReleaseSigningPanel()', '"Release signing" -> ReleaseSigningPanel()\n            "Godot Live Sync" -> LiveSyncPanel(vm, repo)'))
    edit(base / "ui/StudioGrid.kt", lambda s: once(s, 'Triple("Release signing", "Create permanent signing key", Icons.Filled.Lock))', 'Triple("Release signing", "Create permanent signing key", Icons.Filled.Lock),\n            Triple("Godot Live Sync", "Clone, pull and push projects", Icons.Filled.List))'))
