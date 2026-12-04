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
import kotlinx.coroutines.delay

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
    var auto by remember {mutableStateOf(false)}
    var confirm by remember {mutableStateOf("")}
    var selected by remember {mutableStateOf<Set<String>>(emptySet())}
    val ready=vm.busy==0
    fun engine():SyncEngine{
        check(vm.login==account)
        return SyncEngine(vm.ctx,account,requireNotNull(uri),repo.trim(),branch.trim(),vm.api().http)
    }
    fun invalidate(){preview=null;selected=emptySet();backup=false;auto=false;status=""}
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
    val linked=uri!=null&&repo.isNotBlank()&&branch.isNotBlank()
    Button(onClick={
        vm.op{preview=null;status="Checking project…";try{
            val e=engine();backup=e.hasBackup();val p=e.preview();preview=p;selected=SyncCore.defaultCopyPaths(p.changes.take(150))
            prefs.edit().putString("repo",repo.trim()).putString("branch",branch.trim()).putString("folder",uri.toString()).apply()
            status="Preview ready."
        }catch(ex:kotlinx.coroutines.CancellationException){throw ex}catch(ex:Exception){status=errText(ex)}}
    },enabled=ready&&linked){Text("Preview clone / sync")}
    if(status.isNotBlank())Note(status)
    val p=preview
    if(p!=null){
        val conflicts=p.changes.count{it.direction==SyncDirection.CONFLICT}
        val pulls=p.changes.count{it.direction==SyncDirection.PULL}
        val pushes=p.changes.count{it.direction==SyncDirection.PUSH}
        Note("Incoming: "+pulls+" · Outgoing: "+pushes+" · Conflicts: "+conflicts)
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
        Button(onClick={confirm="Copy"},enabled=ready&&selected.isNotEmpty()&&!backup){Text(if(p.local.isEmpty())"Clone into folder" else "Copy selected updates ("+selected.size+")")}
        OutlinedButton(onClick={confirm="Push"},enabled=ready&&conflicts==0&&pushes>0&&!backup&&p.changes.size<=150){Text("Push changes")}
        Row{Checkbox(checked=auto,onCheckedChange={auto=it},enabled=ready);Text("Check branch updates while this screen is open")}
    }
    if(backup){
        Note("A local recovery backup is available. Restore it or discard it after checking the project before another sync.")
        OutlinedButton(onClick={confirm="Restore"},enabled=ready){Text("Restore last pull")}
        OutlinedButton(onClick={confirm="Discard"},enabled=ready){Text("Discard backup")}
    }
    LaunchedEffect(auto,p?.remote?.head,repo,branch,uri){
        if(auto&&p!=null){
            while(true){delay(60000);if(vm.busy==0&&vm.login==account){
                try{if(engine().head()!=p.remote.head){status="New remote commit detected. Preview again.";preview=null;auto=false;break}}
                catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){status="Update check failed.";auto=false;break}
            }}
        }
    }
    if(confirm.isNotEmpty()){
        val action=confirm
        AlertDialog(onDismissRequest={confirm=""},title={Text(action+" project changes?")},text={Text(when(action){
            "Push"->"Upload all reviewed outgoing files, including deletions, to the selected private repository. Check that no secrets are included."
            "Copy"->"Copy "+selected.size+" selected remote files into this folder. Replace "+p?.changes.orEmpty().count{it.path in selected && it.direction==SyncDirection.CONFLICT}+" explicitly selected conflicting files. No remote deletions will be applied; local-only files stay. A backup will be staged first. Close Godot before continuing."
            "Restore"->"Restore local files from the last pull if they have not changed since then."
            else->"Permanently discard the last pull recovery backup."
        })},confirmButton={TextButton(onClick={
            confirm="";auto=false;val old=preview;val chosen=selected.toSet()
            vm.op{try{
                val e=engine()
                status=when(action){
                    "Copy"->"Copied "+e.copyUpdates(requireNotNull(old),chosen)+" files. Local-only and unselected files were preserved."
                    "Push"->"Committed "+e.apply(requireNotNull(old),SyncDirection.PUSH)+" outgoing changes."
                    "Restore"->{e.restore();"Restored local files."}
                    else->{e.discardBackup();"Recovery backup discarded."}
                }
                preview=null;backup=e.hasBackup()
            }catch(ex:kotlinx.coroutines.CancellationException){throw ex}catch(ex:Exception){status=errText(ex);preview=null;backup=try{engine().hasBackup()}catch(_:Exception){false}}}
        }){Text(action)}},dismissButton={TextButton(onClick={confirm=""}){Text("Cancel")}})
    }
    OutlinedButton(onClick={
        // Clear the binding; do not revoke a URI permission that another MaxRepo tool might share.
        prefs.edit().clear().apply();uri=null;invalidate()
    },enabled=ready&&uri!=null){Text("Forget connection")}
    Note("Limits: 20 MiB per file, 5,000 files, 150 reviewed changes per operation, 256 MiB pull staging. Git LFS, submodules, automatic merges and background writes are not supported. Hidden/cache and common credential paths are excluded; review every upload.")
}
