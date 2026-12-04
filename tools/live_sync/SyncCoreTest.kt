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
    @Test fun exclusions(){
        listOf("../x","a/.git/config","a/.godot/cache","a/.env","/root","a\\b",".github/workflows/a.yml","a/private.pem","export_presets.cfg").forEach{assertFalse(it,SyncCore.allowed(it))}
        listOf("project.godot","scenes/main.tscn","assets/hero.glb",".gdignore").forEach{assertTrue(it,SyncCore.allowed(it))}
    }
    @Test fun hash(){assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391",SyncCore.sha(byteArrayOf()))}
    @Test fun caseAndDirectoryCollisions(){
        for(paths in listOf(listOf("a","A"),listOf("a","a/b"))){try{SyncCore.validatePaths(paths);fail("Expected collision")}catch(_:IllegalArgumentException){}}
    }
}
