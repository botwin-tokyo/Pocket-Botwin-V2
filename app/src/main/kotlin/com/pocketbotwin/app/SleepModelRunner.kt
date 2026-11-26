package com.pocketbotwin.app

import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** CPU-only local inference. Weights are privately provisioned, never bundled or downloaded. */
object SleepModelRunner {
    fun infer(model:File,inputs:List<FloatArray>,epochs:Int):FloatArray {
        require(epochs in 2..2880 && inputs.size==3)
        require(inputs.map{it.size}==listOf(epochs*60,epochs,epochs*12))
        require(inputs.all{a->a.all{it.isFinite()}})
        require(model.length() in 1..4_000_000)
        Interpreter(model,Interpreter.Options().setNumThreads(2).setUseXNNPACK(false)).use { interpreter ->
            val shapes=listOf(intArrayOf(1,1,epochs*60),intArrayOf(1,epochs,1),intArrayOf(1,epochs,12))
            require(interpreter.inputTensorCount==3 && interpreter.outputTensorCount==1)
            shapes.forEachIndexed{i,shape->interpreter.resizeInput(i,shape)}
            interpreter.allocateTensors()
            val buffers=inputs.map { values ->ByteBuffer.allocateDirect(values.size*4).order(ByteOrder.nativeOrder()).apply{asFloatBuffer().put(values)} }
            val output=ByteBuffer.allocateDirect(epochs*4*4).order(ByteOrder.nativeOrder())
            interpreter.runForMultipleInputsOutputs(buffers.toTypedArray(),mapOf(0 to output))
            require(interpreter.getOutputTensor(0).shape().contentEquals(intArrayOf(1,epochs,4))) {"Unexpected model output shape"}
            return FloatArray(epochs*4).also{output.rewind();output.asFloatBuffer().get(it);require(it.all{v->v.isFinite()})}
        }
    }
    fun sha256(file:File)=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString(""){"%02x".format(it)}
}
