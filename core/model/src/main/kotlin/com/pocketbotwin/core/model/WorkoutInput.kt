package com.pocketbotwin.core.model

/** Bounded reader supported on every app API level; never trusts provider-reported size. */
fun java.io.InputStream.readWorkoutBounded(limit:Int):ByteArray {
    require(limit in 1..50_000_000)
    val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
    while(true) {
        val count=read(buffer,0,minOf(buffer.size,limit+1-output.size()))
        if(count<0)break
        require(output.size()+count<=limit){"Input exceeds allowed size"}
        output.write(buffer,0,count)
    }
    return output.toByteArray()
}
