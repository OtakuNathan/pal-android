// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import android.graphics.*
import androidx.core.graphics.PathParser
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.sin

/** Closed SVG subset used by the pinned project artwork, rendered by Android Canvas. */
internal class SvgAvatarArtwork(context:Context) {
    private sealed interface Brush {
        data object Empty:Brush
        data class Solid(val color:Int):Brush
        data class Gradient(val id:String):Brush
    }
    private data class Style(val fill:Brush=Brush.Solid(Color.BLACK),val stroke:Brush=Brush.Empty,
        val width:Float=1f,val cap:Paint.Cap=Paint.Cap.BUTT,val join:Paint.Join=Paint.Join.MITER)
    private data class Gradient(val radial:Boolean,val x1:Float,val y1:Float,val x2:Float,val y2:Float,
        val radius:Float,val colors:IntArray,val stops:FloatArray) {
        fun shader(bounds:RectF):Shader {
            val shader=if(radial) RadialGradient(x1,y1,radius,colors,stops,Shader.TileMode.CLAMP)
                else LinearGradient(x1,y1,x2,y2,colors,stops,Shader.TileMode.CLAMP)
            shader.setLocalMatrix(Matrix().apply { setScale(bounds.width().coerceAtLeast(.001f),bounds.height().coerceAtLeast(.001f));postTranslate(bounds.left,bounds.top) })
            return shader
        }
    }
    private sealed interface Node {
        val part:String
        val opacity:Float
        val bounds:RectF
        data class Group(override val part:String,override val opacity:Float,val children:List<Node>):Node {
            override val bounds=RectF().apply { children.forEach { union(it.bounds) } }
        }
        class Shape(override val part:String,override val opacity:Float,val path:Path,val style:Style):Node {
            val variants=HashMap<String,Drawing>()
            override val bounds=RectF().also { path.computeBounds(it,true);it.inset(-style.width,-style.width) }
        }
        data class SleepLetter(val index:Int,override val part:String="",override val opacity:Float=1f):Node {
            override val bounds=RectF(240f,50f,300f,145f)
        }
    }
    private data class Drawing(val path:Path,val fill:Paint?,val stroke:Paint?) {
        fun draw(canvas:Canvas) { fill?.let { canvas.drawPath(path,it) };stroke?.let { canvas.drawPath(path,it) } }
    }
    private val gradients=HashMap<String,Gradient>()
    private val letterPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(177,237,255);typeface=Typeface.DEFAULT_BOLD;textAlign=Paint.Align.CENTER }
    private val tree:Node
    init {
        val document=context.assets.open("avatar/pal.svg").use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
        val root=document.documentElement
        require(root.tagName=="svg" && root.getAttribute("viewBox")=="0 0 320 500") { "Unsupported avatar viewport" }
        root.children().single { it.tagName=="defs" }.children().filter { it.tagName in setOf("linearGradient","radialGradient") }.forEach { e->
            require(!e.hasAttribute("gradientUnits") && !e.hasAttribute("gradientTransform")) { "Unsupported avatar gradient coordinates" }
            val stops=e.children();require(stops.size>=2 && stops.all { it.tagName=="stop" })
            val radial=e.tagName=="radialGradient"
            gradients[e.getAttribute("id")]=Gradient(radial,e.number(if(radial) "cx" else "x1",if(radial) .5f else 0f),
                e.number(if(radial) "cy" else "y1",if(radial) .5f else 0f),e.number("x2",1f),e.number("y2",0f),e.number("r",.5f),
                stops.map { color(it.getAttribute("stop-color")) }.toIntArray(),stops.map { it.number("offset",0f) }.toFloatArray())
        }
        tree=parse(root,Style())
    }
    private fun Element.children():List<Element> =(0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.number(key:String,default:Float=0f):Float=if(!hasAttribute(key)) default else getAttribute(key).let { if(it.endsWith('%')) it.dropLast(1).toFloat()/100 else it.toFloat() }
    private fun color(value:String):Int=Color.parseColor(if(value.length==4 && value[0]=='#') "#"+value.drop(1).flatMap { listOf(it,it) }.joinToString("") else value)
    private fun brush(value:String):Brush=when {
        value=="none"->Brush.Empty
        value.startsWith("url(#") && value.endsWith(')')->Brush.Gradient(value.substring(5,value.length-1)).also { require(it.id in gradients) }
        else->Brush.Solid(color(value))
    }
    private fun path(data:String)=requireNotNull(PathParser.createPathFromPathData(data))
    private fun parse(e:Element,parent:Style):Node {
        require(!e.hasAttribute("transform") && !e.hasAttribute("filter")) { "Unsupported static avatar transform/filter" }
        val style=parent.copy(fill=if(e.hasAttribute("fill")) brush(e.getAttribute("fill")) else parent.fill,
            stroke=if(e.hasAttribute("stroke")) brush(e.getAttribute("stroke")) else parent.stroke,
            width=e.number("stroke-width",parent.width),
            cap=if(e.hasAttribute("stroke-linecap")) when(e.getAttribute("stroke-linecap")) { "round"->Paint.Cap.ROUND;"butt"->Paint.Cap.BUTT;else->error("Unsupported avatar line cap") } else parent.cap,
            join=if(e.hasAttribute("stroke-linejoin")) when(e.getAttribute("stroke-linejoin")) { "round"->Paint.Join.ROUND;"miter"->Paint.Join.MITER;else->error("Unsupported avatar join") } else parent.join)
        val part=e.getAttribute("data-part");val opacity=e.number("opacity",1f)
        if(e.tagName in setOf("svg","g")) return Node.Group(part,opacity,e.children().filter { it.tagName!="defs" }.map { parse(it,style) })
        if(e.tagName=="text") return Node.SleepLetter(e.getAttribute("data-z").toInt())
        val shape=when(e.tagName) {
            "path"->path(e.getAttribute("d"))
            "circle"->Path().apply { addCircle(e.number("cx"),e.number("cy"),e.number("r"),Path.Direction.CW) }
            "ellipse"->Path().apply { val x=e.number("cx");val y=e.number("cy");val rx=e.number("rx");val ry=e.number("ry");addOval(x-rx,y-ry,x+rx,y+ry,Path.Direction.CW) }
            "rect"->Path().apply { val x=e.number("x");val y=e.number("y");val rx=e.number("rx");addRoundRect(x,y,x+e.number("width"),y+e.number("height"),rx,e.number("ry",rx),Path.Direction.CW) }
            else->error("Unsupported avatar element: ${e.tagName}")
        }
        return Node.Shape(part,opacity,shape,style)
    }
    private fun paint(brush:Brush,style:Style,bounds:RectF,stroke:Boolean):Paint? {
        if(brush is Brush.Empty) return null
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style=if(stroke) Paint.Style.STROKE else Paint.Style.FILL
            strokeWidth=style.width;strokeCap=style.cap;strokeJoin=style.join
            when(brush) { is Brush.Solid->color=brush.color;is Brush.Gradient->shader=gradients.getValue(brush.id).shader(bounds);Brush.Empty->Unit }
        }
    }
    private fun drawing(path:Path,style:Style):Drawing {
        // SVG objectBoundingBox uses the curve's geometry, not its control hull.
        val points=path.approximate(.05f);val bounds=RectF(Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY)
        for(i in points.indices step 3) { val x=points[i+1];val y=points[i+2];bounds.left=minOf(bounds.left,x);bounds.top=minOf(bounds.top,y);bounds.right=maxOf(bounds.right,x);bounds.bottom=maxOf(bounds.bottom,y) }
        return Drawing(path,paint(style.fill,style,bounds,false),paint(style.stroke,style,bounds,true))
    }
    private fun shape(node:Node.Shape,pose:AvatarPose,mode:PalMode):Drawing {
        val variant=when(node.part) {
            "eye-left","eye-right"->if(pose.closedEyes) "closed" else if(pose.surprised) "wide" else "open"
            "brow-left","brow-right"->if(pose.thought && !pose.sleeping && mode==PalMode.THINKING) "thinking" else "normal"
            "mouth"->if(pose.surprised) "wide" else "normal"
            else->"static"
        }
        return node.variants.getOrPut(variant) {
            var style=node.style
            val data=when(node.part) {
                "eye-left","eye-right"->{
                    val x=if(node.part=="eye-left") 114 else 206
                    style=style.copy(fill=if(variant=="closed") Brush.Empty else Brush.Gradient("pal2d-eye"))
                    if(variant=="closed") "M${x-11} 209 Q$x 213 ${x+11} 209"
                    else { val ry=if(variant=="wide") 21 else 17;"M${x-16} 206 a16 $ry 0 1 0 32 0 a16 $ry 0 1 0 -32 0" }
                }
                "brow-left"->if(variant=="thinking") "M101 174 Q114 166 127 170" else "M101 177 Q114 171 127 177"
                "brow-right"->if(variant=="thinking") "M193 181 Q206 178 219 182" else "M193 177 Q206 171 219 177"
                "mouth"->if(variant=="wide") "M153 242 a7 9 0 1 0 14 0 a7 9 0 1 0 -14 0" else "M149 241 Q160 249 171 241"
                else->null
            }
            drawing(if(data==null) node.path else path(data),style)
        }
    }
    fun draw(canvas:Canvas,mode:PalMode,elapsed:Float,clock:Float,reduced:Boolean=false) {
        val pose=AvatarPose.at(mode,elapsed,clock,reduced)
        fun render(node:Node) {
            val opacity=when(node.part) { "sleep"->if(pose.sleeping) 1f else 0f;"thought"->if(pose.thought) .65f else 0f;"blush"->.12f;"snack","cup"->0f;else->node.opacity }
            if(opacity<=0f) return
            val b=node.bounds
            val save=if(opacity<1f) canvas.saveLayerAlpha(b.left,b.top,b.right,b.bottom,(opacity*255).toInt()) else canvas.save()
            when(node.part) { "body"->canvas.translate(0f,pose.bodyY);"head"->canvas.rotate(pose.headTilt,160f,276f) }
            when(node) {
                is Node.Group->node.children.forEach(::render)
                is Node.Shape->shape(node,pose,mode).draw(canvas)
                is Node.SleepLetter->{
                    val p=if(reduced) (node.index+.5f)/3 else (elapsed/3.3f+node.index/3f)%1f
                    letterPaint.textSize=11+p*7;letterPaint.alpha=((if(reduced) .7f else sin(p*Math.PI).toFloat()*.8f)*255).toInt().coerceIn(0,255)
                    canvas.drawText(if(node.index==2) "Z" else "z",253+p*22,128-p*64,letterPaint)
                }
            }
            canvas.restoreToCount(save)
        }
        render(tree)
    }
}
