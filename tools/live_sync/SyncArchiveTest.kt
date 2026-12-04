package com.lomipe.devhub.core

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.file.Files
import java.util.zip.*

class SyncArchiveTest {
    private fun zip(vararg entries:Pair<String,String>):ByteArray{
        val b=ByteArrayOutputStream()
        ZipOutputStream(b).use{z->entries.forEach{(n,v)->z.putNextEntry(ZipEntry(n));z.write(v.toByteArray());z.closeEntry()}}
        return b.toByteArray()
    }
    @Test fun matchingArchive(){
        val dir=Files.createTempDirectory("synczip").toFile()
        try{
            val remote=mapOf("main.gd" to SyncCore.sha("new".toByteArray()),"main.tscn" to SyncCore.sha("scene".toByteArray()))
            val rows=SyncCore.archiveRows(emptyMap(),remote)
            SyncArchive.stage(zip("repo/main.gd" to "new","repo/main.tscn" to "scene"),remote,rows,dir)
            assertEquals("new",File(dir,"new-0").readText())
            assertEquals("scene",File(dir,"new-1").readText())
        }finally{dir.deleteRecursively()}
    }
    @Test fun rejectUnsafeAndMismatchedArchives(){
        val dir=Files.createTempDirectory("synczip").toFile()
        try{
            val remote=mapOf("main.gd" to SyncCore.sha("new".toByteArray()))
            val rows=SyncCore.archiveRows(emptyMap(),remote)
            for(b in listOf(zip("repo/../outside" to "bad"),zip("repo/main.gd" to "wrong"),zip("repo/README.md" to "extra"))){
                try{SyncArchive.stage(b,remote,rows,dir);fail("Invalid archive accepted")}catch(_:IllegalArgumentException){}catch(_:IllegalStateException){}
            }
        }finally{dir.deleteRecursively()}
    }
}
