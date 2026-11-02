// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import android.graphics.*
import androidx.core.graphics.PathParser
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.sin

/** Native renderer for the pinned runtime raster/SVG rig. */
internal class RasterAvatarArtwork(private val context:Context) {
    companion object { const val WIDTH=591.333f;const val HEIGHT=887f }
    private data class Ink(val fill:String="black",val stroke:String="none",val width:Float=1f)
    private sealed interface Node {
        data class Group(val children:List<Node>):Node
        data class Shape(val path:Path,val fill:Paint?,val stroke:Paint?):Node
        data class Texture(val name:String,val rect:RectF):Node
        data class Layer(val id:String,val opacity:Float,val matrix:Matrix,val clip:Path?,val child:Node):Node
        data object Face:Node
    }
    private val ids=HashMap<String,Element>()
    private val textures=HashMap<String,Bitmap>()
    private val paths=HashMap<String,Path>()
    private val imagePaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glow=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(49,230,255);style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND;setShadowLayer(5f,0f,0f,0x9931e6ff.toInt()) }
    private val eyePaint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val letters=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.rgb(154,223,255);typeface=Typeface.MONOSPACE;textAlign=Paint.Align.CENTER }
    private val tree:Node
    init {
        val root=context.assets.open("avatar/pal.svg").use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement }
        require(root.getAttribute("viewBox")=="0 0 591.333 887")
        fun index(e:Element) { if(e.hasAttribute("id")) require(ids.put(e.getAttribute("id"),e)==null) { "Duplicate rig id" };e.children().forEach(::index) }
        index(root);tree=parse(root,Ink())
    }
    private fun Element.children()=(0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    private fun Element.number(name:String,default:Float=0f)=if(hasAttribute(name)) getAttribute(name).toFloat() else default
    private fun path(data:String)=paths.getOrPut(data) { requireNotNull(PathParser.createPathFromPathData(data)) }
    private fun color(value:String)=Color.parseColor(value)
    private fun geometry(e:Element):Path=when(e.tagName) {
        "path"->path(e.getAttribute("d")).apply { if(e.getAttribute("fill-rule")=="evenodd") fillType=Path.FillType.EVEN_ODD }
        "rect"->Path().apply { val x=e.number("x");val y=e.number("y");addRoundRect(x,y,x+e.number("width"),y+e.number("height"),e.number("rx"),e.number("ry",e.number("rx")),Path.Direction.CW) }
        "circle"->Path().apply { addCircle(e.number("cx"),e.number("cy"),e.number("r"),Path.Direction.CW) }
        "ellipse"->Path().apply { val x=e.number("cx");val y=e.number("cy");val a=e.number("rx");val b=e.number("ry");addOval(x-a,y-b,x+a,y+b,Path.Direction.CW) }
        else->error("Unsupported rig geometry ${e.tagName}")
    }
    private fun transform(value:String):Matrix {
        val matrix=Matrix();var end=0
        for(m in Regex("([A-Za-z]+)\\(([^)]*)\\)").findAll(value)) {
            require(value.substring(end,m.range.first).isBlank());end=m.range.last+1
            val v=m.groupValues[2].trim().split(Regex("[ ,]+")).map(String::toFloat)
            when(m.groupValues[1]) {
                "translate"->{ require(v.size in 1..2);matrix.preTranslate(v[0],v.getOrElse(1){0f}) }
                "scale"->{ require(v.size in 1..2);matrix.preScale(v[0],v.getOrElse(1){v[0]}) }
                "rotate"->{ require(v.size==1 || v.size==3);matrix.preRotate(v[0],v.getOrElse(1){0f},v.getOrElse(2){0f}) }
                else->error("Unsupported rig transform")
            }
        }
        require(value.substring(end).isBlank());return matrix
    }
    private fun ink(value:String,style:Ink,bounds:RectF,stroke:Boolean):Paint? {
        if(value=="none") return null
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style=if(stroke) Paint.Style.STROKE else Paint.Style.FILL
            strokeWidth=style.width;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
            if(value.startsWith("url(#")) {
                val e=ids.getValue(value.substring(5,value.length-1));require(e.tagName=="linearGradient")
                val stops=e.children();val colors=stops.map { color(it.getAttribute("stop-color")) }.toIntArray()
                val positions=stops.map { it.number("offset",0f) }.toFloatArray()
                shader=LinearGradient(bounds.left,bounds.top,bounds.right,bounds.top,colors,positions,Shader.TileMode.CLAMP)
            } else color=color(value)
        }
    }
    private fun parse(e:Element,parent:Ink,depth:Int=0):Node {
        require(depth<50) { "Recursive rig reference" }
        if(e.getAttribute("data-layer")=="eye-overlay") return Node.Face
        val style=Ink(if(e.hasAttribute("fill")) e.getAttribute("fill") else parent.fill,
            if(e.hasAttribute("stroke")) e.getAttribute("stroke") else parent.stroke,e.number("stroke-width",parent.width))
        val child=when(e.tagName) {
            "svg","g"->Node.Group(e.children().filter { it.tagName!="defs" }.map { parse(it,style,depth+1) })
            "use"->{ val id=e.getAttribute("href");require(id.startsWith('#'));parse(ids.getValue(id.drop(1)),style,depth+1) }
            "image"->{
                val name=e.getAttribute("href");require(Regex("[a-z-]+\\.png").matches(name))
                val x=e.number("x");val y=e.number("y");Node.Texture(name,RectF(x,y,x+e.number("width"),y+e.number("height")))
            }
            else->{ val shape=geometry(e);val b=RectF();shape.computeBounds(b,true);Node.Shape(shape,ink(style.fill,style,b,false),ink(style.stroke,style,b,true)) }
        }
        val clip=e.getAttribute("clip-path").takeIf { it.isNotEmpty() }?.let { ref->
            require(ref.startsWith("url(#") && ref.endsWith(')'))
            val definition=ids.getValue(ref.substring(5,ref.length-1));require(definition.tagName=="clipPath")
            Path().apply { definition.children().forEach { addPath(geometry(it)) } }
        }
        return Node.Layer(e.getAttribute("id"),e.number("opacity",1f),transform(e.getAttribute("transform")),clip,child)
    }
    private fun line(canvas:Canvas,data:String,width:Float=3f,alpha:Float=1f) {
        glow.strokeWidth=width;glow.alpha=(alpha*255).toInt().coerceIn(0,255);canvas.drawPath(path(data),glow)
    }
    private fun face(canvas:Canvas,mode:PalMode,pose:AvatarPose,elapsed:Float,reduced:Boolean) {
        val sleep=mode==PalMode.SLEEPING;val error=mode==PalMode.ERROR
        if(error) line(canvas,"M218 260 L254 296 M254 260 L218 296 M338 260 L374 296 M374 260 L338 296",6f)
        else if(sleep) line(canvas,"M211 279 Q236 285 261 279 M331 279 Q356 285 381 279",6f)
        else {
            for((index,x) in listOf(236f,356f).withIndex()) {
                val save=canvas.save();val lid=Path().apply { addOval(x-30,279-30*pose.eyeOpen,x+30,279+30*pose.eyeOpen,Path.Direction.CW) };canvas.clipPath(lid)
                eyePaint.color=Color.WHITE;eyePaint.shader=RadialGradient(x-4.64f,273.2f,37.7f,intArrayOf(0xffb4ffff.toInt(),0xff28edff.toInt(),0xff03bdff.toInt(),0xff0865df.toInt()),floatArrayOf(0f,.42f,.76f,1f),Shader.TileMode.CLAMP)
                canvas.drawCircle(x,279f,29f,eyePaint)
                val pupil=x+(if(index==0) 6 else -4)+pose.lookX;val y=279+pose.lookY
                eyePaint.shader=RadialGradient(pupil,y,14f,intArrayOf(0xff061936.toInt(),0xff063b87.toInt(),0xff075dd2.toInt()),floatArrayOf(0f,.75f,1f),Shader.TileMode.CLAMP);canvas.drawCircle(pupil,y,14f,eyePaint)
                eyePaint.shader=null;eyePaint.color=0xffe8ffff.toInt();canvas.drawCircle(pupil+5,y-9,5f,eyePaint)
                eyePaint.color=0xa668dcff.toInt();canvas.drawCircle(pupil-5,y+7,2f,eyePaint);canvas.restoreToCount(save)
            }
            if(pose.eyeOpen<1f) line(canvas,"M210 281 Q236 277 262 281 M330 281 Q356 277 382 281",3.5f,Math.pow((1-pose.eyeOpen).toDouble(),10.0).toFloat())
        }
        line(canvas,"M218 235 Q234 226 250 230 M342 230 Q358 226 374 235",5f)
        if(error) {
            val mouth=path("M281 316 Q296 305 311 316 L309 333 Q296 343 283 333 Z")
            eyePaint.shader=null;eyePaint.color=0xff08273a.toInt();canvas.drawPath(mouth,eyePaint);glow.alpha=255;glow.strokeWidth=3f;canvas.drawPath(mouth,glow)
        } else line(canvas,if(sleep || mode==PalMode.THINKING) "M287 318 Q296 318 305 318" else "M281 315 Q296 329 311 315")
        line(canvas,"M213 311 l-4 4 M221 311 l-4 4 M229 311 l-4 4 M363 311 l-4 4 M371 311 l-4 4 M379 311 l-4 4",2f,.6f)
        if(mode==PalMode.WORKING) { letters.color=0xff81eaff.toInt();letters.textSize=25f;letters.alpha=255;canvas.drawText("· · ·",296f,100f,letters) }
        if(sleep) repeat(3) { i->
            val phase=if(reduced) (i+.5f)/3 else (elapsed/3.2f+i/3f)%1f
            letters.color=0xff9adfff.toInt();letters.textSize=27+phase*17;letters.alpha=((if(reduced) .7f else sin(phase*Math.PI).toFloat()*.85f)*255).toInt().coerceIn(0,255)
            canvas.drawText(if(i==0) "Z" else "z",373+14*sin(phase*Math.PI).toFloat()+phase*22,144-phase*102,letters)
        }
    }
    fun draw(canvas:Canvas,mode:PalMode,elapsed:Float,clock:Float,reduced:Boolean=false) {
        val pose=AvatarPose.at(mode,elapsed,clock,reduced)
        fun render(node:Node) {
            when(node) {
                is Node.Layer->{
                    val opacity=when(node.id) { "rest-hand"->if(pose.scratch) 0f else 1f;"scratch-hand"->if(pose.scratch) 1f else 0f;else->node.opacity }
                    if(opacity<=0f) return
                    val save=canvas.save();canvas.concat(node.matrix)
                    when(node.id) { "shoulder-joint"->canvas.rotate(pose.shoulder,199f,415f);"elbow-joint"->canvas.rotate(pose.elbow,177f,483f);"wrist-joint"->canvas.rotate(pose.wrist,155f,575f) }
                    node.clip?.let { canvas.clipPath(it) }
                    val alpha=if(opacity<1) canvas.saveLayerAlpha(null,(opacity*255).toInt()) else null
                    render(node.child);alpha?.let { canvas.restoreToCount(it) };canvas.restoreToCount(save)
                }
                is Node.Group->node.children.forEach(::render)
                is Node.Shape->{ node.fill?.let { canvas.drawPath(node.path,it) };node.stroke?.let { canvas.drawPath(node.path,it) } }
                is Node.Texture->{
                    val bitmap=textures.getOrPut(node.name) { context.assets.open("avatar/${node.name}").use { requireNotNull(BitmapFactory.decodeStream(it)) } }
                    canvas.drawBitmap(bitmap,null,node.rect,imagePaint)
                }
                Node.Face->face(canvas,mode,pose,elapsed,reduced)
            }
        }
        val save=canvas.save();canvas.scale(1f,pose.breathingScale,WIDTH/2,HEIGHT*.7f);render(tree);canvas.restoreToCount(save)
    }
}
