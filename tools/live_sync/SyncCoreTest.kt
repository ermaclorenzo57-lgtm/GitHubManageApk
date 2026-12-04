package com.lomipe.devhub.core

import org.junit.Assert.*
import org.junit.Test

class SyncCoreTest {
    @Test fun clone(){val p=SyncCore.plan(emptyMap(),emptyMap(),mapOf("project.godot" to "a"));assertEquals(SyncDirection.PULL,p.single().direction)}
    @Test fun initialUpload(){assertEquals(SyncDirection.PUSH,SyncCore.plan(emptyMap(),mapOf("project.godot" to "a"),emptyMap()).single().direction)}
    @Test fun independentChanges(){
        val b=mapOf("a" to "1","b" to "1")
        val l=mapOf("a" to "2","b" to "1")
        val r=mapOf("a" to "1","b" to "2")
        val p=SyncCore.plan(b,l,r)
        assertEquals(listOf(SyncDirection.PUSH,SyncDirection.PULL),p.map{it.direction})
        assertEquals(mapOf("a" to "1","b" to "2"),SyncCore.nextBase(b,l,r,p.filter{it.direction==SyncDirection.PULL}))
    }
    @Test fun conflictAndDeletion(){
        val b=mapOf("a" to "1")
        assertEquals(SyncDirection.CONFLICT,SyncCore.plan(b,mapOf("a" to "2"),emptyMap()).single().direction)
        assertEquals(SyncDirection.PULL,SyncCore.plan(b,b,emptyMap()).single().direction)
        assertEquals(SyncDirection.PUSH,SyncCore.plan(b,emptyMap(),b).single().direction)
        assertTrue(SyncCore.plan(b,emptyMap(),emptyMap()).isEmpty())
    }
    @Test fun potatoCopyWithConflict(){
        val base=mapOf("main.gd" to "old","main.tscn" to "old","README.md" to "old","project.godot" to "old")
        val local=base+mapOf("project.godot" to "local","main.gd.uid" to "uid")
        val remote=base+mapOf("main.gd" to "new","main.tscn" to "new","README.md" to "new","project.godot" to "remote")
        val changes=SyncCore.plan(base,local,remote)
        val selected=SyncCore.defaultCopyPaths(changes)
        assertEquals(setOf("main.gd","main.tscn","README.md"),selected)
        val rows=SyncCore.copyRows(changes,selected)
        assertEquals(3,rows.size)
        assertEquals("old",SyncCore.nextBase(base,local,remote,rows)["project.godot"])
        assertEquals(4,SyncCore.copyRows(changes,selected+"project.godot").size)
    }
    @Test fun copyNeverDeletesOrUploads(){
        val changes=listOf(SyncChange("gone","old",null,SyncDirection.PULL),SyncChange("local","new",null,SyncDirection.PUSH),SyncChange("new",null,"new",SyncDirection.PULL))
        assertEquals(setOf("new"),SyncCore.defaultCopyPaths(changes))
        for(path in listOf("gone","local")){try{SyncCore.copyRows(changes,setOf(path));fail("Invalid selection")}catch(_:IllegalArgumentException){}}
    }
    @Test fun archiveReplacesMatchingFilesWithoutDeletingLocalOnly(){
        val l=mapOf("main.gd" to "old","main.tscn" to "edited","main.gd.uid" to "local","project.godot" to "old")
        val r=mapOf("main.gd" to "new","main.tscn" to "new","project.godot" to "old")
        val rows=SyncCore.archiveRows(l,r)
        assertEquals(listOf("main.gd","main.tscn"),rows.map{it.path})
        assertTrue(rows.all{it.direction==SyncDirection.PULL})
    }
    @Test fun automaticZipOverwriteRepairsStalePotatoProject(){
        val local=mapOf("main.gd" to "old","main.tscn" to "locally edited","project.godot" to "local settings","main.gd.uid" to "uid","removed.gd" to "keep","README.md" to "same")
        val remote=mapOf("main.gd" to "v1.3","main.tscn" to "v1.3","project.godot" to "repo settings","new.gd" to "new","README.md" to "same")
        val rows=SyncCore.automaticRows(local,remote)
        assertEquals(listOf("main.gd","main.tscn","new.gd","project.godot"),rows.map{it.path})
        assertTrue(rows.all{it.direction==SyncDirection.PULL && it.remote!=null})
        assertEquals(remote,local.filterKeys{it in remote}.toMutableMap().apply{rows.forEach{put(it.path,it.remote!!)}})
        assertTrue(SyncCore.automaticRows(remote+mapOf("main.gd.uid" to "uid"),remote).isEmpty())
    }
    @Test fun streamingHash(){
        val file=java.io.File.createTempFile("sync-hash-test",".tmp")
        try{file.writeText("potato");assertEquals(SyncCore.sha("potato".toByteArray()),SyncCore.sha(file))}finally{file.delete()}
    }
    @Test fun exclusions(){
        listOf("../x","a/.git/config","a/.godot/cache","a/.env","/root","a\\b",".github/workflows/a.yml","a/private.pem","export_presets.cfg").forEach{assertFalse(it,SyncCore.allowed(it))}
        listOf("project.godot","scenes/main.tscn","assets/hero.glb",".gdignore").forEach{assertTrue(it,SyncCore.allowed(it))}
    }
    @Test fun hash(){assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391",SyncCore.sha(byteArrayOf()))}
    @Test fun caseAndDirectoryCollisions(){
        for(paths in listOf(listOf("a","A"),listOf("a","a/b"))){try{SyncCore.validatePaths(paths);fail("Expected collision")}catch(_:IllegalArgumentException){}}
    }
}
