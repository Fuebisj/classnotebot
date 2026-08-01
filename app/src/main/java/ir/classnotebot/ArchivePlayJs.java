package ir.classnotebot;

/**
 * An archive session does not start playing on its own.
 *
 * Opening a row from جلسات برگزار شده lands on a player that is paused behind a
 * "Play Recording" overlay, and the whole player lives inside a frame. Nothing
 * comes out of the speakers until that overlay is pressed, so a recording
 * started at that moment captures pure silence and is thrown away by the
 * no-audio check. That is exactly what happened: RMS 0, and then
 * "ضبط حذف شد (283 KB نگه داشته نشد)".
 *
 * These scripts therefore walk every same-origin frame, unmute and play every
 * media element they find, and press the most play-like control. As a last
 * resort they click the middle of the page, which is where the big round play
 * button of the player sits.
 *
 * Pressing play twice would pause the session again, so the caller must ask for
 * a click only on the first attempts and then merely watch. That is why the
 * click is a parameter instead of always happening.
 */
public class ArchivePlayJs {

    /**
     * Starts, or just inspects, the archive player.
     *
     * @param click true to press play, false to only report the current state.
     * @return JSON: {media,playing,cur,dur,clicked,canvas,frames}
     *         cur and dur are whole seconds; dur is what tells the caller how
     *         long this session will take.
     */
    public static String startPlayback(boolean click) {
        return "(function(){\n" +
        "  var doClick = " + (click ? "true" : "false") + ";\n" +
        "  var out={media:0,playing:false,cur:0,dur:0,clicked:null,canvas:0,frames:0};\n" +
        "  var re=/play recording|play |^play$|resume|\\u067e\\u062e\\u0634|\\u0634\\u0631\\u0648\\u0639/i;\n" +
        "  function clickAt(doc,x,y){\n" +
        "    try{\n" +
        "      var el=doc.elementFromPoint(x,y); if(!el) return false;\n" +
        "      var names=['mousedown','mouseup','click'];\n" +
        "      for(var i=0;i<names.length;i++){\n" +
        "        var ev=new doc.defaultView.MouseEvent(names[i],{bubbles:true,cancelable:true,\n" +
        "          clientX:x,clientY:y,view:doc.defaultView});\n" +
        "        el.dispatchEvent(ev);\n" +
        "      }\n" +
        "      return true;\n" +
        "    }catch(e){ return false; }\n" +
        "  }\n" +
        "  function scan(doc,depth){\n" +
        "    if(!doc||depth>4) return;\n" +
        "    try{\n" +
        "      var m=doc.querySelectorAll('video,audio');\n" +
        "      for(var i=0;i<m.length;i++){\n" +
        "        out.media++;\n" +
        "        try{ m[i].muted=false; m[i].volume=1.0; if(doClick) m[i].play(); }catch(e){}\n" +
        "        try{ if(m[i].currentTime>out.cur) out.cur=Math.floor(m[i].currentTime); }catch(e){}\n" +
        "        try{ if(isFinite(m[i].duration)&&m[i].duration>out.dur) out.dur=Math.floor(m[i].duration); }catch(e){}\n" +
        "        try{ if(!m[i].paused&&m[i].currentTime>0) out.playing=true; }catch(e){}\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "    if(doClick&&!out.playing&&!out.clicked){\n" +
        "      try{\n" +
        "        var els=doc.querySelectorAll(\"a,button,div,span,img,[role='button'],[onclick],\" +\n" +
        "          \"[class*='play'],[class*='Play'],[id*='play'],[id*='Play'],[aria-label],[title]\");\n" +
        "        for(var j=0;j<els.length&&!out.clicked;j++){\n" +
        "          var el=els[j];\n" +
        "          var r=el.getBoundingClientRect?el.getBoundingClientRect():null;\n" +
        "          if(!r||r.width<10||r.height<10) continue;\n" +
        "          var cls=(el.className&&el.className.baseVal!==undefined)?el.className.baseVal:(el.className||'');\n" +
        "          var t=((el.innerText||el.textContent||'')+' '+cls+' '+(el.id||'')+' '+\n" +
        "            ((el.getAttribute&&(el.getAttribute('aria-label')||el.getAttribute('title')))||''));\n" +
        "          t=String(t).replace(/\\s+/g,' ').substring(0,120);\n" +
        "          if(re.test(t)){ try{ el.click(); out.clicked=t.substring(0,60); }catch(e){} }\n" +
        "        }\n" +
        "      }catch(e){}\n" +
        "    }\n" +
        "    try{ out.canvas+=doc.querySelectorAll('canvas').length; }catch(e){}\n" +
        "    try{\n" +
        "      var fs=doc.querySelectorAll('iframe,frame');\n" +
        "      for(var k=0;k<fs.length;k++){\n" +
        "        out.frames++;\n" +
        "        try{ var d=fs[k].contentDocument; if(d) scan(d,depth+1); }catch(e){}\n" +
        "      }\n" +
        "    }catch(e){}\n" +
        "  }\n" +
        "  scan(document,0);\n" +
        "  if(doClick&&!out.playing&&!out.clicked){\n" +
        "    clickAt(document, Math.floor(window.innerWidth/2), Math.floor(window.innerHeight/2));\n" +
        "    out.clicked='center';\n" +
        "  }\n" +
        "  return JSON.stringify(out);\n" +
        "})();";
    }
}
