package com.lomipe.devhub.core

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.*
import java.util.*
import java.security.MessageDigest

private fun checkedSha(s:String?)=requireNotNull(s).also{require(it.matches(Regex("[0-9a-f]{40}"))){"Invalid Git object ID."}}
private fun readLimited(input:InputStream):ByteArray=input.use {
    val out=ByteArrayOutputStream();val buf=ByteArray(32768)
    while(true){val n=it.read(buf);if(n<0)break;require(out.size()+n<=SyncCore.SELECTIVE_MAX_FILE){"Selective transfers support 20 MiB; use ZIP mode for larger files."};out.write(buf,0,n)}
    out.toByteArray()
}
class SyncLocal(private val ctx:Context,val tree:Uri) {
    private val resolver=ctx.contentResolver
    private val root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
    private data class Child(val uri:Uri,val name:String,val dir:Boolean)
    private fun children(folder:Uri):List<Child>{
        val q=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(folder))
        val result=ArrayList<Child>()
        resolver.query(q,arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE),null,null,null)?.use{c->
            while(c.moveToNext()){val name=c.getString(1)?:error("Unnamed file");result.add(Child(DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(0)),name,c.getString(2)==Document.MIME_TYPE_DIR))}
        }?:error("Folder unavailable; reselect it.")
        require(result.map{it.name.lowercase(Locale.ROOT)}.distinct().size==result.size){"Ambiguous local filenames."}
        return result
    }
    private fun find(folder:Uri,name:String):Child? {
        val child=children(folder).firstOrNull{it.name.equals(name,true)}
        require(child==null||child.name==name){"Local path case differs."};return child
    }
    private fun locate(path:String,make:Boolean):Pair<Uri,String>?{
        require(SyncCore.allowed(path));val parts=path.split('/');var folder=root
        for(part in parts.dropLast(1)){
            val found=find(folder,part)
            if(found==null){if(!make)return null;folder=create(folder,part,Document.MIME_TYPE_DIR)}
            else {require(found.dir){"A file blocks a directory."};folder=found.uri}
        }
        return folder to parts.last()
    }
    private fun create(parent:Uri,name:String,mime:String):Uri{
        val uri=DocumentsContract.createDocument(resolver,parent,mime,name)?:error("Provider refused create.")
        val actual=find(parent,name)
        // Providers may return a plain document URI instead of its tree-scoped alias.
        val matches=actual!=null && actual.uri.authority==uri.authority &&
            DocumentsContract.getDocumentId(actual.uri)==DocumentsContract.getDocumentId(uri)
        if(!matches){runCatching{DocumentsContract.deleteDocument(resolver,uri)};error("Provider did not create the exact filename: "+name)}
        return requireNotNull(actual).uri
    }
    private fun file(path:String):Child?{val (parent,name)=locate(path,false)?:return null;return find(parent,name)?.also{require(!it.dir){"Directory blocks file."}}}
    fun read(path:String):ByteArray?=file(path)?.let{readLimited(resolver.openInputStream(it.uri)?:error("Cannot read file."))}
    fun copyTo(path:String,dest:File):String? {
        val source=file(path)?:return null
        return copyChild(source,dest)
    }
    private fun copyChild(source:Child,dest:File):String {
        val input=resolver.openInputStream(source.uri)?:error("Cannot read file.")
        input.use{stream->FileOutputStream(dest).use{out->
            var total=0L;val buf=ByteArray(65536)
            while(true){val n=stream.read(buf);if(n<0)break;total+=n;require(total<=SyncCore.MAX_FILE){"File exceeds 100 MiB: "+source.name};out.write(buf,0,n)}
            out.fd.sync()
        }}
        return SyncCore.sha(dest)
    }
    fun hash(path:String):String?{
        val child=file(path)?:return null
        return hashChild(child)
    }
    private fun hashChild(child:Child):String{
        // A bounded disk spool supplies the exact size required for a Git blob hash.
        val tmp=File.createTempFile("sync-hash-",".tmp",ctx.cacheDir)
        try{return copyChild(child,tmp)}finally{tmp.delete()}
    }
    fun probe():Int{
        val name="maxrepo-write-test-"+UUID.randomUUID()+".tmp"
        val data="MaxRepo folder write test".toByteArray(Charsets.UTF_8)
        require(hash(name)==null){"Probe filename already exists."}
        try{
            put(name,data)
            require(hash(name)==SyncCore.sha(data)){"Folder readback failed."}
        }finally{
            if(hash(name)!=null)putFrom(name,null)
        }
        return scan().size
    }
    fun scan():Map<String,String>{
        val out=linkedMapOf<String,String>();val seen=hashSetOf<String>();var nodes=0
        fun walk(folder:Uri,prefix:String,depth:Int){
            require(depth<48 && seen.add(DocumentsContract.getDocumentId(folder))){"Folder cycle or excessive depth."}
            for(c in children(folder)){
                require(++nodes<=15000){"Project has too many entries."}
                val p=prefix+c.name
                if(!SyncCore.allowed(p))continue
                if(c.dir)walk(c.uri,p+"/",depth+1)
                else{require(out.size<SyncCore.MAX_FILES){"Project exceeds file limit."};out[p]=hashChild(c)}
            }
        }
        walk(root,"",0);SyncCore.validatePaths(out.keys);return out
    }
    fun put(path:String,bytes:ByteArray?){
        if(bytes==null){putFrom(path,null);return}
        val tmp=File.createTempFile("sync-write-",".tmp",ctx.cacheDir)
        try{tmp.writeBytes(bytes);putFrom(path,tmp)}finally{tmp.delete()}
    }
    fun putFrom(path:String,source:File?){
        if(source==null){file(path)?.let{require(DocumentsContract.deleteDocument(resolver,it.uri)){"Delete refused."}};require(hash(path)==null);return}
        require(source.length()<=SyncCore.MAX_FILE)
        val (parent,name)=locate(path,true)!!
        val existing=find(parent,name)
        require(existing==null||!existing.dir)
        val uri=existing?.uri?:create(parent,name,"application/octet-stream")
        (resolver.openOutputStream(uri,"wt")?:error("Provider refused write.")).use{out->source.inputStream().use{it.copyTo(out,65536)}}
        require(hash(path)==SyncCore.sha(source)){"Write verification failed."}
    }
}

data class RemoteSyncSnapshot(val head:String,val tree:String,val files:Map<String,String>)
class SyncRemote(private val http:GitHubHttp,repo:String,private val branch:String){
    private val root="/repos/"+checkRepo(repo).also{require(it.split('/').none{p->p=="."||p==".."})}
    private val ref=encodeRepoPath(branch)
    private suspend fun req(method:String,path:String,data:JObj?=null,limit:Int=30*1024*1024):JObj{
        val bytes=data?.let{Json.write(it).toByteArray(Charsets.UTF_8)}
        val r=http.send(method,http.policy.apiBase+root+path,contentType=if(bytes==null)null else "application/json",length=bytes?.size?.toLong()?:-1,body=bytes?.let{b->{out,check->check();out.write(b)}},maxBytes=limit)
        return r.json().asObj()?:error("Unexpected GitHub response.")
    }
    private suspend fun verifyPrivate(){require(req("GET","").b("private")){"Live Sync preview requires a private repository."}}
    suspend fun head():String=checkedSha(http.getJson(http.policy.apiBase+root+"/git/ref/heads/"+ref,etag=true).json().asObj()?.o("object")?.s("sha"))
    suspend fun snapshot():RemoteSyncSnapshot{
        verifyPrivate()
        val head=head();val tree=checkedSha(req("GET","/git/commits/"+head).o("tree")?.s("sha"))
        val listing=req("GET","/git/trees/"+tree+"?recursive=1")
        require(listing["truncated"]==false){"GitHub tree is truncated; sync refused."}
        val out=linkedMapOf<String,String>()
        for(e in listing.a("tree")){
            val p=e.s("path")?:error("Invalid tree entry.")
            if(!SyncCore.allowed(p))continue
            if(e.s("type")=="tree")continue
            require(e.s("type")=="blob" && e.s("mode") in listOf("100644","100755")){"Symlinks and submodules are not supported: "+p}
            require(e.l("size")<=SyncCore.MAX_FILE){"Remote file exceeds 100 MiB: "+p}
            out[p]=checkedSha(e.s("sha"))
        }
        SyncCore.validatePaths(out.keys)
        return RemoteSyncSnapshot(head,tree,out)
    }
    suspend fun blob(sha:String):ByteArray{
        val o=req("GET","/git/blobs/"+checkedSha(sha))
        require(o.s("encoding")=="base64")
        val data=Base64.getMimeDecoder().decode(o.s("content")?:error("Missing blob."))
        require(data.size<=SyncCore.SELECTIVE_MAX_FILE && SyncCore.sha(data)==sha){"Blob verification failed."}
        require(!data.take(64).toByteArray().toString(Charsets.UTF_8).startsWith("version https://git-lfs.github.com/spec/v1")){"Git LFS objects are not supported."};return data
    }
    suspend fun archive(snapshot:RemoteSyncSnapshot,dest:File) {
        verifyPrivate()
        http.download(http.policy.apiBase+root+"/zipball/"+checkedSha(snapshot.head),ACCEPT_OCTET){input,length,check->
            require(length<=SyncCore.MAX_ZIP){"ZIP exceeds 1 GiB."}
            var total=0L
            FileOutputStream(dest).use{out->
                val buf=ByteArray(65536)
                while(true){check();val n=input.read(buf);if(n<0)break;total+=n;require(total<=SyncCore.MAX_ZIP){"ZIP exceeds 1 GiB."};out.write(buf,0,n)}
                out.fd.sync()
            }
            require(length<0||total==length){"Incomplete ZIP download."}
        }
    }
    suspend fun push(snapshot:RemoteSyncSnapshot,changes:List<SyncChange>,local:SyncLocal):String {
        verifyPrivate();require(head()==snapshot.head){"Branch changed. Preview again."}
        val rows=ArrayList<JObj>()
        for(c in changes){
            require(c.direction==SyncDirection.PUSH)
            val bytes=withContext(Dispatchers.IO){local.read(c.path)}
            require(bytes?.let(SyncCore::sha)==c.local){"Local file changed: "+c.path}
            val sha=if(bytes==null)null else checkedSha(req("POST","/git/blobs",mapOf("content" to Base64.getEncoder().encodeToString(bytes),"encoding" to "base64")).s("sha")).also{require(it==c.local)}
            rows.add(mapOf("path" to c.path,"mode" to "100644","type" to "blob","sha" to sha))
        }
        val tree=checkedSha(req("POST","/git/trees",mapOf("base_tree" to snapshot.tree,"tree" to rows)).s("sha"))
        val commit=checkedSha(req("POST","/git/commits",mapOf("message" to "MaxRepo: sync approved local project changes","tree" to tree,"parents" to listOf(snapshot.head))).s("sha"))
        require(head()==snapshot.head){"Branch advanced; no update applied."}
        req("PATCH","/git/refs/heads/"+ref,mapOf("sha" to commit,"force" to false))
        require(head()==commit){"Branch changed after push. Refresh before continuing."}
        return commit
    }
}

data class SyncPreview(val base:Map<String,String>,val local:Map<String,String>,val remote:RemoteSyncSnapshot,val changes:List<SyncChange>)
class SyncEngine(ctx:Context,account:String,uri:Uri,repo:String,branch:String,http:GitHubHttp){
    private val local=SyncLocal(ctx,uri)
    private val remote=SyncRemote(http,repo,branch)
    private val key=MessageDigest.getInstance("SHA-256").digest(listOf(account,uri.toString(),repo,branch).joinToString("\u0000").toByteArray()).joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
    private val dir=File(ctx.filesDir,"live-sync/"+key).also{it.mkdirs()}
    private val baseline=AtomicFile(File(dir,"baseline.properties"))
    private val pending=File(dir,"last-pull")
    private val history=File(dir,"history")
    private fun completed()=File(pending,"complete").isFile
    private fun archived():List<File> = history.listFiles()?.filter{it.isDirectory && File(it,"journal").isFile}
        ?.sortedByDescending{it.name}.orEmpty()
    private fun archiveBackup(){
        if(!pending.exists())return
        require(history.isDirectory||history.mkdirs()){"Cannot create backup history."}
        require(archived().size<10){"Ten archived backups retained. Restore or remove a backup before continuing."}
        require(pending.renameTo(File(history,System.currentTimeMillis().toString()+"-"+UUID.randomUUID()))){"Cannot archive previous backup."}
    }
    suspend fun needsRecovery()=withContext(Dispatchers.IO){pending.isDirectory&&!completed()}
    suspend fun archivedCount()=withContext(Dispatchers.IO){archived().size}
    suspend fun keepBackupAndContinue()=withContext(Dispatchers.IO){require(pending.isDirectory);archiveBackup()}
    suspend fun forgetOldestBackup()=withContext(Dispatchers.IO){
        val oldest=archived().lastOrNull()?:error("No archived backup.")
        require(oldest.deleteRecursively()){"Cannot remove oldest backup."}
    }
    suspend fun restoreArchived() {
        withContext(Dispatchers.IO){
            require(!pending.exists()){"Resolve the latest backup first."}
            val last=archived().firstOrNull()?:error("No archived backup.")
            require(last.renameTo(pending)){"Cannot open archived backup."}
        }
        restore()
    }
    private fun base():Map<String,String>{
        if(!baseline.baseFile.exists()&&!File(baseline.baseFile.path+".bak").exists())return emptyMap()
        val p=Properties();baseline.openRead().use{p.load(it)}
        return p.stringPropertyNames().associateWith{checkedSha(p.getProperty(it))}
    }
    private fun saveBase(map:Map<String,String>){
        val p=Properties();map.forEach{(k,v)->p.setProperty(k,v)}
        val out=baseline.startWrite()
        try{p.store(out,"MaxRepo sync baseline");baseline.finishWrite(out)}catch(e:Exception){baseline.failWrite(out);throw e}
    }
    suspend fun head()=remote.head()
    suspend fun probeFolder()=withContext(Dispatchers.IO){local.probe()}
    suspend fun preview():SyncPreview{
        val r=remote.snapshot();val l=withContext(Dispatchers.IO){local.scan()};val b=withContext(Dispatchers.IO){
            val old=base();val updated=SyncCore.nextBase(old,l,r.files,emptyList());if(old!=updated)saveBase(updated);updated
        }
        require("project.godot" in r.files || "project.godot" in l){"Select a Godot project or clone a repository containing project.godot."}
        return SyncPreview(b,l,r,SyncCore.plan(b,l,r.files))
    }
    suspend fun applyArchive(p:SyncPreview):Int {
        val rows=SyncCore.archiveRows(p.local,p.remote.files)
        require(rows.isNotEmpty()){"Project files already match."}
        return applyRows(p,SyncDirection.PULL,rows,archiveMode=true)
    }
    suspend fun applyAutomatic(p:SyncPreview,onProgress:(String)->Unit={}):Int {
        require("project.godot" in p.remote.files){"ZIP overwrite requires project.godot at the repository root."}
        val rows=SyncCore.automaticRows(p.local,p.remote.files)
        if(rows.isEmpty()){
            require(remote.head()==p.remote.head){"Remote changed. Preview again."}
            withContext(Dispatchers.IO){require(local.scan()==p.local){"Local project changed. Preview again."}}
            return 0
        }
        return applyRows(p,SyncDirection.PULL,rows,archiveMode=true,onProgress=onProgress)
    }
    suspend fun copyUpdates(p:SyncPreview,selected:Set<String>):Int =
        applyRows(p,SyncDirection.PULL,SyncCore.copyRows(p.changes,selected))
    suspend fun apply(p:SyncPreview,direction:SyncDirection):Int{
        require(direction!=SyncDirection.CONFLICT)
        require(p.changes.none{it.direction==SyncDirection.CONFLICT}){"Resolve conflicts before applying changes."}
        return applyRows(p,direction,p.changes.filter{it.direction==direction})
    }
    private suspend fun applyRows(p:SyncPreview,direction:SyncDirection,rows:List<SyncChange>,archiveMode:Boolean=false,onProgress:(String)->Unit={}):Int{
        require(rows.isNotEmpty() && rows.size<=(if(archiveMode)SyncCore.MAX_FILES else 150)){"Too many files for this update mode."}
        require(rows.all{it.direction==direction})
        require(remote.head()==p.remote.head){"Remote changed. Preview again."}
        withContext(Dispatchers.IO){require(local.scan()==p.local && base()==p.base){"Local files or baseline changed. Preview again."}}
        // Reject file-to-directory transitions instead of risking partial replacement.
        val target=(if(direction==SyncDirection.PULL)p.local else p.remote.files).toMutableMap()
        rows.forEach{val h=if(direction==SyncDirection.PULL)it.remote else it.local;if(h==null)target.remove(it.path) else target[it.path]=h}
        SyncCore.validatePaths(target.keys)
        if(direction==SyncDirection.PUSH)remote.push(p.remote,rows,local) else {
            // Stage complete recovery data before touching project files.
            withContext(Dispatchers.IO){
                if(pending.exists()){
                    require(completed()){"Previous update needs review. Restore it or keep its backup and continue."}
                    archiveBackup()
                }
            }
            val temp=withContext(Dispatchers.IO){File(dir,"stage-"+UUID.randomUUID()).also{require(it.mkdir())}}
            try{
                if(archiveMode){
                    onProgress("Downloading full ZIP "+p.remote.head.take(8)+"…")
                    val zip=File(temp,"snapshot.zip")
                    remote.archive(p.remote,zip)
                    onProgress("ZIP downloaded ("+zip.length()+" bytes). Verifying archive…")
                    withContext(Dispatchers.IO){SyncArchive.stage(zip,p.remote.files,rows,temp);require(zip.delete()){"Cannot remove temporary ZIP."}}
                }
                onProgress("Preparing backup for "+rows.size+" files…")
                var total=0L
                for((i,c) in rows.withIndex()){
                    val new=if(archiveMode)null else c.remote?.let{remote.blob(it)}
                    withContext(Dispatchers.IO){
                        val old=File(temp,"old-"+i)
                        require(local.copyTo(c.path,old)==c.local){"Local file changed."}
                        val staged=File(temp,"new-"+i)
                        total+=old.length()+(if(archiveMode)staged.length() else (new?.size?:0).toLong())
                        require(total<=SyncCore.MAX_STAGE){"Update exceeds the 2 GiB staging limit."}
                        if(new!=null)FileOutputStream(staged).use{it.write(new);it.fd.sync()}
                    }
                }
                require(remote.head()==p.remote.head){"Remote changed. Preview again."}
                onProgress("Writing "+rows.size+" files to selected folder and verifying…")
                withContext(Dispatchers.IO){
                    require(local.scan()==p.local && base()==p.base){"Local project changed."}
                    val journal=Properties()
                    journal.setProperty("count",rows.size.toString())
                    rows.forEachIndexed{i,c->journal.setProperty("path."+i,c.path);journal.setProperty("old."+i,c.local?:"");journal.setProperty("new."+i,c.remote?:"")}
                    FileOutputStream(File(temp,"journal")).use{journal.store(it,"Pull recovery");it.fd.sync()}
                    val oldBase=Properties();p.base.forEach{(k,v)->oldBase.setProperty(k,v)};FileOutputStream(File(temp,"baseline")).use{oldBase.store(it,"Previous baseline");it.fd.sync()}
                    require(temp.renameTo(pending)){"Cannot finalize recovery backup."}
                    rows.forEachIndexed{i,c->
                        require(local.hash(c.path)==c.local){"Local file changed; recovery backup retained."}
                        val source=c.remote?.let{File(pending,"new-"+i)}
                        require(source?.let(SyncCore::sha)==c.remote){"Staged file verification failed."}
                        local.putFrom(c.path,source)
                    }
                    // Verify the whole selected update before marking it complete.
                    rows.forEach{c->require(local.hash(c.path)==c.remote){"Final verification failed: "+c.path}}
                    if(archiveMode){
                        val actual=local.scan()
                        require(p.remote.files.all{(path,hash)->actual[path]==hash}){"Final folder does not match the selected GitHub snapshot."}
                    }
                    saveBase(SyncCore.nextBase(p.base,p.local,p.remote.files,rows))
                    FileOutputStream(File(pending,"complete")).use{it.write(1);it.fd.sync()}
                }
            }finally{withContext(kotlinx.coroutines.NonCancellable+Dispatchers.IO){if(temp.exists())temp.deleteRecursively()}}
        }
        if(direction==SyncDirection.PUSH)withContext(Dispatchers.IO){saveBase(SyncCore.nextBase(p.base,p.local,p.remote.files,rows))}
        return rows.size
    }
    suspend fun hasBackup()=withContext(Dispatchers.IO){pending.isDirectory}
    suspend fun discardBackup()=withContext(Dispatchers.IO){require(!pending.exists()||pending.deleteRecursively()){"Could not remove backup."}}
    suspend fun restore()=withContext(Dispatchers.IO){
        require(pending.isDirectory){"No recovery backup."}
        val j=Properties();File(pending,"journal").inputStream().use{j.load(it)}
        val n=j.getProperty("count").toInt();require(n in 1..SyncCore.MAX_FILES)
        for(i in 0 until n){
            val path=j.getProperty("path."+i);val old=j.getProperty("old."+i).ifEmpty{null};val new=j.getProperty("new."+i).ifEmpty{null}
            require(local.hash(path) in listOf(old,new)){"File changed since pull: "+path}
            if(old!=null)require(SyncCore.sha(File(pending,"old-"+i))==old){"Backup is damaged."}
        }
        for(i in 0 until n){
            val path=j.getProperty("path."+i);val old=j.getProperty("old."+i).ifEmpty{null}
            if(local.hash(path)!=old)local.putFrom(path,old?.let{File(pending,"old-"+i)})
        }
        val p=Properties();File(pending,"baseline").inputStream().use{p.load(it)}
        saveBase(p.stringPropertyNames().associateWith{checkedSha(p.getProperty(it))})
        require(pending.deleteRecursively()){"Restored; backup cleanup failed."}
    }
}
