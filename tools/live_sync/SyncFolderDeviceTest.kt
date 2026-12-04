package com.lomipe.devhub.core

import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class SyncFolderDeviceTest{
    @Test fun emptyFolderZipThenOverwriteThroughDocumentsProvider(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val disk=File(ctx.filesDir,"sync-provider-fixture")
        disk.deleteRecursively();assertTrue(disk.mkdirs())
        val tree=DocumentsContract.buildTreeDocumentUri(ctx.packageName+".sync-test","root")
        val local=SyncLocal(ctx,tree)
        val stage=File(ctx.cacheDir,"sync-device-stage").apply{deleteRecursively();mkdirs()}
        try{
            assertEquals(0,local.probe())
            fun install(files:Map<String,String>){
                val expected=files.mapValues{SyncCore.sha(it.value.toByteArray())}
                val rows=SyncCore.automaticRows(local.scan(),expected)
                val zip=File(stage,"snapshot.zip")
                ZipOutputStream(zip.outputStream()).use{out->
                    for((path,content) in files){out.putNextEntry(ZipEntry("fixture/"+path));out.write(content.toByteArray());out.closeEntry()}
                }
                SyncArchive.stage(zip,expected,rows,stage)
                rows.forEachIndexed{i,row->local.putFrom(row.path,File(stage,"new-"+i))}
                assertTrue(expected.all{(path,hash)->local.hash(path)==hash})
            }
            val initial=mapOf("project.godot" to "config_version=5","main.gd" to "extends Control","main.tscn" to "[gd_scene format=3]","assets/test.txt" to "fixture")
            install(initial)
            assertEquals(initial.keys,local.scan().keys)
            assertEquals("extends Control",File(disk,"main.gd").readText())
            File(disk,"local-only.txt").writeText("preserve")
            install(initial+("main.gd" to "extends Node"))
            assertEquals("extends Node",File(disk,"main.gd").readText())
            assertEquals("preserve",File(disk,"local-only.txt").readText())
        }finally{stage.deleteRecursively();disk.deleteRecursively()}
    }
}
