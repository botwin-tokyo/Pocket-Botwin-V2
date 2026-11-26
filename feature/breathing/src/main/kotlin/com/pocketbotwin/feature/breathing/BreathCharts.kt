package com.pocketbotwin.feature.breathing

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import java.util.Locale

/** Shared screen/export renderer. Unsimplified numeric data stays in the repository. */
internal object BreathChartRenderer {
    val colors=intArrayOf(0xff126b63.toInt(),0xff3366b1.toInt(),0xffb56118.toInt(),0xff8a459b.toInt())
    fun draw(canvas:Canvas,width:Float,height:Float,trials:List<BreathTrial>,flow:Boolean,selected:Int=0,background:Int=AndroidColor.WHITE,foreground:Int=AndroidColor.DKGRAY,grid:Int=0xffe1e6e9.toInt(),accent:Int?=null,zoom:Float=1f,panX:Float=.5f,panY:Float=.5f) {
        val bounds=canvas.save();canvas.clipRect(0f,0f,width,height)
        val p=Paint(Paint.ANTI_ALIAS_FLAG);canvas.drawColor(background)
        fun text(s:String,x:Float,y:Float,size:Float=13f,color:Int=foreground){p.color=color;p.textSize=size;p.style=Paint.Style.FILL;canvas.drawText(s,x,y,p)}
        text(if(flow)"FLOW / VOLUME" else "VOLUME / TIME",52f,22f,16f)
        val curves=trials.map {if(flow)it.flowVolume else it.volumeTime};val all=curves.flatten()
        val fullX=maxOf(if(flow)8.0 else 15.0,kotlin.math.ceil(all.maxOfOrNull {it.x}?:0.0));val fullY=maxOf(if(flow)16.0 else 8.0,kotlin.math.ceil(all.maxOfOrNull {it.y}?:0.0))
        val lowY=if(flow&&(all.minOfOrNull {it.y}?:0.0)<0)-maxOf(8.0,kotlin.math.ceil(-(all.minOf {it.y}))) else 0.0
        val factor=zoom.coerceIn(1f,8f);val xRange=fullX/factor;val xMin=(fullX-xRange)*panX.coerceIn(0f,1f)
        val yRange=(fullY-lowY)/factor;val yMin=lowY+(fullY-lowY-yRange)*panY.coerceIn(0f,1f);val yMax=yMin+yRange
        val availableW=(width-85f).coerceAtLeast(40f);val availableH=(height-100f).coerceAtLeast(40f)
        val scale=if(flow)minOf(availableW/xRange,2*availableH/(yMax-yMin)) else availableW/xRange
        val plotW=if(flow)(xRange*scale).toFloat() else availableW;val plotH=if(flow)((yMax-yMin)*scale/2).toFloat() else availableH
        val left=55f;val top=43f
        fun x(v:Double)=left+((v-xMin)/xRange*plotW).toFloat()
        fun y(v:Double)=top+((yMax-v)/(yMax-yMin)*plotH).toFloat()
        for(i in 0..8){val vx=xMin+xRange*i/8;val vy=yMin+(yMax-yMin)*i/8;p.color=grid;p.strokeWidth=1f;canvas.drawLine(x(vx),top,x(vx),top+plotH,p);canvas.drawLine(left,y(vy),left+plotW,y(vy),p);text(String.format(Locale.US,"%.1f",vx),x(vx)-8,top+plotH+18,11f);text(String.format(Locale.US,"%.1f",vy),8f,y(vy)+4,11f)}
        p.color=foreground;p.strokeWidth=1.5f;canvas.drawLine(left,top,left,top+plotH,p);canvas.drawLine(left,y(0.0).coerceIn(top,top+plotH),left+plotW,y(0.0).coerceIn(top,top+plotH),p)
        text(if(flow)"Volume (L)" else "Time (s)",left+plotW/2-30,top+plotH+38,12f);text(if(flow)"Flow (L/s)" else "Volume (L)",8f,37f,11f)
        val save=canvas.save();canvas.clipRect(left,top,left+plotW,top+plotH)
        curves.forEachIndexed {index,points->p.color=if(index==selected&&accent!=null)accent else colors[index%colors.size];p.alpha=if(index==selected)255 else 170;p.strokeWidth=if(index==selected)2.5f else 1.5f
            points.zipWithNext().forEach {(a,b)->if(flow||b.x-a.x<=0.35)canvas.drawLine(x(a.x),y(a.y),x(b.x),y(b.y),p)}
        };canvas.restoreToCount(save);p.alpha=255
        if(all.isEmpty())text("Curve unavailable",left+16,top+plotH/2,16f)
        canvas.restoreToCount(bounds)
    }
}

@Composable fun BreathCharts(trials:List<BreathTrial>,selected:Int=0,expanded:Boolean=false) {
    Column {
    if(trials.isNotEmpty())Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        trials.forEachIndexed {index,trial->Text("Trace ${index+1}${if(!trial.complete)" (partial)" else ""}",color=if(index==selected)MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color(BreathChartRenderer.colors[index%BreathChartRenderer.colors.size]),style=MaterialTheme.typography.labelMedium)}
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if(maxWidth>=700.dp)Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            BreathPlot(trials,selected,expanded,true,Modifier.weight(1f))
            BreathPlot(trials,selected,expanded,false,Modifier.weight(1f))
        } else Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            BreathPlot(trials,selected,expanded,true,Modifier.fillMaxWidth())
            BreathPlot(trials,selected,expanded,false,Modifier.fillMaxWidth())
        }
    }
    }
}

@Composable private fun BreathPlot(trials:List<BreathTrial>,selected:Int,expanded:Boolean,flow:Boolean,modifier:Modifier) {
    val palette=MaterialTheme.colorScheme
    var zoom by rememberSaveable(expanded){mutableFloatStateOf(1f)}
    var panX by rememberSaveable(expanded){mutableFloatStateOf(.5f)}
    var panY by rememberSaveable(expanded){mutableFloatStateOf(.5f)}
    Column(modifier) {
        if(expanded) {
            Row {TextButton(enabled=zoom>1f,onClick={zoom=(zoom/1.5f).coerceAtLeast(1f)}){Text("Zoom out")};TextButton(enabled=zoom<8f,onClick={zoom=(zoom*1.5f).coerceAtMost(8f)}){Text("Zoom in")};TextButton(onClick={zoom=1f;panX=.5f;panY=.5f}){Text("Reset")}}
            Text("Pinch to zoom; drag to pan. Axes show the visible range.",style=MaterialTheme.typography.labelSmall)
        }
        val gestures=if(expanded)Modifier.pointerInput(Unit){detectTransformGestures {_,pan,scale,_->zoom=(zoom*scale).coerceIn(1f,8f);if(zoom>1f){panX=(panX-pan.x/size.width).coerceIn(0f,1f);panY=(panY+pan.y/size.height).coerceIn(0f,1f)}}} else Modifier
        Canvas(Modifier.fillMaxWidth().height(if(expanded)360.dp else 255.dp).then(gestures).semantics {contentDescription=if(flow)"Flow-volume chart: volume in liters, flow in liters per second" else "Volume-time chart: time in seconds, volume in liters"}) {
            val c=drawContext.canvas.nativeCanvas;val save=c.save();val logicalWidth=size.width/density;val ratio=density;c.scale(ratio,ratio);BreathChartRenderer.draw(c,logicalWidth,size.height/ratio,trials,flow,selected,palette.surface.toArgb(),palette.onSurface.toArgb(),palette.outlineVariant.toArgb(),palette.primary.toArgb(),zoom,panX,panY);c.restoreToCount(save)
        }
    }
}
