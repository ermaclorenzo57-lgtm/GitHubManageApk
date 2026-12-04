package com.lomipe.devhub.core

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File

/** Debug-only private fixture; access protected by MANAGE_DOCUMENTS. */
class SyncTestProvider:DocumentsProvider(){
    private val root get()=File(requireNotNull(context).filesDir,"sync-provider-fixture").apply{mkdirs()}
    override fun onCreate()=true
    private fun file(id:String):File{
        val base=root.canonicalFile
        val result=if(id=="root")base else File(base,id.removePrefix("root/")).canonicalFile
        require(result==base||result.path.startsWith(base.path+File.separator))
        return result
    }
    private fun id(f:File)=if(f==root)"root" else "root/"+f.relativeTo(root).invariantSeparatorsPath
    override fun queryRoots(projection:Array<out String>?):Cursor{
        val columns=projection?:arrayOf(Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID,Root.COLUMN_TITLE,Root.COLUMN_FLAGS)
        return MatrixCursor(columns).apply{addRow(columns.map{when(it){Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID->"root";Root.COLUMN_TITLE->"Sync test";Root.COLUMN_FLAGS->0;else->null}})}
    }
    private fun docs(projection:Array<out String>?,files:List<File>):Cursor{
        val columns=projection?:arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS,Document.COLUMN_SIZE)
        return MatrixCursor(columns).apply{
            files.forEach{f->addRow(columns.map{when(it){
                Document.COLUMN_DOCUMENT_ID->id(f)
                Document.COLUMN_DISPLAY_NAME->f.name
                Document.COLUMN_MIME_TYPE->if(f.isDirectory)Document.MIME_TYPE_DIR else "application/octet-stream"
                Document.COLUMN_FLAGS->if(f.isDirectory)Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE
                Document.COLUMN_SIZE->f.length()
                else->null
            }})}
        }
    }
    override fun queryDocument(documentId:String,projection:Array<out String>?):Cursor=docs(projection,listOf(file(documentId)).filter{it.exists()})
    override fun queryChildDocuments(parentDocumentId:String,projection:Array<out String>?,sortOrder:String?):Cursor=docs(projection,file(parentDocumentId).listFiles()?.toList().orEmpty())
    override fun isChildDocument(parentDocumentId:String,documentId:String):Boolean=file(documentId).path.startsWith(file(parentDocumentId).path+File.separator)
    override fun createDocument(parentDocumentId:String,mimeType:String,displayName:String):String{
        require(displayName.isNotBlank()&&!displayName.contains('/')&&displayName!=".."&&displayName!=".")
        val f=File(file(parentDocumentId),displayName)
        require(if(mimeType==Document.MIME_TYPE_DIR)f.mkdir() else f.createNewFile())
        return id(f)
    }
    override fun deleteDocument(documentId:String){require(documentId!="root"&&file(documentId).delete())}
    override fun openDocument(documentId:String,mode:String,signal:CancellationSignal?):ParcelFileDescriptor=ParcelFileDescriptor.open(file(documentId),ParcelFileDescriptor.parseMode(mode))
}
