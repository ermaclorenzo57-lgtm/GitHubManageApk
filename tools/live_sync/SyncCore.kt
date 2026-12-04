package com.lomipe.devhub.core

import java.security.MessageDigest
import java.util.Locale

enum class SyncDirection { PULL, PUSH, CONFLICT }
data class SyncChange(val path:String,val local:String?,val remote:String?,val direction:SyncDirection)

object SyncCore {
    const val MAX_FILE = 100 * 1024 * 1024
    const val SELECTIVE_MAX_FILE = 20 * 1024 * 1024
    const val MAX_ZIP = 1024L * 1024 * 1024
    const val MAX_STAGE = 2L * 1024 * 1024 * 1024
    const val MAX_FILES = 5000
    private val blocked = setOf(".git",".godot",".github",".gradle",".idea",".vscode","node_modules","__pycache__","build",".ssh")
    fun allowed(path:String):Boolean {
        if(path.length !in 1..1024 || path.startsWith("/") || path.contains('\\') || path.any{it.code<32 || it.code==127})return false
        return path.split('/').all { part ->
            val p=part.lowercase(Locale.ROOT)
            part.isNotEmpty() && part==part.trim() && part.length<=255 && p !in blocked && p!="." && p!=".." &&
                (!p.startsWith(".") || p in setOf(".gitignore",".gdignore",".gitattributes")) &&
                p !in setOf("local.properties","credentials.json","secrets.json","id_rsa","id_ed25519","export_credentials.cfg","export_presets.cfg") &&
                !listOf(".pem",".key",".jks",".keystore",".p12",".pfx").any{p.endsWith(it)}
        }
    }
    fun sha(bytes:ByteArray):String {
        val d=MessageDigest.getInstance("SHA-1")
        d.update(("blob "+bytes.size+"\u0000").toByteArray(Charsets.UTF_8))
        return d.digest(bytes).joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
    }
    fun sha(file:java.io.File):String {
        val d=MessageDigest.getInstance("SHA-1")
        val size=file.length()
        d.update(("blob "+size+"\u0000").toByteArray(Charsets.UTF_8))
        var total=0L
        file.inputStream().buffered().use{input->
            val buf=ByteArray(65536)
            while(true){val n=input.read(buf);if(n<0)break;total+=n;d.update(buf,0,n)}
        }
        require(total==size){"File size changed during verification."}
        return d.digest().joinToString(""){String.format(Locale.ROOT,"%02x",it.toInt() and 255)}
    }
    // Explicit ZIP overwrite authorization: GitHub wins for every matching path.
    // Unrelated local files (including remote deletions) are left in place.
    fun automaticRows(local:Map<String,String>,remote:Map<String,String>):List<SyncChange> =
        archiveRows(local,remote)
    fun plan(base:Map<String,String>,local:Map<String,String>,remote:Map<String,String>):List<SyncChange> =
        (base.keys+local.keys+remote.keys).sorted().mapNotNull { p ->
            val b=base[p];val l=local[p];val r=remote[p]
            when {
                l==r -> null
                l==b -> SyncChange(p,l,r,SyncDirection.PULL)
                r==b -> SyncChange(p,l,r,SyncDirection.PUSH)
                else -> SyncChange(p,l,r,SyncDirection.CONFLICT)
            }
        }
    // File-manager copy is additive/replacing only. Never infer a delete or replace a
    // conflicting file unless that exact path was explicitly selected.
    fun defaultCopyPaths(changes:List<SyncChange>):Set<String> =
        changes.filter{it.direction==SyncDirection.PULL && it.remote!=null}.map{it.path}.toSet()
    fun copyRows(changes:List<SyncChange>,selected:Set<String>):List<SyncChange> {
        val candidates=changes.filter{it.remote!=null && it.local!=it.remote &&
            it.direction in listOf(SyncDirection.PULL,SyncDirection.CONFLICT)}
        require(selected.all{p->candidates.any{it.path==p}}){"Invalid copy selection."}
        return candidates.filter{it.path in selected}.map{it.copy(direction=SyncDirection.PULL)}
    }
    // ZIP mode uses the complete remote snapshot, including locally changed files.
    // Local-only files are never deleted by this operation.
    fun archiveRows(local:Map<String,String>,remote:Map<String,String>):List<SyncChange> =
        remote.keys.sorted().filter{local[it]!=remote[it]}.map{SyncChange(it,local[it],remote[it],SyncDirection.PULL)}
    fun nextBase(base:Map<String,String>,local:Map<String,String>,remote:Map<String,String>,applied:List<SyncChange>):Map<String,String> {
        val out=base.toMutableMap()
        fun put(p:String,v:String?){if(v==null)out.remove(p) else out[p]=v}
        (base.keys+local.keys+remote.keys).forEach{if(local[it]==remote[it])put(it,local[it])}
        applied.forEach{require(it.direction!=SyncDirection.CONFLICT);put(it.path,if(it.direction==SyncDirection.PULL)it.remote else it.local)}
        return out
    }
    fun validatePaths(paths:Collection<String>) {
        require(paths.size<=MAX_FILES){"Project exceeds the 5,000-file preview limit."}
        require(paths.all(::allowed)){"Unsupported project path."}
        val lowered=paths.map{it.lowercase(Locale.ROOT)}.toSet()
        require(lowered.size==paths.size){"Case-insensitive file collision."}
        for(p in lowered){var parent=p.substringBeforeLast('/',"");while(parent.isNotEmpty()){require(parent !in lowered){"File/directory conflict."};parent=parent.substringBeforeLast('/',"")}}
    }
}
