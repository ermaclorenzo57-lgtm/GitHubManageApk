package com.lomipe.devhub.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.lomipe.devhub.core.*
import android.provider.Settings
import com.lomipe.devhub.core.SyncMonitorService

@Composable
fun LiveSyncPanel(vm:AppViewModel,initialRepo:String?){
    val account=vm.login
    if(account==null){Note("Sign in to GitHub in Settings to connect a private repository.");return}
    val prefs=remember(account){vm.ctx.getSharedPreferences("live-sync-"+account.lowercase(java.util.Locale.ROOT),0)}
    var repo by remember {mutableStateOf(initialRepo?:prefs.getString("repo","").orEmpty())}
    var branch by remember {mutableStateOf(prefs.getString("branch","main").orEmpty())}
    var uri by remember {mutableStateOf(prefs.getString("folder",null)?.let(Uri::parse))}
    var preview by remember {mutableStateOf<SyncPreview?>(null)}
    var status by remember {mutableStateOf("")}
    var backup by remember {mutableStateOf(false)}
    var recovery by remember {mutableStateOf(false)}
    var archived by remember {mutableIntStateOf(0)}
    var auto by remember {mutableStateOf(false)}
    var autoApprove by remember {mutableStateOf(false)}
    var bubble by remember {mutableStateOf(true)}
    var chime by remember {mutableStateOf(true)}
    var wifiOnly by remember {mutableStateOf(false)}
    val monitor by SyncMonitorService.state.collectAsState()
    var confirm by remember {mutableStateOf("")}
    var selected by remember {mutableStateOf<Set<String>>(emptySet())}
    val ready=vm.busy==0 && !monitor.running
    fun engine():SyncEngine{
        check(vm.login==account)
        return SyncEngine(vm.ctx,account,requireNotNull(uri),repo.trim(),branch.trim(),vm.api().http)
    }
    fun invalidate(){preview=null;selected=emptySet();backup=false;recovery=false;archived=0;auto=false;autoApprove=false;status=""}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){selected->
        if(selected!=null){
            try{vm.ctx.contentResolver.takePersistableUriPermission(selected,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION);uri=selected;invalidate()}
            catch(e:Exception){status="Folder permission unavailable."}
        }
    }
    H("Godot Live Sync")
    Note("Copy updates from GitHub into the same local folder, like a file manager. Incoming files are selected by default; conflicting files are kept unless you explicitly select them. Close Godot before copying.")
    OutlinedTextField(repo,{repo=it;invalidate()},label={Text("Repository (owner/name)")},enabled=ready,modifier=Modifier.fillMaxWidth(),singleLine=true)
    OutlinedTextField(branch,{branch=it;invalidate()},label={Text("Branch")},enabled=ready,modifier=Modifier.fillMaxWidth(),singleLine=true)
    OutlinedButton(onClick={picker.launch(uri)},enabled=ready){Text("Choose local project folder")}
    Note(uri?.lastPathSegment?:"No folder selected")
    if(uri!=null){
        val grant=vm.ctx.contentResolver.persistedUriPermissions.any{it.uri==uri&&it.isReadPermission&&it.isWritePermission}
        Note(if(grant)"Folder permission: read/write granted" else "Folder permission missing — choose the folder again.")
    }
    val linked=uri!=null&&repo.isNotBlank()&&branch.isNotBlank()
    OutlinedButton(onClick={
        vm.op{
            status="Testing selected folder write access…"
            try{
                val folder=requireNotNull(uri)
                val count=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){SyncLocal(vm.ctx,folder).probe()}
                status="Folder write test PASSED: created, read, verified and removed a temporary file. "+count+" existing project files."
            }catch(ex:kotlinx.coroutines.CancellationException){throw ex}catch(ex:Exception){status="Folder write test FAILED: "+errText(ex)}
        }
    },enabled=ready&&uri!=null){Text("Test folder write access")}
    Button(onClick={
        vm.op{preview=null;status="Checking project…";try{
            val e=engine();backup=e.hasBackup();recovery=e.needsRecovery();archived=e.archivedCount();val p=e.preview();preview=p;selected=SyncCore.defaultCopyPaths(p.changes.take(150))
            prefs.edit().putString("repo",repo.trim()).putString("branch",branch.trim()).putString("folder",uri.toString()).apply()
            status="Preview ready."
        }catch(ex:kotlinx.coroutines.CancellationException){throw ex}catch(ex:Exception){status=errText(ex)}}
    },enabled=ready&&linked){Text("Preview clone / sync")}
    Button(onClick={confirm="Overwrite from ZIP"},enabled=ready&&linked,modifier=Modifier.fillMaxWidth()){
        Text("Download full ZIP and overwrite now")
    }
    if(status.isNotBlank())Note(status)
    H("Automatic sync")
    Note("Checks the selected branch every five seconds during a user-started monitoring session. Downloads only when a new commit appears. Android or GitHub may suspend or slow checks.")
    if(monitor.running){
        Note(monitor.message)
        OutlinedButton(onClick={vm.ctx.stopService(Intent(vm.ctx,SyncMonitorService::class.java))}){Text("Stop monitoring and hide bubble")}
    }else{
        if(monitor.message.isNotBlank())Note(monitor.message)
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Checkbox(checked=autoApprove,onCheckedChange={autoApprove=it},enabled=ready)
            Text("Auto-approve full ZIP overwrite")
        }
        Note("GitHub wins: auto-approve downloads the full ZIP when files differ and replaces all differing matching project files, including local edits. Backups are required. Local-only files are preserved; nothing is pushed or deleted automatically. Save and close Godot before enabling. Stop monitoring before editing.")
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Checkbox(checked=bubble,onCheckedChange={bubble=it},enabled=ready)
            Text("Keep floating MaxRepo icon on screen")
        }
        if(bubble&&!Settings.canDrawOverlays(vm.ctx)){
            OutlinedButton(onClick={vm.ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+vm.ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}){Text("Grant floating bubble permission")}
        }
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Checkbox(checked=chime,onCheckedChange={chime=it},enabled=ready)
            Text("Double ding when a new commit is detected")
        }
        Note("Leave auto-approve off for manual updates. The floating icon stays active while you use other apps; tap it for ZIP controls.")
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Checkbox(checked=wifiOnly,onCheckedChange={wifiOnly=it},enabled=ready)
            Text("Wi-Fi only")
        }
        Button(onClick={confirm="Start monitor"},enabled=ready&&linked&&(!bubble||Settings.canDrawOverlays(vm.ctx))){
            Text(if(autoApprove)"Start 5-second ZIP overwrite" else if(bubble)"Enable floating icon and change alerts" else "Start 5-second monitoring")
        }
    }
    if(backup){
        Note(if(recovery)"Previous update needs review. Keep the recovery backup and continue, or restore it first." else "Last update verified. Its backup will be archived automatically during the next update.")
        OutlinedButton(onClick={confirm="Restore"},enabled=ready){Text("Restore last update")}
        OutlinedButton(onClick={confirm="Keep"},enabled=ready){Text("Keep backup and continue")}
        OutlinedButton(onClick={confirm="Discard"},enabled=ready){Text("Discard last backup")}
    }
    if(archived>0){
        Note("Archived recovery backups: "+archived)
        OutlinedButton(onClick={confirm="Restore archived"},enabled=ready&&!backup){Text("Restore newest archived backup")}
        OutlinedButton(onClick={confirm="Remove oldest"},enabled=ready){Text("Remove oldest archived backup")}
    }
    val p=preview
    if(p!=null){
        val conflicts=p.changes.count{it.direction==SyncDirection.CONFLICT}
        val pulls=p.changes.count{it.direction==SyncDirection.PULL}
        val pushes=p.changes.count{it.direction==SyncDirection.PUSH}
        val archiveRows=SyncCore.archiveRows(p.local,p.remote.files)
        Note("Incoming: "+pulls+" · Outgoing: "+pushes+" · Conflicts: "+conflicts)
        Button(onClick={confirm="ZIP update"},enabled=ready&&!recovery&&archiveRows.isNotEmpty(),modifier=Modifier.fillMaxWidth()){Text("Download ZIP and update folder ("+archiveRows.size+")")}
        Note("ZIP update replaces all differing files from this remote commit together, including local edits to matching files. Local-only files stay. Close Godot first.")
        p.changes.take(150).forEach{c->
            if(c.remote!=null && c.direction!=SyncDirection.PUSH){
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Checkbox(checked=c.path in selected,onCheckedChange={checked->selected=if(checked)selected+c.path else selected-c.path},enabled=ready)
                    Column(Modifier.weight(1f)){
                        Text(c.path,style=MaterialTheme.typography.bodyMedium)
                        Note(if(c.direction==SyncDirection.CONFLICT) "Conflict — select only to replace your local file" else if(c.local==null) "New remote file" else "Updated remote file")
                    }
                }
            }else Note(c.path+if(c.direction==SyncDirection.PULL)" — remote deletion; keep local copy" else " — local change; kept on device")
        }
        if(p.changes.size>150)Note("Showing first 150 changes. Copy selected files in batches, then preview again.")
        if(conflicts>0)Note("Conflicting files are skipped by default. You can still copy other updates.")
        Button(onClick={confirm="Copy"},enabled=ready&&selected.isNotEmpty()&&!recovery){Text(if(p.local.isEmpty())"Clone into folder" else "Copy selected updates ("+selected.size+")")}
        OutlinedButton(onClick={confirm="Push"},enabled=ready&&conflicts==0&&pushes>0&&!backup&&p.changes.size<=150){Text("Push changes")}

    }
    if(confirm.isNotEmpty()){
        val action=confirm
        AlertDialog(onDismissRequest={confirm=""},title={Text(action+" project changes?")},text={Text(when(action){
            "Start monitor"->if(autoApprove)"Allow GitHub to overwrite matching files, including local edits, without individual approval?\nRepository: "+repo.trim()+" / "+branch.trim()+"\nFolder: "+(uri?.lastPathSegment?:"")+"\nSave and close Godot before enabling; stop before editing. Backups are mandatory. Local-only files stay. Interrupted writes or other errors pause the session." else "Start a five-second update check with a visible notification? No files will be changed automatically."
            "Overwrite from ZIP"->"Download the latest full repository ZIP and overwrite differing matching files, including local edits?\nRepository: "+repo.trim()+" / "+branch.trim()+"\nFolder: "+(uri?.lastPathSegment?:"")+"\nBackups are mandatory; local-only files stay. Close Godot first."
            "Push"->"Upload all reviewed outgoing files, including deletions, to the selected private repository. Check that no secrets are included."
            "Copy"->"Copy "+selected.size+" selected remote files into this folder. Replace "+p?.changes.orEmpty().count{it.path in selected && it.direction==SyncDirection.CONFLICT}+" explicitly selected conflicting files. No remote deletions will be applied; local-only files stay. A backup will be staged first. Close Godot before continuing."
            "ZIP update"->"Download the selected commit as a ZIP and replace all "+(p?.let{SyncCore.archiveRows(it.local,it.remote.files).size}?:0)+" differing tracked files in the selected folder, including local edits. Local-only files are not removed. Backups are kept. Close Godot and confirm that this is the correct project."
            "Restore"->"Restore local files from the last update if they have not changed since then."
            "Keep"->"Keep the previous recovery backup in private history and allow further updates. This does not change project files."
            "Restore archived"->"Restore the newest archived backup if current files match its expected state."
            "Remove oldest"->"Permanently remove the oldest archived recovery backup."
            else->"Permanently discard the last pull recovery backup."
        })},confirmButton={TextButton(onClick={
            confirm="";auto=false;val old=preview;val chosen=selected.toSet()
            if(action=="Start monitor"){
                try{
                    val folder=requireNotNull(uri)
                    prefs.edit().putString("repo",repo.trim()).putString("branch",branch.trim()).putString("folder",folder.toString()).apply()
                    val i=Intent(vm.ctx,SyncMonitorService::class.java)
                        .putExtra("account",account).putExtra("repo",repo.trim()).putExtra("branch",branch.trim())
                        .putExtra("folder",folder.toString()).putExtra("approve",autoApprove)
                        .putExtra("bubble",bubble).putExtra("wifi",wifiOnly).putExtra("sound",chime)
                    vm.ctx.startForegroundService(i)
                    preview=null
                    status="Starting monitoring session."
                }catch(ex:Exception){status=errText(ex)}
            }else vm.op{try{
                val e=engine()
                status=when(action){
                    "Copy"->"Copied "+e.copyUpdates(requireNotNull(old),chosen)+" files. Local-only and unselected files were preserved."
                    "Push"->"Committed "+e.apply(requireNotNull(old),SyncDirection.PUSH)+" outgoing changes."
                    "ZIP update"->"ZIP applied: "+e.applyArchive(requireNotNull(old))+" files copied and verified."
                    "Overwrite from ZIP"->{
                        require(!e.needsRecovery()){"Previous update requires recovery review. Preview clone / sync to manage its backup."}
                        val current=e.preview()
                        val count=e.applyAutomatic(current){stage->status=stage}
                        prefs.edit().putString("repo",repo.trim()).putString("branch",branch.trim()).putString("folder",uri.toString()).apply()
                        if(count==0)"Verified "+current.remote.head.take(8)+" — local files match GitHub."
                        else "ZIP applied: "+count+" files overwritten and verified at "+current.remote.head.take(8)+". Reopen Godot."
                    }
                    "Restore"->{e.restore();"Restored local files."}
                    "Keep"->{e.keepBackupAndContinue();"Previous backup archived. Preview again."}
                    "Restore archived"->{e.restoreArchived();"Archived backup restored."}
                    "Remove oldest"->{e.forgetOldestBackup();"Oldest archived backup removed."}
                    else->{e.discardBackup();"Recovery backup discarded."}
                }
                preview=null;backup=e.hasBackup();recovery=e.needsRecovery();archived=e.archivedCount()
            }catch(ex:kotlinx.coroutines.CancellationException){throw ex}catch(ex:Exception){
                status="Failed at ["+status+"]: "+errText(ex);preview=null
                try{val e=engine();backup=e.hasBackup();recovery=e.needsRecovery();archived=e.archivedCount()}catch(_:Exception){backup=false;recovery=true}
            }}
        }){Text(action)}},dismissButton={TextButton(onClick={confirm=""}){Text("Cancel")}})
    }
    OutlinedButton(onClick={
        // Clear the binding; do not revoke a URI permission that another MaxRepo tool might share.
        prefs.edit().clear().apply();uri=null;invalidate()
    },enabled=ready&&uri!=null){Text("Forget connection")}
    Note("ZIP mode: 1 GiB download, 100 MiB per file, 5,000 files, 2 GiB staging. Selective blob transfers retain a 20 MiB/file limit. Git LFS, submodules and automatic merges are not supported. Hidden/cache and common credential paths are excluded; review every upload.")
}
