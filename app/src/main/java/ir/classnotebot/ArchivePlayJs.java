package ir.classnotebot;

/**
 * An archive session does not start playing on its own.
 *
 * Opening a row from جلسات برگزار شده lands on a player that is paused behind a
 * "Play Recording" overlay, and the whole player lives inside a frame. Nothing
 * comes out of the speakers until that overlay is pressed, so a recording
 * started at that moment captures pure silence and is thrown away by the
 * no-audio check.
 *
 * A bare element.click() turned out not to be enough: the overlay listens for a
 * real pointer press, so the whole sequence pointerdown/mousedown/mouseup/click
 * is fired at the middle of the element instead. When even that is refused,
 * AutoRunner presses the overlay with a genuine touch event sent to the WebView
 * itself, which is the only thing that reaches a player drawn on a canvas or
 * inside a frame this code cannot enter.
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
        "  function fire(el,doc,x,y){\n" +
        "    var win=doc.defaultView||window;\n" +
        "    var seq=['pointerover','pointerdown','mousedown','pointerup','mouseup','click'];\n" +
        "    for(var i=0;i<seq.length;i++){\n" +
        "      var n=seq[i];\n" +
        "      try{\n" +
        "        var ev=null;\n" +
        "        if(n.indexOf('pointer')===0){\n" +
        "          if(!win.PointerEvent) continue;\n" +
        "          ev=new win.PointerEvent(n,{bubbles:true,cancelable:true,view:win,\n" +
        "            clientX:x,clientY:y,button:0,buttons:(n==='pointerdown'?1:0),\n" +
        "            pointerType:'mouse',isPrimary:true});\n" +
        "        } else {\n" +
        "          ev=new win.MouseEvent(n,{bubbles:true,cancelable:true,view:win,\n" +
        "            clientX:x,clientY:y,button:0});\n" +
        "        }\n" +
        "        el.dispatchEvent(ev);\n" +
        "      }catch(e){}\n" +
        "    }\n" +
        "    try{ if(el.click) el.click(); }catch(e){}\n" +
        "  }\n" +
        "  function pressEl(el,doc){\n" +
        "    try{\n" +
        "      var r=el.getBoundingClientRect();\n" +
        "      fire(el,doc,Math.floor(r.left+r.width/2),Math.floor(r.top+r.height/2));\n" +
        "      return true;\n" +
        "    }catch(e){ return false; }\n" +
        "  }\n" +
        "  function pressAt(doc,x,y){\n" +
        "    try{\n" +
        "      var el=doc.elementFromPoint(x,y); if(!el) return false;\n" +
        "      fire(el,doc,x,y);\n" +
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
        "        var els=doc.querySelectorAll(\"a,button,div,span,img,svg,[role='button'],[onclick],\" +\n" +
        "          \"[class*='play'],[class*='Play'],[class*='overlay'],[class*='poster'],\" +\n" +
        "          \"[id*='play'],[id*='Play'],[aria-label],[title]\");\n" +
        "        for(var j=0;j<els.length&&!out.clicked;j++){\n" +
        "          var el=els[j];\n" +
        "          var r=el.getBoundingClientRect?el.getBoundingClientRect():null;\n" +
        "          if(!r||r.width<10||r.height<10) continue;\n" +
        "          var cls=(el.className&&el.className.baseVal!==undefined)?el.className.baseVal:(el.className||'');\n" +
        "          var t=((el.innerText||el.textContent||'')+' '+cls+' '+(el.id||'')+' '+\n" +
        "            ((el.getAttribute&&(el.getAttribute('aria-label')||el.getAttribute('title')))||''));\n" +
        "          t=String(t).replace(/\\s+/g,' ').substring(0,120);\n" +
        "          if(re.test(t)){ if(pressEl(el,doc)) out.clicked=t.substring(0,60); }\n" +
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
        "    var cx=Math.floor(window.innerWidth/2);\n" +
        "    pressAt(document,cx,Math.floor(window.innerHeight*0.45));\n" +
        "    out.clicked='center';\n" +
        "  }\n" +
        "  return JSON.stringify(out);\n" +
        "})();";
    }
}
