package com.lomipe.devhub.core

import java.io.*
import java.util.Locale
import java.util.zip.ZipInputStream

/** Read archive into private staging only. Never write an entry's supplied path to disk. */
object SyncArchive {
    fun stage(zip:ByteArray,expected:Map<String,String>,rows:List<SyncChange>,temp:File){
        require(zip.size<=64*1024*1024)
        require(expected.size<=SyncCore.MAX_FILES)
        val selected=rows.mapIndexed{i,c->c.path to i}.toMap()
        require(selected.size==rows.size && selected.keys.all{it in expected})
        val seen=hashSetOf<String>()
        val all=hashSetOf<String>()
        var root:String?=null
        var total=0L
        var entries=0
        ZipInputStream(ByteArrayInputStream(zip)).use{input->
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
                val out=ByteArrayOutputStream()
                val buf=ByteArray(32768)
                while(true){
                    val n=input.read(buf);if(n<0)break
                    total+=n
                    require(total<=256L*1024*1024 && out.size()+n<=SyncCore.MAX_FILE){"ZIP expansion limit exceeded."}
                    out.write(buf,0,n)
                }
                val bytes=out.toByteArray()
                if(SyncCore.allowed(path)){
                    val hash=expected[path]?:error("Unexpected archive file: "+path)
                    require(SyncCore.sha(bytes)==hash){"Archive does not match commit: "+path}
                    require(!bytes.take(64).toByteArray().toString(Charsets.UTF_8).startsWith("version https://git-lfs.github.com/spec/v1")){"Git LFS is not supported."}
                    require(seen.add(path))
                    selected[path]?.let{i->FileOutputStream(File(temp,"new-"+i)).use{it.write(bytes);it.fd.sync()}}
                }
                input.closeEntry()
            }
        }
        require(seen==expected.keys){"ZIP is missing tracked files; no project files changed."}
    }
}
