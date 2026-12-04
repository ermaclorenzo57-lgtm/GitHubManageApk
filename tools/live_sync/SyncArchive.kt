package com.lomipe.devhub.core

import java.io.*
import java.util.Locale
import java.util.zip.ZipInputStream

/** Read archive into private staging only. Never write an entry's supplied path to disk. */
object SyncArchive {
    fun stage(zip:ByteArray,expected:Map<String,String>,rows:List<SyncChange>,temp:File){
        val file=File(temp,"test-archive.zip")
        file.writeBytes(zip)
        try{stage(file,expected,rows,temp)}finally{file.delete()}
    }
    fun stage(zip:File,expected:Map<String,String>,rows:List<SyncChange>,temp:File){
        require(zip.length()<=SyncCore.MAX_ZIP)
        require(expected.size<=SyncCore.MAX_FILES)
        val selected=rows.mapIndexed{i,c->c.path to i}.toMap()
        require(selected.size==rows.size && selected.keys.all{it in expected})
        val seen=hashSetOf<String>()
        val all=hashSetOf<String>()
        var root:String?=null
        var total=0L
        var entries=0
        ZipInputStream(zip.inputStream().buffered()).use{input->
            while(true){
                val entry=input.nextEntry?:break
                require(++entries<=15000){"Too many ZIP entries."}
                val name=entry.name.removeSuffix("/")
                require(name.isNotBlank()&&!name.startsWith("/")&&!name.contains('\\')&&name.none{it.code<32||it.code==127}){"Unsafe ZIP path."}
                val parts=name.split('/')
                require(parts.all{it.isNotBlank()&&it!="."&&it!=".."}){"Unsafe ZIP path."}
                if(root==null)root=parts.first()
                require(root==parts.first()){"ZIP has multiple roots."}
                if(parts.size==1){require(entry.isDirectory){"ZIP root must be a folder."};input.closeEntry();continue}
                val path=parts.drop(1).joinToString("/")
                require(all.add(path.lowercase(Locale.ROOT))){"Duplicate ZIP path."}
                if(entry.isDirectory){input.closeEntry();continue}
                // Even excluded entries are drained under the expanded byte limit.
                val spool=File(temp,"entry.tmp")
                try{
                    var size=0L
                    FileOutputStream(spool).use{out->
                        val buf=ByteArray(65536)
                        while(true){
                            val n=input.read(buf);if(n<0)break
                            size+=n;total+=n
                            require(total<=SyncCore.MAX_STAGE && size<=SyncCore.MAX_FILE){"ZIP expansion limit exceeded."}
                            out.write(buf,0,n)
                        }
                        out.fd.sync()
                    }
                    if(SyncCore.allowed(path)){
                        val hash=expected[path]?:error("Unexpected archive file: "+path)
                        require(SyncCore.sha(spool)==hash){"Archive does not match commit: "+path}
                        val first=spool.inputStream().use{val b=ByteArray(64);val n=it.read(b);if(n<0)"" else String(b,0,n,Charsets.UTF_8)}
                        require(!first.startsWith("version https://git-lfs.github.com/spec/v1")){"Git LFS is not supported."}
                        require(seen.add(path))
                        selected[path]?.let{i->require(spool.renameTo(File(temp,"new-"+i))){"Cannot stage archive entry."}}
                    }
                }finally{spool.delete()}
                input.closeEntry()
            }
        }
        require(seen==expected.keys){"ZIP is missing tracked files; no project files changed."}
    }
}
