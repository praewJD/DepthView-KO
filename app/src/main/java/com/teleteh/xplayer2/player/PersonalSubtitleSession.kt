package com.teleteh.xplayer2.player

import android.content.Context
import android.graphics.Color
import android.text.Layout
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView

/** Separate overlay: built-in subtitle renderer, playback and stereo shader remain unchanged. */
@UnstableApi
internal class PersonalSubtitleSession(private val context: Context) {
    private val prefs=context.getSharedPreferences("personal_subtitles",Context.MODE_PRIVATE)
    private var file: ByteArray?=null
    private var parsed: KoreanSubtitleText.Parsed?=null
    private var timeline: KoreanSubtitleText.Timeline?=null
    var filename: String?=null
        private set
    private var sourceKey: String?=null
    var delay=0
        private set
    private var size=prefs.getInt("size",54).coerceIn(25,100)
    private var bottom=prefs.getInt("bottom",92).coerceIn(20,98)
    private var blackBackground=prefs.getBoolean("black_background",false)
    private val styles=java.util.WeakHashMap<PlayerView,Triple<Int,Int,Boolean>>()
    private fun captionStyle() = CaptionStyleCompat(
        Color.WHITE,
        if(blackBackground) Color.BLACK else Color.TRANSPARENT,
        Color.TRANSPARENT,
        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
        Color.BLACK,
        null
    )
    private data class FrameKey(val lines:List<KoreanSubtitleText.Line>,val size:Int,val bottom:Int,val blackBackground:Boolean)
    private val frames=java.util.WeakHashMap<SubtitleView,FrameKey>()
    private val tag="personal_korean_subtitle_overlay"
    fun open(bytes: ByteArray,name: String,key: String?,encoding: String?=null) {
        val next=KoreanSubtitleText.parse(bytes,encoding)
        file=bytes; parsed=next; timeline=KoreanSubtitleText.Timeline(next.lines); filename=name
        sourceKey=key
        delay=key?.let { prefs.getInt("delay:$it",0) } ?: 0
        frames.clear()
    }
    fun clear() {
        file=null; parsed=null; timeline=null; filename=null; sourceKey=null; frames.clear()
    }
    private fun overlay(view: PlayerView): SubtitleView {
        view.findViewWithTag<SubtitleView>(tag)?.let { return it }
        return SubtitleView(view.context).apply {
            this.tag=this@PersonalSubtitleSession.tag
            visibility=View.GONE
            isClickable=false
            isFocusable=false
            view.addView(this,FrameLayout.LayoutParams(-1,-1))
        }
    }
    fun render(view: PlayerView?,position: Long) {
        if(view==null) return
        val native=view.subtitleView
        val style=Triple(size,bottom,blackBackground)
        if(styles[view]!=style) {
            native?.setStyle(captionStyle())
            native?.setFractionalTextSize(size/1000f)
            native?.setBottomPaddingFraction((100-bottom)/100f)
            styles[view]=style
        }
        if(filename==null) {
            view.findViewWithTag<SubtitleView>(tag)?.apply {setCues(emptyList());visibility=View.GONE}
            native?.visibility=View.VISIBLE
            return
        }
        native?.visibility=View.INVISIBLE
        val v=overlay(view)
        val lines=if(position<0) emptyList() else timeline?.at(position,delay).orEmpty()
        val key=FrameKey(lines,size,bottom,blackBackground)
        if(frames[v]==key && v.visibility==View.VISIBLE) return
        frames[v]=key
        // One cue per position; simultaneous lines do not overlap.
        val cues=lines.groupBy { it.top }.map { (top,items)->
            Cue.Builder().setText(items.joinToString("\n"){it.text})
                .setTextAlignment(Layout.Alignment.ALIGN_CENTER)
                .setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .setLine(if(top) 0.08f else bottom/100f,Cue.LINE_TYPE_FRACTION)
                .setLineAnchor(if(top) Cue.ANCHOR_TYPE_START else Cue.ANCHOR_TYPE_END)
                .setSize(0.94f).build()
        }
        v.setStyle(captionStyle())
        v.setFractionalTextSize(size/1000f)
        v.setCues(cues)
        v.visibility=View.VISIBLE
    }
    fun settings(owner: Context,refresh: ()->Unit) {
        val box=LinearLayout(owner).apply { orientation=LinearLayout.VERTICAL; setPadding(20,10,20,10) }
        val label=TextView(owner)
        box.addView(label)
        fun update() {
            label.text="자막: "+(filename ?: "내장 자막")+"\n인코딩: "+(parsed?.encoding ?: "—")+
                "\n외부 싱크: "+String.format(java.util.Locale.US,"%+.1f s",delay/1000.0)+
                "\n크기: "+size+" / 위치: "+bottom+"%"
            refresh()
        }
        fun row(vararg actions: Pair<String,()->Unit>) {
            val r=LinearLayout(owner).apply { orientation=LinearLayout.HORIZONTAL }
            actions.forEach { (title,action) -> r.addView(Button(owner).apply { text=title; isAllCaps=false; setOnClickListener { action();update() } },LinearLayout.LayoutParams(0,-2,1f)) }
            box.addView(r)
        }
        fun changeDelay(delta: Int) { if(filename==null){Toast.makeText(owner,"싱크 조절은 외부 자막에 적용돼요.",Toast.LENGTH_SHORT).show();return}
            delay=(delay+delta).coerceIn(-60000,60000);sourceKey?.let {prefs.edit().putInt("delay:$it",delay).apply()} }
        row("앞당김 0.1초" to {changeDelay(-100)}, "늦춤 0.1초" to {changeDelay(100)})
        row("−1초" to {changeDelay(-1000)}, "싱크 초기화" to {changeDelay(-delay)}, "+1초" to {changeDelay(1000)})
        fun sizeChange(d: Int){size=(size+d).coerceIn(25,100);prefs.edit().putInt("size",size).apply()}
        fun positionChange(d: Int){bottom=(bottom+d).coerceIn(20,98);prefs.edit().putInt("bottom",bottom).apply()}
        row("작게" to {sizeChange(-5)}, "크게" to {sizeChange(5)})
        row("위로" to {positionChange(-3)}, "아래로" to {positionChange(3)})
        row("기본 크기/위치" to {size=54;bottom=92;prefs.edit().putInt("size",size).putInt("bottom",bottom).apply()})
        box.addView(android.widget.CheckBox(owner).apply {
            text="자막 검은 배경 표시"
            isChecked=blackBackground
            setOnCheckedChangeListener { _,checked ->
                blackBackground=checked
                prefs.edit().putBoolean("black_background",checked).apply()
                update()
            }
        })
        if(file!=null) row("인코딩 변경" to {
            val enc=arrayOf("자동","UTF-8","MS949","EUC-KR","UTF-16LE","UTF-16BE")
            AlertDialog.Builder(owner).setTitle("자막 인코딩").setItems(enc){_,i->
                try { val next=KoreanSubtitleText.parse(file!!,enc[i].takeIf{i!=0})
                    parsed=next;timeline=KoreanSubtitleText.Timeline(next.lines);update()
                } catch(e:Exception){Toast.makeText(owner,"인코딩 변경 실패: "+e.message,Toast.LENGTH_LONG).show()}
            }.show()
        })
        update()
        AlertDialog.Builder(owner).setTitle("자막 설정").setView(box).setPositiveButton("닫기",null).show()
    }
}
